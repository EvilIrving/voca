package com.voca.speaker.data.speech

import android.util.Log
import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** 单轮录完提交给语音识别的载荷：同时携带 16kHz PCM 与压缩好的 OGG/Opus（编码器不可用时可为空）。 */
class RecordedAudio(
    val pcm16k: ByteArray,
    val oggOpus: ByteArray? = null,
) {
    val hasOgg: Boolean get() = oggOpus != null && oggOpus.isNotEmpty()
    val isEmpty: Boolean get() = pcm16k.isEmpty() && !hasOgg
}

/** 单次语音识别结果：成文、空语音（未听清）、或归类后的单句错误。 */
sealed interface TranscribeOutcome {
    data class Done(val text: String) : TranscribeOutcome
    data object Empty : TranscribeOutcome
    data class Failed(val notice: String) : TranscribeOutcome
}

/** 语音识别唯一内部接口：客户端与界面层不写任何供应商分支。 */
interface SpeechTranscriber {
    suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome
}

object SpeechTranscriberFactory {

    private val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    fun create(settings: AsrSettings, client: OkHttpClient = sharedClient): SpeechTranscriber? {
        val vendor = settings.provider ?: return null
        if (!settings.ready(vendor)) return null
        return when (vendor) {
            AsrVendor.Qwen -> QwenFlashTranscriber(settings.qwenApiKey, client)
            AsrVendor.Doubao -> DoubaoFlashTranscriber(settings.doubaoApiKey, client)
            AsrVendor.Tencent -> TencentFlashTranscriber(
                appId = settings.tencentAppId,
                secretId = settings.tencentSecretId,
                secretKey = settings.tencentSecretKey,
                client = client,
            )
            AsrVendor.Gemini -> GeminiRestTranscriber(settings.geminiKey, AsrVendor.Gemini.defaultModel, client)
            AsrVendor.OpenAi -> OpenAiTranscriber(settings.openAiKey, client)
        }
    }
}

private val SpeechJson = Json { ignoreUnknownKeys = true; isLenient = true }
private val JsonMediaType = "application/json; charset=utf-8".toMediaType()
private val WavMediaType = "audio/wav".toMediaType()
private val OctetStreamMediaType = "application/octet-stream".toMediaType()

/** 腾讯云语音极速识别与流式合成共用 HMAC-SHA1 签名与 RFC3986 空格转义。 */
internal fun tencentHmacSha1(secretKey: String, origin: String): String {
    val mac = Mac.getInstance("HmacSHA1")
    mac.init(SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), "HmacSHA1"))
    return Pcm.encodeBase64(mac.doFinal(origin.toByteArray(Charsets.UTF_8)))
}

