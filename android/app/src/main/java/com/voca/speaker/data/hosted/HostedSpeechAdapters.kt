package com.voca.speaker.data.hosted

import android.util.Log
import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.analysis.AuthSpec
import com.voca.speaker.data.analysis.OpenAiCompatibleEngine
import com.voca.speaker.data.analysis.TextEngineConfig
import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.data.analysis.ThinkingOffMode
import com.voca.speaker.data.analysis.TurnAnalyzer
import com.voca.speaker.data.assessor.AssessFailure
import com.voca.speaker.data.assessor.AssessOutcome
import com.voca.speaker.data.assessor.AssessResult
import com.voca.speaker.data.assessor.PCM_BYTES_PER_MILLI
import com.voca.speaker.data.assessor.SpeechAssessor
import com.voca.speaker.data.assessor.pcmSlice
import com.voca.speaker.data.assessor.scorableText
import com.voca.speaker.data.speech.RecordedAudio
import com.voca.speaker.data.speech.SentencePipelinedTts
import com.voca.speaker.data.speech.SpeechTranscriber
import com.voca.speaker.data.speech.TranscribeOutcome
import com.voca.speaker.data.speech.TtsResult
import com.voca.speaker.data.speech.asrFaultNotice
import com.voca.speaker.data.speech.ttsFaultNotice
import com.voca.speaker.data.speech.useCancellable
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.HostedVoiceCatalog
import com.voca.speaker.domain.PhonemeIssue
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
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
    private val onCredits: (Long) -> Unit = {},
) : SpeechTranscriber {

    override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome = withContext(Dispatchers.IO) {
        if (audio.isEmpty) return@withContext TranscribeOutcome.Empty
        val url = HostedHttp.endpoint(baseUrl, "/v1/speech/transcribe")
            ?: return@withContext TranscribeOutcome.Failed("语音识别：请检查托管服务地址")
        val useOgg = audio.hasOgg
        val mediaType = if (useOgg) OggMediaType else WavMediaType
        val payload = if (useOgg) audio.oggOpus!! else Pcm.wavBytes(audio.pcm16k)
        val durationMs = audio.pcm16k.size / PCM_BYTES_PER_MILLI
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${token.trim()}")
            .header("X-Audio-Duration-Ms", durationMs.toString())
            .post(payload.toRequestBody(mediaType))
            .build()
        try {
            client.newCall(request).useCancellable { response ->
                val headerCredits = response.header(HostedHttp.HEADER_CREDITS)?.toLongOrNull()
                val raw = response.body.string()
                if (!response.isSuccessful) {
                    headerCredits?.let(onCredits)
                    Log.w(TAG, "hosted asr ${response.code}: ${raw.take(240)}")
                    val notice = when (response.code) {
                        402 -> "语音识别：额度已用完，请充值"
                        401 -> "语音识别：请重新登录托管账号"
                        429 -> "语音识别：${ProviderFault.Busy}"
                        else -> asrFaultNotice(response.code, raw)
                    }
                    return@useCancellable TranscribeOutcome.Failed(notice)
                }
                val root = runCatching { HostedHttp.json.parseToJsonElement(raw).jsonObject }.getOrNull()
                    ?: return@useCancellable TranscribeOutcome.Failed("语音识别返回异常，请重试")
                (root.longField("credits") ?: headerCredits)?.let(onCredits)
                val text = root.stringField("text")?.trim().orEmpty()
                if (text.isEmpty()) TranscribeOutcome.Empty else TranscribeOutcome.Done(text)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "hosted asr io: ${e.message}")
            TranscribeOutcome.Failed("未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "hosted asr err: ${e.message}")
            TranscribeOutcome.Failed("语音识别失败，请稍后重试")
        }
    }

    private companion object {
        const val TAG = "HostedAsr"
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
    private val onCredits: (Long) -> Unit = {},
) : SentencePipelinedTts() {

    override suspend fun synthesizeSentence(
        sentence: String,
        onAudio: (ByteArray) -> Unit,
        registerCall: (Call?) -> Unit,
    ): TtsResult = withContext(Dispatchers.IO) {
        val url = HostedHttp.endpoint(baseUrl, "/v1/speech/synthesize")
            ?: return@withContext TtsResult.Failed("语音合成：请检查托管服务地址")
        val body = buildJsonObject {
            put("text", sentence)
            put("voice", voice.ifBlank { HostedVoiceCatalog.DefaultId })
        }.toString()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${token.trim()}")
            .post(body.toRequestBody(HostedHttp.jsonMedia))
            .build()
        val call = client.newCall(request)
        registerCall(call)
        try {
            call.useCancellable { response ->
                response.header(HostedHttp.HEADER_CREDITS)?.toLongOrNull()?.let(onCredits)
                if (!response.isSuccessful) {
                    val raw = response.body.string()
                    Log.w(TAG, "hosted tts ${response.code}: ${raw.take(240)}")
                    val notice = when (response.code) {
                        402 -> "语音合成：额度已用完，请充值"
                        401 -> "语音合成：请重新登录托管账号"
                        429 -> "语音合成：${ProviderFault.Busy}"
                        else -> ttsFaultNotice(response.code, raw)
                    }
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
        } catch (e: IOException) {
            Log.w(TAG, "hosted tts io: ${e.message}")
            TtsResult.Failed("语音合成未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "hosted tts err: ${e.message}")
            TtsResult.Failed("语音合成失败，请稍后重试")
        } finally {
            registerCall(null)
        }
    }

    private companion object {
        const val TAG = "HostedTts"
    }
}

/**
 * 托管发音评测适配器：直传 16kHz 单声道 16 位 PCM，支持无参考文本，含汉字或空文本时省略 ref_text。
 */
class HostedSpeechAssessor(
    private val baseUrl: String,
    private val token: String,
    private val client: OkHttpClient = HostedHttp.client,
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
                .header("Authorization", "Bearer ${token.trim()}")
                .post(pcm16k.pcmSlice(maxAudioMillis).toRequestBody(PcmMediaType))
                .build()
            try {
                client.newCall(request).useCancellable { response ->
                    val headerCredits = response.header(HostedHttp.HEADER_CREDITS)?.toLongOrNull()
                    val raw = response.body.string()
                    if (!response.isSuccessful) {
                        headerCredits?.let(onCredits)
                        Log.w(TAG, "hosted assess ${response.code}: ${raw.take(240)}")
                        val failure = when (response.code) {
                            402 -> AssessFailure.Quota
                            401, 403 -> AssessFailure.Key
                            429 -> AssessFailure.Busy
                            400, 413 -> AssessFailure.Audio
                            else -> AssessFailure.Service
                        }
                        return@useCancellable AssessOutcome.Failed(failure)
                    }
                    val root = runCatching { HostedHttp.json.parseToJsonElement(raw).jsonObject }.getOrNull()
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
                    val result = AssessResult(
                        accuracy = root.doubleField("accuracy"),
                        fluency = root.doubleField("fluency"),
                        prosody = root.doubleField("prosody"),
                        completeness = root.doubleField("completeness"),
                        total = root.doubleField("total"),
                        issues = issues,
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
                Log.w(TAG, "hosted assess io: ${e.message}")
                AssessOutcome.Failed(AssessFailure.Offline)
            } catch (e: Exception) {
                Log.w(TAG, "hosted assess err: ${e.message}")
                AssessOutcome.Failed(AssessFailure.Service)
            }
        }

    private companion object {
        const val TAG = "HostedAssess"
        const val MAX_AUDIO_MILLIS = 60_000
    }
}

/**
 * 托管文本对话与分析引擎：复用 [OpenAiCompatibleEngine]，指向网关 `/v1/chat/completions`。
 */
fun hostedTurnAnalyzer(
    hosted: HostedSettings,
    client: OkHttpClient = HostedHttp.client,
    onCredits: ((Long) -> Unit)? = null,
): TurnAnalyzer {
    val base = hosted.normalizedBaseUrl
    val config = TextEngineConfig(
        provider = HostedTextProvider,
        model = HOSTED_MODEL_ID,
        endpoint = if (base.isBlank()) "" else "$base/v1/chat/completions",
        auth = AuthSpec.bearer(),
        apiKey = hosted.sessionToken.trim(),
        thinking = false,
    )
    val engineClient = if (onCredits == null) {
        client
    } else {
        client.newBuilder()
            .addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                response.header(HostedHttp.HEADER_CREDITS)?.toLongOrNull()?.let(onCredits)
                response
            }
            .build()
    }
    return OpenAiCompatibleEngine(config, engineClient)
}

private fun JsonObject.doubleField(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
