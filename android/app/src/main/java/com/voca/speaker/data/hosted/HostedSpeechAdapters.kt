package com.voca.speaker.data.hosted

import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.analysis.AuthSpec
import com.voca.speaker.data.analysis.OpenAiCompatibleEngine
import com.voca.speaker.data.analysis.TextEngineConfig
import com.voca.speaker.data.analysis.TextModel
import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.data.analysis.ThinkingOffMode
import com.voca.speaker.data.analysis.TurnAnalyzer
import com.voca.speaker.data.assessor.AssessFailure
import com.voca.speaker.data.assessor.AssessOutcome
import com.voca.speaker.data.assessor.AssessResult
import com.voca.speaker.data.assessor.PCM_BYTES_PER_MILLI
import com.voca.speaker.data.assessor.SpeechAssessor
import com.voca.speaker.data.assessor.assessHttpFailure
import com.voca.speaker.data.assessor.pcmSlice
import com.voca.speaker.data.assessor.scorableText
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.arrayField
import com.voca.speaker.data.net.bearer
import com.voca.speaker.data.net.doubleField
import com.voca.speaker.data.net.longField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.stringField
import com.voca.speaker.data.net.useCancellable
import com.voca.speaker.data.speech.RecordedAudio
import com.voca.speaker.data.speech.SentencePipelinedTts
import com.voca.speaker.data.speech.SpeechTranscriber
import com.voca.speaker.data.speech.TranscribeOutcome
import com.voca.speaker.data.speech.TtsResult
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.HostedVoiceCatalog
import com.voca.speaker.domain.PhonemeIssue
import com.voca.speaker.domain.WordScore
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val OggMediaType = "audio/ogg".toMediaType()
private val WavMediaType = "audio/wav".toMediaType()
private val PcmMediaType = "audio/pcm".toMediaType()

private const val HOSTED_MODEL_ID = "voca-hosted"
private const val SSE_CREDITS_PREFIX = "voca-credits="

/**
 * 托管文本网关默认窗口元数据：后端主备 deepseek-flash（1,048,576）与 qwen3.8-flash（1,000,000）
 * 均具备百万级输入窗口，取两者公共真实上限 1,000,000 token。
 */
internal val HostedDefaultModelMeta = TextModel(
    id = HOSTED_MODEL_ID,
    context = 1_000_000,
    maxOutput = 131_072,
)

private val HostedTextProvider = TextProvider(
    id = "hosted",
    label = "Voca 托管服务",
    endpoint = "",
    auth = AuthSpec.bearer(),
    jsonMode = true,
    thinkingOff = ThinkingOffMode.None,
)

/**
 * 托管语音识别适配器：优先上传 OGG/Opus，缺失时退回 16kHz WAV，并从响应实时回传剩余额度。
 */