internal fun encodeTencentQueryValue(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

internal fun asrFaultNotice(code: Int, vararg hints: String?): String {
    val mapped = ProviderFault.message("$code", *hints) ?: when (code) {
        401, 403 -> ProviderFault.Key
        402 -> ProviderFault.Quota
        429 -> ProviderFault.Busy
        400, 404 -> ProviderFault.Config
        else -> null
    }
    return if (mapped != null) "语音识别：$mapped" else "语音识别失败，请稍后重试"
}

/**
 * 在整个请求头读取与响应体消费期间都绑定协程取消钩子：
 * 任意时刻取消都会立刻触发 OkHttp Call.cancel() 断开阻塞读，并在退出前安全关闭 Response。
 */
internal suspend fun <T> Call.useCancellable(block: suspend (Response) -> T): T {
    val handle = coroutineContext[Job]?.invokeOnCompletion { cause ->
        if (cause != null) cancel()
    }
    return try {
        execute().use { response ->
            coroutineContext.ensureActive()
            block(response)
        }
    } catch (e: IOException) {
        coroutineContext.ensureActive()
        throw e
    } finally {
        handle?.dispose()
    }
}

/**
 * 千问 qwen3-asr-flash：优先上传体积更小的 OGG/Opus，编码器不可用时退回 16kHz WAV。
 */
internal class QwenFlashTranscriber(
    private val apiKey: String,
    private val client: OkHttpClient,
) : SpeechTranscriber {

    override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome = withContext(Dispatchers.IO) {
        if (audio.isEmpty) return@withContext TranscribeOutcome.Empty
        val request = buildRequest(apiKey, audio)
        try {
            client.newCall(request).useCancellable { response ->
                val raw = response.body.string()
                if (!response.isSuccessful) {
                    Log.w(TAG, "qwen asr ${response.code}: ${raw.take(240)}")
                    return@useCancellable TranscribeOutcome.Failed(asrFaultNotice(response.code, raw))
                }
                parseResponse(raw)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "qwen asr io: ${e.message}")
            TranscribeOutcome.Failed("未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "qwen asr err: ${e.message}")
            TranscribeOutcome.Failed("语音识别失败，请稍后重试")
        }
    }

    internal companion object {
        private const val TAG = "QwenAsr"
        const val ENDPOINT = "https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation"
        const val MODEL = "qwen3-asr-flash"

        fun buildRequest(apiKey: String, audio: RecordedAudio): Request {
            val useOgg = audio.hasOgg
            val mime = if (useOgg) "audio/ogg" else "audio/wav"
            val payload = if (useOgg) audio.oggOpus!! else Pcm.wavBytes(audio.pcm16k)
            val dataUri = "data:$mime;base64,${Pcm.encodeBase64(payload)}"
            val body = buildJsonObject {
                put("model", MODEL)
                putJsonObject("input") {
                    putJsonArray("messages") {
                        add(buildJsonObject {
                            put("role", "user")
                            putJsonArray("content") {
                                add(buildJsonObject { put("audio", dataUri) })
                            }
                        })
                    }
                }
                putJsonObject("parameters") {
                    putJsonObject("asr_options") {
                        put("enable_itn", true)
                    }
                }
            }.toString()
            return Request.Builder()
                .url(ENDPOINT)
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .header("Content-Type", "application/json")
                .header("X-DashScope-SSE", "disable")
                .post(body.toRequestBody(JsonMediaType))
                .build()
        }

        fun parseResponse(raw: String): TranscribeOutcome {
            val root = runCatching { SpeechJson.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return TranscribeOutcome.Failed("语音识别返回异常，请重试")
            val errCode = root["code"]?.jsonPrimitive?.contentOrNull
            if (!errCode.isNullOrBlank()) {
                val errMsg = root["message"]?.jsonPrimitive?.contentOrNull
                Log.w(TAG, "qwen asr error $errCode: $errMsg")
                return TranscribeOutcome.Failed(asrFaultNotice(0, errCode, errMsg))
            }
            val content = root["output"]?.jsonObject
                ?.get("choices")?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject
                ?.get("content")
            val text = when (content) {
                is JsonPrimitive -> content.contentOrNull.orEmpty()
                is JsonArray -> content.mapNotNull { item ->
                    (item as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                }.joinToString("")
                else -> ""
            }.trim()
            return if (text.isEmpty()) TranscribeOutcome.Empty else TranscribeOutcome.Done(text)
        }
    }
}

/**
 * 豆包极速版语音识别（volc.bigasr.auc_turbo）：单次 HTTP 整段识别，支持 OGG/Opus 与 WAV。
 */
internal class DoubaoFlashTranscriber(
    private val apiKey: String,
    private val client: OkHttpClient,
) : SpeechTranscriber {

    override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome = withContext(Dispatchers.IO) {
        if (audio.isEmpty) return@withContext TranscribeOutcome.Empty
        val request = buildRequest(apiKey, audio)
        try {
            client.newCall(request).useCancellable { response ->
                val raw = response.body.string()
                val apiStatus = response.header("X-Api-Status-Code")
                val apiMessage = response.header("X-Api-Message")
                if (!response.isSuccessful) {
                    Log.w(TAG, "doubao asr ${response.code} ($apiStatus): ${raw.take(240)}")
                    return@useCancellable TranscribeOutcome.Failed(asrFaultNotice(response.code, apiStatus, apiMessage, raw))
                }
                parseResponse(raw, apiStatus, apiMessage)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "doubao asr io: ${e.message}")
            TranscribeOutcome.Failed("未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "doubao asr err: ${e.message}")
            TranscribeOutcome.Failed("语音识别失败，请稍后重试")
        }
    }

    internal companion object {
        private const val TAG = "DoubaoAsr"
        const val ENDPOINT = "https://openspeech.bytedance.com/api/v3/auc/bigmodel/recognize/flash"
        const val RESOURCE_ID = "volc.bigasr.auc_turbo"
        const val STATUS_OK = "20000000"
        const val STATUS_SILENT = "20000003"

        fun buildRequest(apiKey: String, audio: RecordedAudio, requestId: String = UUID.randomUUID().toString()): Request {
            val useOgg = audio.hasOgg
            val format = if (useOgg) "ogg" else "wav"
            val payload = if (useOgg) audio.oggOpus!! else Pcm.wavBytes(audio.pcm16k)
            val body = buildJsonObject {
                putJsonObject("user") { put("uid", "voca") }
                putJsonObject("audio") {
                    put("format", format)
                    put("data", Pcm.encodeBase64(payload))
                }
                putJsonObject("request") {
                    put("model_name", "bigmodel")
                    put("enable_itn", true)
                    put("enable_punc", true)
                }
            }.toString()
            return Request.Builder()
                .url(ENDPOINT)
                .header("X-Api-Key", apiKey.trim())
                .header("X-Api-Resource-Id", RESOURCE_ID)
                .header("X-Api-Request-Id", requestId)
                .header("X-Api-Sequence", "-1")
                .header("Content-Type", "application/json")
                .post(body.toRequestBody(JsonMediaType))
                .build()
        }

        fun parseResponse(raw: String, apiStatus: String?, apiMessage: String?): TranscribeOutcome {
            if (apiStatus == STATUS_SILENT) return TranscribeOutcome.Empty
            if (!apiStatus.isNullOrBlank() && apiStatus != STATUS_OK) {
                Log.w(TAG, "doubao asr status=$apiStatus msg=$apiMessage")
                return TranscribeOutcome.Failed(asrFaultNotice(0, apiStatus, apiMessage, raw))
            }
            val root = runCatching { SpeechJson.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return TranscribeOutcome.Failed("语音识别返回异常，请重试")
            val text = root["result"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            return if (text.isEmpty()) TranscribeOutcome.Empty else TranscribeOutcome.Done(text)
        }
    }
}

/**
 * 腾讯云录音文件极速版（16k_zh_large 普方英大模型）：单次二进制 POST，HMAC-SHA1 签名直填 Authorization 头。
 */
internal class TencentFlashTranscriber(
    private val appId: String,
    private val secretId: String,
    private val secretKey: String,
    private val client: OkHttpClient,
) : SpeechTranscriber {

    override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome = withContext(Dispatchers.IO) {
        if (audio.isEmpty) return@withContext TranscribeOutcome.Empty
        val request = buildRequest(appId, secretId, secretKey, audio)
        try {
            client.newCall(request).useCancellable { response ->
                val raw = response.body.string()
                if (!response.isSuccessful) {
                    Log.w(TAG, "tencent asr ${response.code}: ${raw.take(240)}")
                    return@useCancellable TranscribeOutcome.Failed(asrFaultNotice(response.code, raw))
                }
                parseResponse(raw)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "tencent asr io: ${e.message}")
            TranscribeOutcome.Failed("未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "tencent asr err: ${e.message}")
            TranscribeOutcome.Failed("语音识别失败，请稍后重试")
        }
    }

    internal companion object {
        private const val TAG = "TencentAsr"
        const val HOST = "asr.cloud.tencent.com"
        const val PATH_PREFIX = "/asr/flash/v1/"
        const val ENGINE_TYPE = "16k_zh_large"

        fun queryParams(secretId: String, format: String, nowSeconds: Long): Map<String, String> = mapOf(
            "engine_type" to ENGINE_TYPE,
            "secretid" to secretId.trim(),
            "timestamp" to nowSeconds.toString(),
            "voice_format" to format,
        )

        fun signOrigin(appId: String, params: Map<String, String>): String {
            val sortedQuery = params.entries
                .sortedBy { it.key }
                .joinToString("&") { "${it.key}=${it.value}" }
            return "POST$HOST$PATH_PREFIX${appId.trim()}?$sortedQuery"
        }

        fun signOrigin(appId: String, secretId: String, format: String, nowSeconds: Long): String =
            signOrigin(appId, queryParams(secretId, format, nowSeconds))

        fun buildRequest(
            appId: String,
            secretId: String,
            secretKey: String,
            audio: RecordedAudio,
            nowSeconds: Long = System.currentTimeMillis() / 1000L,
        ): Request {
            val cleanAppId = appId.trim()
            val useOgg = audio.hasOgg
            val format = if (useOgg) "ogg-opus" else "wav"
            val payload = if (useOgg) audio.oggOpus!! else Pcm.wavBytes(audio.pcm16k)
            val params = queryParams(secretId, format, nowSeconds)
            val signature = tencentHmacSha1(secretKey.trim(), signOrigin(cleanAppId, params))
            val encodedQuery = params.entries
                .sortedBy { it.key }
                .joinToString("&") { "${it.key}=${encodeTencentQueryValue(it.value)}" }
            return Request.Builder()
                .url("https://$HOST$PATH_PREFIX$cleanAppId?$encodedQuery")
                .header("Authorization", signature)
                .post(payload.toRequestBody(OctetStreamMediaType))
                .build()
        }

        fun faultNotice(code: Int, message: String?): String = when (code) {
            4001, 4002, 4003 -> "语音识别：${ProviderFault.Key}"
            4004, 4005 -> "语音识别：${ProviderFault.Quota}"
            4006 -> "语音识别：${ProviderFault.Busy}"
            else -> asrFaultNotice(0, "$code", message)
        }

        fun parseResponse(raw: String): TranscribeOutcome {
            val root = runCatching { SpeechJson.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return TranscribeOutcome.Failed("语音识别返回异常，请重试")
            val code = root["code"]?.jsonPrimitive?.intOrNull
                ?: return TranscribeOutcome.Failed("语音识别返回异常，请重试")
            if (code != 0) {
                val message = root["message"]?.jsonPrimitive?.contentOrNull
                Log.w(TAG, "tencent asr code=$code msg=$message")
                return TranscribeOutcome.Failed(faultNotice(code, message))
            }
            val flashResult = root["flash_result"] as? JsonArray
            val flashTexts = flashResult?.mapNotNull { item ->
                (item as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            }.orEmpty()
            val nestedSentences = if (flashTexts.isNotEmpty()) {
                emptyList()
            } else {
                flashResult?.flatMap { item ->
                    ((item as? JsonObject)?.get("sentence_list") as? JsonArray).orEmpty().mapNotNull { sent ->
                        (sent as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    }
                }.orEmpty()
            }
            val topSentences = if (flashTexts.isNotEmpty() || nestedSentences.isNotEmpty()) {
                emptyList()
            } else {
                (root["sentence_list"] as? JsonArray).orEmpty().mapNotNull { sent ->
                    (sent as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                }
            }
            val joined = when {
                flashTexts.isNotEmpty() -> flashTexts.joinToString(" ")
                nestedSentences.isNotEmpty() -> nestedSentences.joinToString(" ")
                else -> topSentences.joinToString(" ")
            }.trim()
            return if (joined.isEmpty()) TranscribeOutcome.Empty else TranscribeOutcome.Done(joined)
        }
    }
}

/**
 * Gemini 语音转写（gemini-3.5-transcribe）：单次 REST inlineData 上传，优先 OGG/Opus，回退 WAV。
 */
internal class GeminiRestTranscriber(
    private val apiKey: String,
    private val model: String = AsrVendor.Gemini.defaultModel,
    private val client: OkHttpClient,
) : SpeechTranscriber {

    override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome = withContext(Dispatchers.IO) {
        if (audio.isEmpty) return@withContext TranscribeOutcome.Empty
        val request = buildRequest(apiKey, audio, model)
        try {
            client.newCall(request).useCancellable { response ->
                val raw = response.body.string()
                if (!response.isSuccessful) {
                    Log.w(TAG, "gemini asr ${response.code}: ${raw.take(240)}")
                    return@useCancellable TranscribeOutcome.Failed(asrFaultNotice(response.code, raw))
                }
                parseResponse(raw)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "gemini asr io: ${e.message}")
            TranscribeOutcome.Failed("未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "gemini asr err: ${e.message}")
            TranscribeOutcome.Failed("语音识别失败，请稍后重试")
        }
    }

    internal companion object {
        private const val TAG = "GeminiAsr"
        const val ENDPOINT_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
        const val PROMPT = "Transcribe this speech accurately verbatim. Output only the spoken words without commentary."
        val MODEL: String = AsrVendor.Gemini.defaultModel

        fun buildRequest(apiKey: String, audio: RecordedAudio, model: String = MODEL): Request {
            val useOgg = audio.hasOgg
            val mime = if (useOgg) "audio/ogg" else "audio/wav"
            val payload = if (useOgg) audio.oggOpus!! else Pcm.wavBytes(audio.pcm16k)
            val body = buildJsonObject {
                putJsonArray("contents") {
                    add(buildJsonObject {
                        putJsonArray("parts") {
                            add(buildJsonObject {
                                putJsonObject("inlineData") {
                                    put("mimeType", mime)
                                    put("data", Pcm.encodeBase64(payload))
                                }
                            })
                            add(buildJsonObject { put("text", PROMPT) })
                        }
                    })
                }
            }.toString()
            return Request.Builder()
                .url("$ENDPOINT_BASE/$model:generateContent?key=${apiKey.trim()}")
                .header("Content-Type", "application/json")
                .post(body.toRequestBody(JsonMediaType))
                .build()
        }

        fun parseResponse(raw: String): TranscribeOutcome {
            val root = runCatching { SpeechJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                ?: return TranscribeOutcome.Failed("语音识别返回异常，请重试")
            (root["error"] as? JsonObject)?.let { err ->
                val code = (err["code"] as? JsonPrimitive)?.intOrNull ?: 0
                val status = (err["status"] as? JsonPrimitive)?.contentOrNull
                val msg = (err["message"] as? JsonPrimitive)?.contentOrNull
                Log.w(TAG, "gemini asr error $code/$status: $msg")
                return TranscribeOutcome.Failed(asrFaultNotice(code, status, msg))
            }
            val parts = (root["candidates"] as? JsonArray)?.firstOrNull()?.let { it as? JsonObject }
                ?.get("content")?.let { it as? JsonObject }
                ?.get("parts") as? JsonArray
                ?: return TranscribeOutcome.Empty
            // 专用转写模型把结果放在 audioTranscription.text，通用多模态回退到普通 text。
            val transcribed = parts.mapNotNull { part ->
                ((part as? JsonObject)?.get("audioTranscription") as? JsonObject)
                    ?.get("text")?.let { it as? JsonPrimitive }?.contentOrNull
            }.joinToString("").trim()
            if (transcribed.isNotEmpty()) return TranscribeOutcome.Done(transcribed)

            val plain = parts.mapNotNull { part ->
                val obj = part as? JsonObject ?: return@mapNotNull null
                if ((obj["thought"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
                (obj["text"] as? JsonPrimitive)?.contentOrNull
            }.joinToString("").trim()
            return if (plain.isEmpty()) TranscribeOutcome.Empty else TranscribeOutcome.Done(plain)
        }
    }
}

/**
 * OpenAI 转写接口（gpt-4o-transcribe）：标准 multipart/form-data WAV 上传。
 */
internal class OpenAiTranscriber(
    private val apiKey: String,
    private val client: OkHttpClient,
    private val model: String = AsrVendor.OpenAi.defaultModel,
) : SpeechTranscriber {

    override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome = withContext(Dispatchers.IO) {
        if (audio.pcm16k.isEmpty()) return@withContext TranscribeOutcome.Empty
        val request = buildRequest(apiKey, audio.pcm16k, model)
        try {
            client.newCall(request).useCancellable { response ->
                val raw = response.body.string()
                if (!response.isSuccessful) {
                    Log.w(TAG, "openai asr ${response.code}: ${raw.take(240)}")
                    return@useCancellable TranscribeOutcome.Failed(asrFaultNotice(response.code, raw))
                }
                parseResponse(raw)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "openai asr io: ${e.message}")
            TranscribeOutcome.Failed("未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "openai asr err: ${e.message}")
            TranscribeOutcome.Failed("语音识别失败，请稍后重试")
        }
    }

    internal companion object {
        private const val TAG = "OpenAiAsr"
        const val ENDPOINT = "https://api.openai.com/v1/audio/transcriptions"
        val MODEL: String = AsrVendor.OpenAi.defaultModel

        fun buildRequest(apiKey: String, pcm16k: ByteArray, model: String = MODEL): Request {
            val wav = Pcm.wavBytes(pcm16k)
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", model)
                .addFormDataPart("file", "speech.wav", wav.toRequestBody(WavMediaType))
                .build()
            return Request.Builder()
                .url(ENDPOINT)
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .post(multipart)
                .build()
        }

        fun parseResponse(raw: String): TranscribeOutcome {
            val root = runCatching { SpeechJson.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return TranscribeOutcome.Failed("语音识别返回异常，请重试")
            val text = root["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            return if (text.isEmpty()) TranscribeOutcome.Empty else TranscribeOutcome.Done(text)
        }
    }
}
