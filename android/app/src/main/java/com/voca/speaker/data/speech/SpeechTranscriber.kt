package com.voca.speaker.data.speech

import android.util.Log
import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import java.io.IOException
import java.net.URLEncoder
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString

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
            AsrVendor.Tencent -> TencentRealtimeTranscriber(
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
 * 千问 qwen-audio-3.1-asr-flash：优先上传体积更小的 OGG/Opus，编码器不可用时退回 16kHz WAV。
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
                    if (isNoWordsResponse(raw)) return@useCancellable TranscribeOutcome.Empty
                    Log.w(TAG, "qwen asr ${response.code}: ${raw.take(240)}")
                    DiagLog.log("ASR", "qwen http=${response.code} body=${raw.take(180)}")
                    return@useCancellable TranscribeOutcome.Failed(asrFaultNotice(response.code, raw))
                }
                parseResponse(raw)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "qwen asr io: ${e.message}")
            DiagLog.log("ASR", "qwen io=${e.message}")
            TranscribeOutcome.Failed("未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "qwen asr err: ${e.message}")
            DiagLog.log("ASR", "qwen err=${e.message}")
            TranscribeOutcome.Failed("语音识别失败，请稍后重试")
        }
    }

    internal companion object {
        private const val TAG = "QwenAsr"
        private const val OGG_SAMPLE_RATE = 48_000
        const val ENDPOINT = "https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation"
        val MODEL: String = AsrVendor.Qwen.defaultModel

        fun buildRequest(apiKey: String, audio: RecordedAudio): Request {
            val useOgg = audio.hasOgg
            val mime = if (useOgg) "audio/ogg" else "audio/wav"
            val format = if (useOgg) "ogg" else "wav"
            val sampleRate = if (useOgg) OGG_SAMPLE_RATE else Pcm.UPLINK_RATE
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
                    put("format", format)
                    put("sample_rate", sampleRate)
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

        internal fun isNoWordsResponse(raw: String): Boolean {
            val root = runCatching { SpeechJson.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return false
            val msg = (root["message"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            return msg.contains("ASR_RESPONSE_HAVE_NO_WORDS", ignoreCase = true)
        }

        fun parseResponse(raw: String): TranscribeOutcome {
            val root = runCatching { SpeechJson.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return TranscribeOutcome.Failed("语音识别返回异常，请重试")
            val errCode = root["code"]?.jsonPrimitive?.contentOrNull
            if (!errCode.isNullOrBlank()) {
                val errMsg = root["message"]?.jsonPrimitive?.contentOrNull
                if (errMsg?.contains("ASR_RESPONSE_HAVE_NO_WORDS", ignoreCase = true) == true) {
                    return TranscribeOutcome.Empty
                }
                Log.w(TAG, "qwen asr error $errCode: $errMsg")
                DiagLog.log("ASR", "qwen code=$errCode msg=${errMsg.orEmpty().take(160)}")
                return TranscribeOutcome.Failed(asrFaultNotice(0, errCode, errMsg))
            }
            val output = root["output"] as? JsonObject ?: return TranscribeOutcome.Empty
            val text = extractOutputText(output)
                ?: extractOutputText(output["output"] as? JsonObject)
                ?: ""
            val trimmed = text.trim()
            return if (trimmed.isEmpty()) TranscribeOutcome.Empty else TranscribeOutcome.Done(trimmed)
        }

        private fun extractOutputText(node: JsonObject?): String? {
            if (node == null) return null
            val direct = (node["text"] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!direct.isNullOrEmpty()) return direct
            val sentence = (node["sentence"] as? JsonObject)
                ?.get("text")?.let { it as? JsonPrimitive }?.contentOrNull?.trim()
            if (!sentence.isNullOrEmpty()) return sentence
            val sentences = (node["sentences"] as? JsonArray)?.mapNotNull { item ->
                (item as? JsonObject)?.get("text")?.let { it as? JsonPrimitive }?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() }
            }?.joinToString(" ")?.trim()
            if (!sentences.isNullOrEmpty()) return sentences
            return null
        }
    }
}

/**
 * 豆包 Seed-ASR 2.0 极速识别（volc.seedasr.auc）：单次 HTTP 整段识别，支持 OGG/Opus 与 WAV。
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
                    DiagLog.log("ASR", "doubao http=${response.code} status=$apiStatus msg=${apiMessage.orEmpty().take(120)}")
                    return@useCancellable TranscribeOutcome.Failed(asrFaultNotice(response.code, apiStatus, apiMessage, raw))
                }
                parseResponse(raw, apiStatus, apiMessage)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "doubao asr io: ${e.message}")
            DiagLog.log("ASR", "doubao io=${e.message}")
            TranscribeOutcome.Failed("未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "doubao asr err: ${e.message}")
            DiagLog.log("ASR", "doubao err=${e.message}")
            TranscribeOutcome.Failed("语音识别失败，请稍后重试")
        }
    }

    internal companion object {
        private const val TAG = "DoubaoAsr"
        const val ENDPOINT = "https://openspeech.bytedance.com/api/v3/auc/bigmodel/recognize/flash"
        val RESOURCE_ID: String = AsrVendor.Doubao.defaultModel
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
 * 腾讯云混元语音识别（Hy-ASR-3.0-preview 大模型 2.0）：仅开放实时 WebSocket，
 * 松手后建连等待握手回执，将 16kHz 单声道 PCM 按 6400 字节分片发送并在 final=1 时收敛全部稳态句段。
 */
internal class TencentRealtimeTranscriber(
    private val appId: String,
    private val secretId: String,
    private val secretKey: String,
    private val client: OkHttpClient,
    private val chunkDelayMs: Long = DEFAULT_CHUNK_DELAY_MS,
    private val openSocket: (String, WebSocketListener) -> WebSocket = { url, listener ->
        client.newWebSocket(Request.Builder().url(url).build(), listener)
    },
) : SpeechTranscriber {

    override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome = withContext(Dispatchers.IO) {
        val pcm = audio.pcm16k
        if (pcm.isEmpty()) return@withContext TranscribeOutcome.Empty
        val ready = CompletableDeferred<Unit>()
        val outcome = CompletableDeferred<TranscribeOutcome>()
        val slices = TreeMap<Int, Pair<Int, String>>()
        val lock = Any()
        val url = buildUrl(appId, secretId, secretKey)
        val socket = openSocket(
            url,
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val root = runCatching { SpeechJson.parseToJsonElement(text) as? JsonObject }.getOrNull()
                        ?: return
                    val code = (root["code"] as? JsonPrimitive)?.intOrNull
                    if (code != null && code != 0) {
                        val msg = (root["message"] as? JsonPrimitive)?.contentOrNull
                        Log.w(TAG, "tencent asr code=$code msg=$msg")
                        DiagLog.log("ASR", "tencent code=$code msg=${msg.orEmpty().take(160)}")
                        outcome.complete(TranscribeOutcome.Failed(faultNotice(code, msg)))
                        ready.complete(Unit)
                        return
                    }
                    if (code == 0) ready.complete(Unit)
                    (root["result"] as? JsonObject)?.let { res ->
                        val index = (res["index"] as? JsonPrimitive)?.intOrNull ?: 0
                        val sliceType = (res["slice_type"] as? JsonPrimitive)?.intOrNull ?: 0
                        val str = (res["voice_text_str"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                        if (str.isNotEmpty()) {
                            synchronized(lock) {
                                val prev = slices[index]
                                if (prev == null || sliceType >= prev.first) {
                                    slices[index] = sliceType to str
                                }
                            }
                        }
                    }
                    if ((root["final"] as? JsonPrimitive)?.intOrNull == 1) {
                        val joined = synchronized(lock) {
                            slices.values.joinToString(" ") { it.second }.trim()
                        }
                        outcome.complete(if (joined.isEmpty()) TranscribeOutcome.Empty else TranscribeOutcome.Done(joined))
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val code = response?.code ?: 0
                    val body = runCatching { response?.body?.string() }.getOrNull()
                    Log.w(TAG, "tencent asr fail code=$code err=${t.message}")
                    DiagLog.log("ASR", "tencent fail code=$code err=${t.message.orEmpty().take(160)}")
                    val notice = if (code > 0) asrFaultNotice(code, body, t.message) else "未连通，请检查网络"
                    outcome.complete(TranscribeOutcome.Failed(notice))
                    ready.complete(Unit)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!outcome.isCompleted) {
                        val joined = synchronized(lock) {
                            slices.values.joinToString(" ") { it.second }.trim()
                        }
                        if (joined.isNotEmpty()) {
                            outcome.complete(TranscribeOutcome.Done(joined))
                        } else {
                            val notice = if (code == 1000) "语音识别连接中断，请重试" else asrFaultNotice(code, reason)
                            outcome.complete(TranscribeOutcome.Failed(notice))
                        }
                    }
                    ready.complete(Unit)
                }
            },
        )
        try {
            val started = withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) {
                ready.await()
                true
            }
            if (outcome.isCompleted) return@withContext outcome.await()
            if (started != true) return@withContext TranscribeOutcome.Failed("未连通，请检查网络")
            var offset = 0
            while (offset < pcm.size) {
                coroutineContext.ensureActive()
                if (outcome.isCompleted) return@withContext outcome.await()
                val end = (offset + CHUNK_BYTES).coerceAtMost(pcm.size)
                if (!socket.send(pcm.copyOfRange(offset, end).toByteString())) {
                    return@withContext if (outcome.isCompleted) outcome.await() else TranscribeOutcome.Failed("未连通，请检查网络")
                }
                offset = end
                if (offset < pcm.size && chunkDelayMs > 0L) delay(chunkDelayMs)
            }
            if (!socket.send(END_FRAME)) {
                return@withContext if (outcome.isCompleted) outcome.await() else TranscribeOutcome.Failed("未连通，请检查网络")
            }
            withTimeoutOrNull(RESULT_TIMEOUT_MS) { outcome.await() }
                ?: TranscribeOutcome.Failed("语音识别超时，请稍后重试")
        } catch (e: CancellationException) {
            socket.cancel()
            throw e
        } finally {
            socket.close(1000, null)
        }
    }

    internal companion object {
        private const val TAG = "TencentAsr"
        const val HOST = "asr.cloud.tencent.com"
        const val PATH_PREFIX = "/asr/v2/"
        val ENGINE_MODEL_TYPE: String = AsrVendor.Tencent.defaultModel
        const val VOICE_FORMAT_PCM = "1"
        const val END_FRAME = """{"type":"end"}"""
        const val CHUNK_BYTES = 6_400
        private const val DEFAULT_CHUNK_DELAY_MS = 10L
        private const val HANDSHAKE_TIMEOUT_MS = 10_000L
        private const val RESULT_TIMEOUT_MS = 25_000L

        fun queryParams(
            secretId: String,
            voiceId: String,
            nowSeconds: Long,
            nonce: Int,
        ): Map<String, String> = mapOf(
            "engine_model_type" to ENGINE_MODEL_TYPE,
            "expired" to (nowSeconds + 3600L).toString(),
            "nonce" to nonce.toString(),
            "secretid" to secretId.trim(),
            "timestamp" to nowSeconds.toString(),
            "voice_format" to VOICE_FORMAT_PCM,
            "voice_id" to voiceId,
        )

        fun signOrigin(appId: String, params: Map<String, String>): String {
            val sortedQuery = params.entries
                .sortedBy { it.key }
                .filter { it.key != "signature" }
                .joinToString("&") { "${it.key}=${it.value}" }
            return "$HOST$PATH_PREFIX${appId.trim()}?$sortedQuery"
        }

        fun buildUrl(
            appId: String,
            secretId: String,
            secretKey: String,
            voiceId: String = UUID.randomUUID().toString(),
            nowSeconds: Long = System.currentTimeMillis() / 1000L,
            nonce: Int = ThreadLocalRandom.current().nextInt(100_000, 999_999),
        ): String {
            val cleanAppId = appId.trim()
            val params = queryParams(secretId, voiceId, nowSeconds, nonce)
            val signature = tencentHmacSha1(secretKey.trim(), signOrigin(cleanAppId, params))
            val encodedQuery = params.entries
                .sortedBy { it.key }
                .joinToString("&") { "${it.key}=${encodeTencentQueryValue(it.value)}" }
            return "wss://$HOST$PATH_PREFIX$cleanAppId?$encodedQuery&signature=${encodeTencentQueryValue(signature)}"
        }

        fun faultNotice(code: Int, message: String?): String = when (code) {
            4001, 4002, 4003 -> "语音识别：${ProviderFault.Key}"
            4004, 4005 -> "语音识别：${ProviderFault.Quota}"
            4006 -> "语音识别：${ProviderFault.Busy}"
            else -> asrFaultNotice(0, "$code", message)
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
 * OpenAI 转写接口（gpt-transcribe）：标准 multipart/form-data WAV 上传。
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
