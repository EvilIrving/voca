package com.voca.speaker.data.speech

import android.util.Log
import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
        val key = settings.keyOf(vendor)
        return when (vendor) {
            AsrVendor.Qwen -> QwenFlashTranscriber(key, client)
            AsrVendor.Doubao -> DoubaoFlashTranscriber(key, client)
            AsrVendor.Gemini -> GeminiLiveTranscriber(key, client)
            AsrVendor.OpenAi -> OpenAiTranscriber(key, client)
        }
    }
}

private val SpeechJson = Json { ignoreUnknownKeys = true; isLenient = true }
private val JsonMediaType = "application/json; charset=utf-8".toMediaType()
private val WavMediaType = "audio/wav".toMediaType()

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
 * Gemini 专用转写（gemini-3.5-transcribe-live）：单轮短连接推送 16kHz PCM 后即关，不维持长会话。
 */
internal class GeminiLiveTranscriber(
    private val apiKey: String,
    private val client: OkHttpClient,
) : SpeechTranscriber {

    override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome = withContext(Dispatchers.IO) {
        if (audio.pcm16k.isEmpty()) return@withContext TranscribeOutcome.Empty
        val result = CompletableDeferred<TranscribeOutcome>()
        val transcript = StringBuffer()
        val sentAudio = AtomicBoolean(false)
        val request = Request.Builder().url("$WS_BASE?key=${apiKey.trim()}").build()

        val ws = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(setupMessage())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleMessage(webSocket, text, audio.pcm16k, sentAudio, transcript, result)
                }

                override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                    handleMessage(webSocket, bytes.utf8(), audio.pcm16k, sentAudio, transcript, result)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    finishOnClose(code, reason, transcript, result)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    finishOnClose(code, reason, transcript, result)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val code = response?.code ?: 0
                    val body = runCatching { response?.body?.string() }.getOrNull()
                    Log.w(TAG, "gemini asr fail code=$code err=${t.message}")
                    if (!result.isCompleted) {
                        val notice = if (code > 0) asrFaultNotice(code, body, t.message) else "未连通，请检查网络"
                        result.complete(TranscribeOutcome.Failed(notice))
                    }
                }
            },
        )

        try {
            val outcome = withTimeoutOrNull(TIMEOUT_MS) { result.await() }
            if (outcome != null) {
                ws.close(1000, "done")
                outcome
            } else {
                ws.cancel()
                val partial = transcript.toString().trim()
                if (partial.isNotEmpty()) TranscribeOutcome.Done(partial)
                else TranscribeOutcome.Failed("语音识别超时，请重试")
            }
        } catch (e: CancellationException) {
            ws.cancel()
            throw e
        }
    }

    private fun handleMessage(
        ws: WebSocket,
        raw: String,
        pcm16k: ByteArray,
        sentAudio: AtomicBoolean,
        transcript: StringBuffer,
        result: CompletableDeferred<TranscribeOutcome>,
    ) {
        val obj = runCatching { SpeechJson.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        if (obj.containsKey("setupComplete") && sentAudio.compareAndSet(false, true)) {
            var offset = 0
            while (offset < pcm16k.size) {
                val end = minOf(offset + CHUNK_BYTES, pcm16k.size)
                val slice = pcm16k.copyOfRange(offset, end)
                if (!ws.send(audioChunkMessage(slice))) {
                    Log.w(TAG, "gemini asr outbound queue full at $offset/${pcm16k.size}")
                    ws.cancel()
                    result.complete(TranscribeOutcome.Failed("语音过长或网络拥堵，请分段重试"))
                    return
                }
                offset = end
            }
            if (!ws.send(audioEndMessage())) {
                ws.cancel()
                result.complete(TranscribeOutcome.Failed("语音识别发送失败，请重试"))
            }
            return
        }
        val content = obj["serverContent"]?.jsonObject ?: return
        content["inputTranscription"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull?.let { chunk ->
            transcript.append(chunk)
        }
        val done = content["generationComplete"]?.jsonPrimitive?.booleanOrNull == true ||
            content["turnComplete"]?.jsonPrimitive?.booleanOrNull == true
        if (done && !result.isCompleted) {
            val text = transcript.toString().trim()
            result.complete(if (text.isEmpty()) TranscribeOutcome.Empty else TranscribeOutcome.Done(text))
        }
    }

    private fun finishOnClose(
        code: Int,
        reason: String,
        transcript: StringBuffer,
        result: CompletableDeferred<TranscribeOutcome>,
    ) {
        if (result.isCompleted) return
        val text = transcript.toString().trim()
        if (text.isNotEmpty()) {
            result.complete(TranscribeOutcome.Done(text))
        } else if (code == 1000) {
            result.complete(TranscribeOutcome.Empty)
        } else {
            Log.w(TAG, "gemini asr closed $code: $reason")
            result.complete(TranscribeOutcome.Failed(asrFaultNotice(code, reason)))
        }
    }

    internal companion object {
        private const val TAG = "GeminiAsr"
        const val MODEL = "models/gemini-3.5-transcribe-live"
        const val WS_BASE =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        private const val CHUNK_BYTES = 6_400 // 200ms @ 16kHz PCM16
        private const val TIMEOUT_MS = 30_000L

        fun setupMessage(): String = buildJsonObject {
            putJsonObject("setup") {
                put("model", MODEL)
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") { add(JsonPrimitive("TEXT")) }
                }
                putJsonObject("inputAudioTranscription") {}
            }
        }.toString()

        fun audioChunkMessage(pcm: ByteArray): String = buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("audio") {
                    put("mimeType", "audio/pcm;rate=16000")
                    put("data", Pcm.encodeBase64(pcm))
                }
            }
        }.toString()

        fun audioEndMessage(): String = buildJsonObject {
            putJsonObject("realtimeInput") { put("audioStreamEnd", true) }
        }.toString()
    }
}

/**
 * OpenAI 转写接口（gpt-4o-mini-transcribe）：标准 multipart/form-data WAV 上传。
 */
internal class OpenAiTranscriber(
    private val apiKey: String,
    private val client: OkHttpClient,
) : SpeechTranscriber {

    override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome = withContext(Dispatchers.IO) {
        if (audio.pcm16k.isEmpty()) return@withContext TranscribeOutcome.Empty
        val request = buildRequest(apiKey, audio.pcm16k)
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
        const val MODEL = "gpt-4o-mini-transcribe"

        fun buildRequest(apiKey: String, pcm16k: ByteArray): Request {
            val wav = Pcm.wavBytes(pcm16k)
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", MODEL)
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
