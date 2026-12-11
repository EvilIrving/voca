package com.voca.speaker.data.assessor

import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.arrayField
import com.voca.speaker.data.net.doubleField
import com.voca.speaker.data.net.longField
import com.voca.speaker.data.net.objField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.stringField
import com.voca.speaker.data.net.useCancellable
import com.voca.speaker.domain.AssessorProvider
import com.voca.speaker.domain.PhonemeIssue
import com.voca.speaker.domain.ProviderRegistry
import com.voca.speaker.domain.WordScore
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 微软 Azure 短音频评测。走 REST 一次性上传，单次上限三十秒，多出来的尾巴直接扔掉：
 * 超限整条请求会被拒掉，扔尾巴至少还能拿到前半段的分数。
 * 按区域拼主机名属于密钥不绑端点的那种用法，配置里只有密钥与区域两项也够。
 */
class AzureAssessor(
    private val subscriptionKey: String,
    private val region: String,
) : SpeechAssessor {

    private val spec = ProviderRegistry.assessor(AssessorProvider.Azure)

    override val requiresReferenceText: Boolean = spec.requiresReferenceText
    override val maxAudioMillis: Int = spec.maxAudioSec * 1_000

    private val client = sharedClient

    override suspend fun assess(pcm16k: ByteArray, referenceText: String?, locale: String): AssessOutcome =
        withContext(Dispatchers.IO) {
            if (subscriptionKey.isBlank() || region.isBlank()) return@withContext AssessOutcome.Failed(AssessFailure.Key)
            if (pcm16k.isEmpty()) return@withContext AssessOutcome.Failed(AssessFailure.Audio)
            val request = Request.Builder()
                .url(azureEndpoint(region, locale))
                .header("Ocp-Apim-Subscription-Key", subscriptionKey)
                .header("Pronunciation-Assessment", azureAssessmentHeader(referenceText))
                .post(wavContainer(pcm16k.pcmSlice(maxAudioMillis)).toRequestBody(WAV_MEDIA_TYPE))
                .build()
            try {
                client.newCall(request).useCancellable { response ->
                    val body = response.body.string()
                    if (!response.isSuccessful) {
                        DiagLog.log(TAG, "assess ${response.code}: ${body.take(200)}")
                        return@useCancellable AssessOutcome.Failed(azureFailure(response.code))
                    }
                    azureOutcome(body)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                DiagLog.log(TAG, "assess failed: ${e.message}")
                AssessOutcome.Failed(AssessFailure.Offline)
            } catch (e: Exception) {
                DiagLog.log(TAG, "assess failed: ${e.message}")
                AssessOutcome.Failed(AssessFailure.Service)
            }
        }

    private companion object {
        val sharedClient: OkHttpClient by lazy {
            VocaNet.client(connectSec = 8, readSec = 30)
        }
        const val TAG = "AzureAssessor"
    }
}

/**
 * HTTP 状态归成类：401 与 403 是密钥或资源授权，429 是限流，400 说明音频与请求本身评不了，
 * 其余状态（含 5xx）算服务异常。响应体不进界面的任何一格。
 */
internal fun azureFailure(status: Int): AssessFailure = assessHttpFailure(status)

/** 返回体能解析出分才算出了结果，能读但没有分说明这一轮没评出来。 */
internal fun azureOutcome(body: String): AssessOutcome {
    // 静音、纯噪声与认不出的发音属于音频这一类，其余非 Success 是服务侧的问题。
    val status = parseJsonObject(body)?.stringField("RecognitionStatus")
    when (status) {
        "InitialSilenceTimeout", "BabbleTimeout", "NoMatch" -> return AssessOutcome.Failed(AssessFailure.Audio)
        "Success", null -> Unit
        else -> return AssessOutcome.Failed(AssessFailure.Service)
    }
    val result = parseAzureResult(body) ?: return AssessOutcome.Failed(AssessFailure.Service)
    return if (result.total != null || result.accuracy != null) {
        AssessOutcome.Scored(result)
    } else {
        AssessOutcome.Failed(AssessFailure.Service)
    }
}

/**
 * 上传的音频媒体类型。OkHttp 的参数值不允许出现裸斜杠，codecs 不带引号整串就解不开，
 * 看起来有值实际是 null，请求头因此落到默认的 application/json。
 */
internal val WAV_MEDIA_TYPE = "audio/wav; codecs=\"audio/pcm\"; samplerate=16000".toMediaType()

internal fun azureEndpoint(region: String, locale: String): String =
    "https://$region.stt.speech.microsoft.com/speech/recognition/conversation/cognitiveservices/v1?language=$locale"

/**
 * 头里这串是 Base64 包的 JSON。GradingSystem 取百分制，Granularity 取音素，
 * Dimension 取综合维度才会带上韵律那一层；韵律只有 en-US 出分，别的语种照样送开关，服务端自己忽略。
 * 没开 EnableMiscue：项目约定的偏误只有误读、多停、少停、平调四类，开了才会多出漏读与多读。
 */
internal fun azureAssessmentHeader(referenceText: String?): String {
    val params = buildJsonObject {
        if (!referenceText.isNullOrBlank()) put("ReferenceText", referenceText)
        put("GradingSystem", "HundredMark")
        put("Granularity", "Phoneme")
        put("Dimension", "Comprehensive")
        put("EnableProsodyAssessment", true)
    }
    return Base64.getEncoder().encodeToString(params.toString().toByteArray(Charsets.UTF_8))
}

/** PCM 裸流装上 44 字节 RIFF 头再送，短音频端点收的是 wav 文件。 */
internal fun wavContainer(pcm: ByteArray, sampleRate: Int = 16_000): ByteArray {
    val bitsPerSample = 16
    val channels = 1
    val blockAlign = channels * bitsPerSample / 8
    val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray())
    header.putInt(36 + pcm.size)
    header.put("WAVE".toByteArray())
    header.put("fmt ".toByteArray())
    header.putInt(16)
    header.putShort(1)
    header.putShort(channels.toShort())
    header.putInt(sampleRate)
    header.putInt(sampleRate * blockAlign)
    header.putShort(blockAlign.toShort())
    header.putShort(bitsPerSample.toShort())
    header.put("data".toByteArray())
    header.putInt(pcm.size)
    return header.array() + pcm
}