class HostedSpeechTranscriber(
    private val baseUrl: String,
    private val token: String,
    private val client: OkHttpClient = HostedHttp.client,
    private val turnId: String? = null,
    private val onAutoRenewed: (Long) -> Unit = {},
    private val onCredits: (Long) -> Unit = {},
) : SpeechTranscriber {

    override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome = withContext(Dispatchers.IO) {
        if (audio.isEmpty) return@withContext TranscribeOutcome.Empty
        val url = HostedHttp.endpoint(baseUrl, "/v1/speech/transcribe")
            ?: return@withContext TranscribeOutcome.Failed("语音识别：${ProviderFault.HOSTED_UNAVAILABLE}")
        val useOgg = audio.hasOgg
        val mediaType = if (useOgg) OggMediaType else WavMediaType
        val payload = if (useOgg) audio.oggOpus!! else Pcm.wavBytes(audio.pcm16k)
        val durationMs = audio.pcm16k.size / PCM_BYTES_PER_MILLI
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .header("X-Audio-Duration-Ms", durationMs.toString())
            .withTurnId(turnId)
            .post(payload.toRequestBody(mediaType))
            .build()
        try {
            client.newCall(request).useCancellable { response ->
                val headerCredits = response.header(HostedHttp.HEADER_CREDITS)?.toLongOrNull()
                response.header(HostedHttp.HEADER_AUTO_RENEWED)?.toLongOrNull()?.takeIf { it > 0L }?.let(onAutoRenewed)
                val raw = response.body.string()
                if (!response.isSuccessful) {
                    headerCredits?.let(onCredits)
                    if (response.code == 401) VocaNet.notifyUnauthorized(token)
                    DiagLog.log(TAG, "hosted asr ${response.code}: ${raw.take(240)}")
                    val notice = ProviderFault.hostedStageFault("语音识别", ProviderFault.ASR_FAILED, response.code, raw)
                    return@useCancellable TranscribeOutcome.Failed(notice)
                }
                val root = parseJsonObject(raw)
                    ?: return@useCancellable TranscribeOutcome.Failed(ProviderFault.ASR_INVALID_RESPONSE)
                (root.longField("credits") ?: headerCredits)?.let(onCredits)
                val text = root.stringField("text")?.trim().orEmpty()
                if (text.isEmpty()) TranscribeOutcome.Empty else TranscribeOutcome.Done(text)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagLog.log(TAG, "hosted asr failed: ${e.message}")
            TranscribeOutcome.Failed(
                ProviderFault.classifyException(e, ProviderFault.NETWORK_FAILED, ProviderFault.ASR_FAILED),
            )
        }
    }

    private companion object {
        const val TAG = "HostedSpeechTranscriber"
    }
}

/**
 * 托管语音合成适配器：复用按句流水线与 PCM 字节对齐，逐块读取 24kHz 裸流并同步额度头。
 */
internal class HostedSpeechSynthesizer(
    private val baseUrl: String,
    private val token: String,
    private val voice: String = HostedVoiceCatalog.DefaultId,
    private val client: OkHttpClient = HostedHttp.client,
    private val turnId: String? = null,
    private val onAutoRenewed: (Long) -> Unit = {},
    private val onCredits: (Long) -> Unit = {},
) : SentencePipelinedTts() {

    override suspend fun synthesizeSentence(
        sentence: String,
        onAudio: (ByteArray) -> Unit,
        registerCall: (Call?) -> Unit,
    ): TtsResult = withContext(Dispatchers.IO) {
        val url = HostedHttp.endpoint(baseUrl, "/v1/speech/synthesize")
            ?: return@withContext TtsResult.Failed("语音合成：${ProviderFault.HOSTED_UNAVAILABLE}")
        val body = buildJsonObject {
            put("text", sentence)
            put("voice", voice.ifBlank { HostedVoiceCatalog.DefaultId })
        }.toString()
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .withTurnId(turnId)
            .post(body.toRequestBody(VocaNet.JSON_MEDIA_TYPE))
            .build()
        val call = client.newCall(request)
        registerCall(call)
        try {
            call.useCancellable { response ->
                response.header(HostedHttp.HEADER_CREDITS)?.toLongOrNull()?.let(onCredits)
                response.header(HostedHttp.HEADER_AUTO_RENEWED)?.toLongOrNull()?.takeIf { it > 0L }?.let(onAutoRenewed)
                if (!response.isSuccessful) {
                    if (response.code == 401) VocaNet.notifyUnauthorized(token)
                    val raw = response.body.string()
                    DiagLog.log(TAG, "hosted tts ${response.code}: ${raw.take(240)}")
                    val notice = ProviderFault.hostedStageFault("语音合成", ProviderFault.TTS_FAILED, response.code, raw)
                    return@useCancellable TtsResult.Failed(notice)
                }
                val stream = response.body.byteStream()
                val buf = ByteArray(8_192)
                while (true) {
                    coroutineContext.ensureActive()
                    val read = stream.read(buf)
                    if (read <= 0) break
                    onAudio(buf.copyOf(read))
                }
                TtsResult.Done
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagLog.log(TAG, "hosted tts failed: ${e.message}")
            TtsResult.Failed(
                ProviderFault.classifyException(e, ProviderFault.TTS_NETWORK_FAILED, ProviderFault.TTS_FAILED),
            )
        } finally {
            registerCall(null)
        }
    }

    private companion object {
        const val TAG = "HostedSpeechSynthesizer"
    }
}

/**
 * 托管发音评测适配器：直传 16kHz 单声道 16 位 PCM，支持无参考文本，含汉字或空文本时省略 ref_text。
 */
class HostedSpeechAssessor(
    private val baseUrl: String,
    private val token: String,
    private val client: OkHttpClient = HostedHttp.client,
    private val turnId: String? = null,
    private val onAutoRenewed: (Long) -> Unit = {},
    private val onCredits: (Long) -> Unit = {},
) : SpeechAssessor {

    override val requiresReferenceText: Boolean = false
    override val maxAudioMillis: Int = MAX_AUDIO_MILLIS

    override suspend fun assess(pcm16k: ByteArray, referenceText: String?, locale: String): AssessOutcome =
        withContext(Dispatchers.IO) {
            if (baseUrl.isBlank() || token.isBlank()) return@withContext AssessOutcome.Failed(AssessFailure.Key)
            if (pcm16k.isEmpty()) return@withContext AssessOutcome.Failed(AssessFailure.Audio)
            val base = HostedHttp.endpoint(baseUrl, "/v1/speech/assess")
                ?: return@withContext AssessOutcome.Failed(AssessFailure.Key)
            val urlBuilder = base.newBuilder()
                .addQueryParameter("locale", locale.ifBlank { "en-US" })
            val ref = referenceText?.trim().orEmpty()
            if (ref.isNotEmpty() && scorableText(ref)) {
                urlBuilder.addQueryParameter("ref_text", ref)
            }
            val request = Request.Builder()
                .url(urlBuilder.build())
                .bearer(token)
                .withTurnId(turnId)
                .post(pcm16k.pcmSlice(maxAudioMillis).toRequestBody(PcmMediaType))
                .build()
            try {
                client.newCall(request).useCancellable { response ->
                    val headerCredits = response.header(HostedHttp.HEADER_CREDITS)?.toLongOrNull()
                    response.header(HostedHttp.HEADER_AUTO_RENEWED)?.toLongOrNull()?.takeIf { it > 0L }?.let(onAutoRenewed)
                    val raw = response.body.string()
                    if (!response.isSuccessful) {
                        headerCredits?.let(onCredits)
                        if (response.code == 401) VocaNet.notifyUnauthorized(token)
                        DiagLog.log(TAG, "hosted assess ${response.code}: ${raw.take(240)}")
                        return@useCancellable AssessOutcome.Failed(assessHttpFailure(response.code))
                    }
                    val root = parseJsonObject(raw)
                        ?: return@useCancellable AssessOutcome.Failed(AssessFailure.Service)
                    (root.longField("credits") ?: headerCredits)?.let(onCredits)
                    val issues = root.arrayField("issues").orEmpty().mapNotNull { elem ->
                        val item = elem as? JsonObject ?: return@mapNotNull null
                        val word = item.stringField("word")?.trim().orEmpty()
                        if (word.isEmpty()) return@mapNotNull null
                        PhonemeIssue(
                            word = word,
                            phonetic = item.stringField("phonetic").orEmpty(),
                            note = item.stringField("note").orEmpty(),
                        )
                    }
                    val words = root.arrayField("words").orEmpty().mapNotNull { elem ->
                        val item = elem as? JsonObject ?: return@mapNotNull null
                        val word = item.stringField("word")?.trim().orEmpty()
                        if (word.isEmpty()) return@mapNotNull null
                        val score = item.doubleField("score")?.roundToInt()?.coerceIn(0, 100)
                            ?: return@mapNotNull null
                        WordScore(word = word, score = score)
                    }
                    val result = AssessResult(
                        accuracy = root.doubleField("accuracy"),
                        fluency = root.doubleField("fluency"),
                        prosody = root.doubleField("prosody"),
                        completeness = root.doubleField("completeness"),
                        total = root.doubleField("total"),
                        issues = issues,
                        words = words,
                    )
                    if (result.total != null || result.accuracy != null) {
                        AssessOutcome.Scored(result)
                    } else {
                        AssessOutcome.Failed(AssessFailure.Service)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                DiagLog.log(TAG, "hosted assess io: ${e.message}")
                AssessOutcome.Failed(AssessFailure.Offline)
            } catch (e: Exception) {
                DiagLog.log(TAG, "hosted assess err: ${e.message}")
                AssessOutcome.Failed(AssessFailure.Service)
            }
        }

    private companion object {
        const val TAG = "HostedSpeechAssessor"
        const val MAX_AUDIO_MILLIS = 60_000
    }
}

/**
 * 托管文本对话与分析引擎：复用 [OpenAiCompatibleEngine] 与共享 [client]，通过回调同步额度头、
 * SSE 尾注 `: voca-credits=<int>` 与 401 失效事件，避免每轮重建 OkHttpClient。
 */
fun hostedTurnAnalyzer(
    hosted: HostedSettings,
    client: OkHttpClient = HostedHttp.client,
    turnId: String? = null,
    modelMeta: TextModel = HostedDefaultModelMeta,
    onAutoRenewed: ((Long) -> Unit)? = null,
    onCredits: ((Long) -> Unit)? = null,
): TurnAnalyzer {
    val base = hosted.normalizedBaseUrl
    val tokenSnapshot = hosted.sessionToken.trim()
    val turnHeaders = turnId?.trim()?.takeIf { it.isNotEmpty() }
        ?.let { mapOf(HostedHttp.HEADER_TURN_ID to it) }
        .orEmpty()
    val config = TextEngineConfig(
        provider = HostedTextProvider,
        model = HOSTED_MODEL_ID,
        endpoint = if (base.isBlank()) "" else "$base/v1/chat/completions",
        auth = AuthSpec.bearer(),
        apiKey = tokenSnapshot,
        thinking = false,
        modelMeta = modelMeta,
        headers = turnHeaders,
    )
    return OpenAiCompatibleEngine(
        config = config,
        client = client,
        onResponse = { response ->
            response.header(HostedHttp.HEADER_CREDITS)?.toLongOrNull()?.let { onCredits?.invoke(it) }
            response.header(HostedHttp.HEADER_AUTO_RENEWED)?.toLongOrNull()?.takeIf { it > 0L }?.let { onAutoRenewed?.invoke(it) }
            if (response.code == 401 && tokenSnapshot.isNotEmpty()) {
                VocaNet.notifyUnauthorized(tokenSnapshot)
            }
        },
        onSseComment = if (onCredits == null) {
            null
        } else {
            { comment -> parseHostedSseCredits(comment)?.let(onCredits) }
        },
    )
}

private fun Request.Builder.withTurnId(turnId: String?): Request.Builder {
    val clean = turnId?.trim().orEmpty()
    if (clean.isNotEmpty()) header(HostedHttp.HEADER_TURN_ID, clean)
    return this
}

internal fun parseHostedSseCredits(comment: String): Long? {
    val body = comment.trim().removePrefix(":").trim()
    if (!body.startsWith(SSE_CREDITS_PREFIX)) return null
    return body.removePrefix(SSE_CREDITS_PREFIX).trim().toLongOrNull()
}