internal fun parseAzureResult(raw: String): AssessResult? {
    val root = parseJsonObject(raw) ?: return null
    val status = root.stringField("RecognitionStatus")
    if (status != null && status != "Success") return null
    val best = root.arrayField("NBest")?.firstOrNull() as? JsonObject ?: return null
    val assessment = best.objField("PronunciationAssessment")

    val rawWords = best.arrayField("Words").orEmpty()
    val issues = rawWords.mapNotNull { element ->
        val word = element as? JsonObject ?: return@mapNotNull null
        val wordAssessment = word.objField("PronunciationAssessment") ?: return@mapNotNull null
        val errorType = wordAssessment.stringField("ErrorType") ?: "None"
        if (errorType == "None") return@mapNotNull null
        PhonemeIssue(
            word = word.stringField("Word").orEmpty(),
            phonetic = ipaOf(word),
            note = errorLabel(errorType),
        )
    }
    val words = rawWords.mapNotNull { element ->
        val word = element as? JsonObject ?: return@mapNotNull null
        val text = word.stringField("Word")?.trim().orEmpty()
        if (text.isEmpty()) return@mapNotNull null
        val score = word.objField("PronunciationAssessment")?.doubleField("AccuracyScore")
            ?: word.doubleField("AccuracyScore")
            ?: return@mapNotNull null
        val offset = word.longField("Offset")
        val duration = word.longField("Duration")
        WordScore(
            word = text,
            score = score.roundToInt().coerceIn(0, 100),
            startMs = offset?.let { (it / AZURE_TICKS_PER_MILLI).toInt() },
            endMs = if (offset != null && duration != null) ((offset + duration) / AZURE_TICKS_PER_MILLI).toInt() else null,
        )
    }

    return AssessResult(
        accuracy = assessment?.doubleField("AccuracyScore"),
        fluency = assessment?.doubleField("FluencyScore"),
        prosody = assessment?.doubleField("ProsodyScore"),
        completeness = assessment?.doubleField("CompletenessScore"),
        total = assessment?.doubleField("PronScore"),
        issues = issues,
        words = words,
    )
}

private fun ipaOf(word: JsonObject): String {
    val phonemes = word.arrayField("Phonemes").orEmpty().mapNotNull { element ->
        (element as? JsonObject)?.stringField("Phoneme")
    }
    return if (phonemes.isEmpty()) "" else "/" + phonemes.joinToString(" ") + "/"
}

/** 项目文档只列了误读、多停、少停、平调四类，其余值原样透出，不做猜测翻译。 */
private fun errorLabel(errorType: String): String = when (errorType) {
    "Mispronunciation" -> "误读"
    "UnexpectedBreak" -> "多停"
    "MissingBreak" -> "少停"
    "Monotone" -> "平调"
    else -> errorType
}

private const val WAV_HEADER_BYTES = 44

/** Azure 的 Offset 与 Duration 以 100 纳秒为单位。 */
private const val AZURE_TICKS_PER_MILLI = 10_000L
