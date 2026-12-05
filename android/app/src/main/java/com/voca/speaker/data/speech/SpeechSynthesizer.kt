package com.voca.speaker.data.speech

import android.util.Log
import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVendor
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/** 语音合成结果：正常播完，或归类后的单句错误。 */
sealed interface TtsResult {
    data object Done : TtsResult
    data class Failed(val notice: String) : TtsResult
}

/**
 * 流式语音合成会话：边接收文本增量边推送 24kHz PCM16 音频块，cancel 立即断流。
 * 调用方不感知底层是全双工 WebSocket 还是按句 HTTP 流水线。
 */
interface StreamingTtsSession {
    suspend fun pushText(delta: String)
    suspend fun finish(): TtsResult
    fun cancel()
}

/** 语音合成唯一内部接口：主对话边出字边出声与评测/生词单句朗读共用同一套实现。 */
interface SpeechSynthesizer {
    fun openStream(onAudio: (ByteArray) -> Unit): StreamingTtsSession
    suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult
}

object SpeechSynthesizerFactory {

    private val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    fun create(settings: TtsSettings, client: OkHttpClient = sharedClient): SpeechSynthesizer? {
        val vendor = settings.provider ?: return null
        if (!settings.ready(vendor)) return null
        val voice = settings.voiceOf(vendor)
        return when (vendor) {
            TtsVendor.Qwen -> QwenRealtimeTts(settings.qwenApiKey, voice, client)
            TtsVendor.Doubao -> DoubaoRealtimeTts(settings.doubaoApiKey, voice, client)
            TtsVendor.Tencent -> TencentRealtimeTts(
                appId = settings.tencentAppId,
                secretId = settings.tencentSecretId,
                secretKey = settings.tencentSecretKey,
                voiceType = voice,
                client = client,
            )
            TtsVendor.Gemini -> GeminiRestTts(settings.geminiKey, voice, client)
            TtsVendor.OpenAi -> OpenAiRealtimeTts(settings.openAiKey, voice, client)
            TtsVendor.Azure -> AzureRestTts(settings.azureKey, settings.azureRegion, voice, client)
        }
    }
}

private val TtsJson = Json { ignoreUnknownKeys = true; isLenient = true }
private val TtsJsonMedia = "application/json; charset=utf-8".toMediaType()
private val SsmlMedia = "application/ssml+xml".toMediaType()

internal fun ttsFaultNotice(code: Int, vararg hints: String?): String {
    val mapped = ProviderFault.message("$code", *hints) ?: when (code) {
        401, 403 -> ProviderFault.Key
        402 -> ProviderFault.Quota
        429 -> ProviderFault.Busy
        400, 404 -> ProviderFault.Config
        else -> null
    }
    return if (mapped != null) "语音合成：$mapped" else "语音合成失败，请稍后重试"
}

/** 保证交付给 16 位单声道播放器的每一块 PCM 都是偶数字节，避免跨帧奇数边界错位。 */
internal class PcmByteAligner(private val sink: (ByteArray) -> Unit) {
    private var carry = -1

    fun offer(chunk: ByteArray, length: Int = chunk.size) {
        if (length <= 0) return
        val total = length + if (carry >= 0) 1 else 0
        val aligned = total and 1.inv()
        if (aligned <= 0) {
            carry = chunk[0].toInt() and 0xFF
            return
        }
        if (carry < 0 && aligned == chunk.size) {
            sink(chunk)
            return
        }
        val out = ByteArray(aligned)
        var dst = 0
        if (carry >= 0) {
            out[dst++] = carry.toByte()
            carry = -1
        }
        val copyLen = aligned - dst
        System.arraycopy(chunk, 0, out, dst, copyLen)
        if (length > copyLen) carry = chunk[copyLen].toInt() and 0xFF
        sink(out)
    }
}

/**
 * 千问 qwen-audio-3.1-tts-flash：百炼 inference 双向 WebSocket，
 * 经 run-task / continue-task / finish-task 边送增量文本边收 24kHz 二进制 PCM 帧。
 */
internal class QwenRealtimeTts(
    private val apiKey: String,
    private val voice: String,
    private val client: OkHttpClient,
    private val openSocket: (Request, WebSocketListener) -> WebSocket = { request, listener ->
        client.newWebSocket(request, listener)
    },
) : SpeechSynthesizer {

    override fun openStream(onAudio: (ByteArray) -> Unit): StreamingTtsSession =
        Session(apiKey, voice, openSocket, onAudio)

    override suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult {
        val cleaned = SpeechSanitizer.cleanSentence(text)
        if (cleaned.isEmpty()) return TtsResult.Done
        val session = openStream(onAudio)
        return try {
            session.pushText(cleaned)
            session.finish()
        } catch (e: CancellationException) {
            session.cancel()
            throw e
        }
    }

    private class Session(
        apiKey: String,
        private val voice: String,
        openSocket: (Request, WebSocketListener) -> WebSocket,
        onAudio: (ByteArray) -> Unit,
    ) : StreamingTtsSession {

        private val taskId = UUID.randomUUID().toString().replace("-", "")
        private val lock = Any()
        private val pending = mutableListOf<String>()
        private val done = CompletableDeferred<TtsResult>()
        private val aligner = PcmByteAligner(onAudio)
        private var ready = false
        private var finishQueued = false
        private var sentAny = false
        private var closed = false
        private val cancelled = AtomicBoolean(false)

        private val ws: WebSocket = openSocket(
            Request.Builder()
                .url(WS_ENDPOINT)
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(runTaskJson(taskId, voice))
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleEvent(webSocket, text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (cancelled.get()) return
                    val pcm = bytes.toByteArray()
                    if (pcm.isNotEmpty() && !cancelled.get()) aligner.offer(pcm)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    finishOnClose(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    finishOnClose(code, reason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (cancelled.get()) {
                        done.complete(TtsResult.Done)
                        return
                    }
                    synchronized(lock) { closed = true }
                    val code = response?.code ?: 0
                    val body = runCatching { response?.body?.string() }.getOrNull()
                    Log.w(TAG, "qwen tts fail code=$code err=${t.message}")
                    DiagLog.log("TTS", "qwen fail code=$code err=${t.message.orEmpty().take(160)}")
                    val notice = if (code > 0) ttsFaultNotice(code, body, t.message) else "语音合成未连通，请检查网络"
                    done.complete(TtsResult.Failed(notice))
                }
            },
        )

        override suspend fun pushText(delta: String) {
            val cleaned = SpeechSanitizer.cleanDelta(delta)
            if (cleaned.isEmpty() || cancelled.get() || done.isCompleted) return
            synchronized(lock) {
                if (closed || finishQueued) return
                if (!ready) {
                    pending += cleaned
                } else {
                    if (!sentAny && cleaned.isBlank()) return
                    sentAny = true
                    ws.send(continueTaskJson(taskId, cleaned))
                }
            }
        }

        override suspend fun finish(): TtsResult {
            if (cancelled.get()) return TtsResult.Done
            val shouldShortCircuit: Boolean
            synchronized(lock) {
                finishQueued = true
                if (!closed && ready) {
                    if (sentAny) {
                        ws.send(finishTaskJson(taskId))
                        shouldShortCircuit = false
                    } else {
                        closed = true
                        shouldShortCircuit = true
                    }
                } else {
                    shouldShortCircuit = false
                }
            }
            if (shouldShortCircuit) {
                ws.close(1000, "empty")
                done.complete(TtsResult.Done)
                return TtsResult.Done
            }
            return try {
                val outcome = withTimeoutOrNull(FINISH_TIMEOUT_MS) { done.await() }
                if (outcome == null) {
                    synchronized(lock) { closed = true }
                    ws.cancel()
                    TtsResult.Failed("语音合成超时，请稍后重试")
                } else {
                    outcome
                }
            } catch (e: CancellationException) {
                cancel()
                throw e
            }
        }

        override fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            synchronized(lock) {
                closed = true
                pending.clear()
            }
            ws.cancel()
            done.complete(TtsResult.Done)
        }

        private fun handleEvent(webSocket: WebSocket, raw: String) {
            if (cancelled.get()) return
            val obj = runCatching { TtsJson.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
            val header = obj["header"]?.jsonObject ?: return
            when (header["event"]?.jsonPrimitive?.contentOrNull) {
                "task-started" -> {
                    var closeEmpty = false
                    synchronized(lock) {
                        if (closed) return
                        ready = true
                        if (pending.isNotEmpty()) {
                            val combined = pending.joinToString("")
                            pending.clear()
                            if (combined.isNotBlank()) {
                                sentAny = true
                                webSocket.send(continueTaskJson(taskId, combined))
                            }
                        }
                        if (finishQueued) {
                            if (sentAny) {
                                webSocket.send(finishTaskJson(taskId))
                            } else {
                                closed = true
                                closeEmpty = true
                            }
                        }
                    }
                    if (closeEmpty) {
                        webSocket.close(1000, "empty")
                        done.complete(TtsResult.Done)
                    }
                }

                "task-finished" -> {
                    synchronized(lock) { closed = true }
                    webSocket.close(1000, "done")
                    done.complete(TtsResult.Done)
                }

                "task-failed" -> {
                    val code = header["error_code"]?.jsonPrimitive?.contentOrNull
                    val msg = header["error_message"]?.jsonPrimitive?.contentOrNull
                    Log.w(TAG, "qwen tts task-failed $code: $msg")
                    DiagLog.log("TTS", "qwen code=$code msg=${msg.orEmpty().take(160)}")
                    synchronized(lock) { closed = true }
                    webSocket.close(1000, "error")
                    done.complete(TtsResult.Failed(ttsFaultNotice(0, code, msg)))
                }
            }
        }

        private fun finishOnClose(code: Int, reason: String) {
            if (done.isCompleted) return
            val wasReady = synchronized(lock) {
                closed = true
                ready
            }
            when {
                cancelled.get() -> done.complete(TtsResult.Done)
                !wasReady -> {
                    Log.w(TAG, "qwen tts closed before started $code: $reason")
                    DiagLog.log("TTS", "qwen closed-early code=$code reason=$reason")
                    val notice = if (code != 1000) ttsFaultNotice(code, reason) else "语音合成连接中断，请重试"
                    done.complete(TtsResult.Failed(notice))
                }
                code == 1000 -> done.complete(TtsResult.Done)
                else -> {
                    Log.w(TAG, "qwen tts closed $code: $reason")
                    DiagLog.log("TTS", "qwen closed code=$code reason=$reason")
                    done.complete(TtsResult.Failed(ttsFaultNotice(code, reason)))
                }
            }
        }
    }

    internal companion object {
        private const val TAG = "QwenTts"
        const val WS_ENDPOINT = "wss://dashscope.aliyuncs.com/api-ws/v1/inference"
        val MODEL: String = TtsVendor.Qwen.defaultModel
        private const val FINISH_TIMEOUT_MS = 20_000L

        fun runTaskJson(taskId: String, voice: String, model: String = MODEL): String = buildJsonObject {
            putJsonObject("header") {
                put("action", "run-task")
                put("task_id", taskId)
                put("streaming", "duplex")
            }
            putJsonObject("payload") {
                put("task_group", "audio")
                put("task", "tts")
                put("function", "SpeechSynthesizer")
                put("model", model)
                putJsonObject("parameters") {
                    put("text_type", "PlainText")
                    put("voice", voice)
                    put("format", "pcm")
                    put("sample_rate", Pcm.DOWNLINK_RATE)
                }
                putJsonObject("input") {}
            }
        }.toString()

        fun continueTaskJson(taskId: String, text: String): String = buildJsonObject {
            putJsonObject("header") {
                put("action", "continue-task")
                put("task_id", taskId)
                put("streaming", "duplex")
            }
            putJsonObject("payload") {
                putJsonObject("input") { put("text", text) }
            }
        }.toString()

        fun finishTaskJson(taskId: String): String = buildJsonObject {
            putJsonObject("header") {
                put("action", "finish-task")
                put("task_id", taskId)
                put("streaming", "duplex")
            }
            putJsonObject("payload") {
                putJsonObject("input") {}
            }
        }.toString()
    }
}

/**
 * 按句流水线基类：把流式 LLM 文本增量用 [SentenceSplitter] 切成自然句，
 * 在后台协程按到达顺序逐句请求 HTTP 合成并边收边播，支持随时 cancel 断流。
 */
internal abstract class SentencePipelinedTts : SpeechSynthesizer {

    protected abstract suspend fun synthesizeSentence(
        sentence: String,
        onAudio: (ByteArray) -> Unit,
        registerCall: (Call?) -> Unit,
    ): TtsResult

    override suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult {
        val cleaned = SpeechSanitizer.cleanSentence(text)
        if (cleaned.isEmpty()) return TtsResult.Done
        val aligner = PcmByteAligner(onAudio)
        return synthesizeSentence(cleaned, aligner::offer) {}
    }

    override fun openStream(onAudio: (ByteArray) -> Unit): StreamingTtsSession {
        val splitter = SentenceSplitter()
        val aligner = PcmByteAligner(onAudio)
        val queue = Channel<String>(Channel.UNLIMITED)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val cancelled = AtomicBoolean(false)
        val callLock = Any()
        var activeCall: Call? = null
        var firstError: TtsResult.Failed? = null

        val worker: Job = scope.launch {
            for (sentence in queue) {
                if (cancelled.get() || firstError != null) break
                val outcome = try {
                    synthesizeSentence(sentence, aligner::offer) { call ->
                        synchronized(callLock) {
                            activeCall = call
                            if (cancelled.get()) call?.cancel()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    TtsResult.Failed("语音合成失败，请稍后重试")
                } finally {
                    synchronized(callLock) { activeCall = null }
                }
                if (outcome is TtsResult.Failed) {
                    firstError = outcome
                    break
                }
            }
        }

        return object : StreamingTtsSession {
            override suspend fun pushText(delta: String) {
                if (cancelled.get()) return
                for (sentence in splitter.push(delta)) {
                    queue.trySend(sentence)
                }
            }

            override suspend fun finish(): TtsResult {
                if (cancelled.get()) {
                    queue.close()
                    worker.cancel()
                    return TtsResult.Done
                }
                splitter.flush()?.let { queue.trySend(it) }
                queue.close()
                try {
                    worker.join()
                } finally {
                    worker.cancel()
                }
                return if (cancelled.get()) TtsResult.Done else (firstError ?: TtsResult.Done)
            }

            override fun cancel() {
                if (!cancelled.compareAndSet(false, true)) return
                queue.close()
                synchronized(callLock) { activeCall?.cancel() }
                worker.cancel()
            }
        }
    }
}

/**
 * 豆包 Seed-TTS 3.0（doubao-seed-tts-3.0）：全双工 WebSocket 边送文本增量边收 Base64 24kHz PCM。
 */
internal class DoubaoRealtimeTts(
    private val apiKey: String,
    private val voice: String,
    private val client: OkHttpClient,
    private val openSocket: (Request, WebSocketListener) -> WebSocket = { request, listener ->
        client.newWebSocket(request, listener)
    },
) : SpeechSynthesizer {

    override fun openStream(onAudio: (ByteArray) -> Unit): StreamingTtsSession =
        Session(apiKey, voice, openSocket, onAudio)

    override suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult {
        val cleaned = SpeechSanitizer.cleanSentence(text)
        if (cleaned.isEmpty()) return TtsResult.Done
        val session = openStream(onAudio)
        return try {
            session.pushText(cleaned)
            session.finish()
        } catch (e: CancellationException) {
            session.cancel()
            throw e
        }
    }

    private class Session(
        apiKey: String,
        voice: String,
        openSocket: (Request, WebSocketListener) -> WebSocket,
        onAudio: (ByteArray) -> Unit,
    ) : StreamingTtsSession {

        private val lock = Any()
        private val pending = mutableListOf<String>()
        private val done = CompletableDeferred<TtsResult>()
        private val aligner = PcmByteAligner(onAudio)
        private var ready = false
        private var finishQueued = false
        private var sentAny = false
        private var closed = false
        private val cancelled = AtomicBoolean(false)

        private val ws: WebSocket = openSocket(
            buildRequest(apiKey, voice),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(initJson())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleEvent(webSocket, text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    finishOnClose(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    finishOnClose(code, reason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (cancelled.get()) {
                        done.complete(TtsResult.Done)
                        return
                    }
                    synchronized(lock) { closed = true }
                    val code = response?.code ?: 0
                    val body = runCatching { response?.body?.string() }.getOrNull()
                    Log.w(TAG, "doubao tts fail code=$code err=${t.message}")
                    DiagLog.log("TTS", "doubao fail code=$code err=${t.message.orEmpty().take(160)}")
                    val notice = if (code > 0) ttsFaultNotice(code, body, t.message) else "语音合成未连通，请检查网络"
                    done.complete(TtsResult.Failed(notice))
                }
            },
        )

        override suspend fun pushText(delta: String) {
            val cleaned = SpeechSanitizer.cleanDelta(delta)
            if (cleaned.isEmpty() || cancelled.get() || done.isCompleted) return
            synchronized(lock) {
                if (closed || finishQueued) return
                if (!ready) {
                    pending += cleaned
                } else {
                    if (!sentAny && cleaned.isBlank()) return
                    sentAny = true
                    ws.send(textJson(cleaned))
                }
            }
        }

        override suspend fun finish(): TtsResult {
            if (cancelled.get()) return TtsResult.Done
            val shouldShortCircuit: Boolean
            synchronized(lock) {
                finishQueued = true
                if (!closed && ready) {
                    if (sentAny) {
                        ws.send(CLOSE_JSON)
                        shouldShortCircuit = false
                    } else {
                        closed = true
                        shouldShortCircuit = true
                    }
                } else {
                    shouldShortCircuit = false
                }
            }
            if (shouldShortCircuit) {
                ws.close(1000, "empty")
                done.complete(TtsResult.Done)
                return TtsResult.Done
            }
            return try {
                val outcome = withTimeoutOrNull(FINISH_TIMEOUT_MS) { done.await() }
                if (outcome == null) {
                    synchronized(lock) { closed = true }
                    ws.cancel()
                    TtsResult.Failed("语音合成超时，请稍后重试")
                } else {
                    outcome
                }
            } catch (e: CancellationException) {
                cancel()
                throw e
            }
        }

        override fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            synchronized(lock) {
                closed = true
                pending.clear()
            }
            ws.cancel()
            done.complete(TtsResult.Done)
        }

        private fun handleEvent(webSocket: WebSocket, raw: String) {
            if (cancelled.get()) return
            when (val ev = parseEvent(raw)) {
                is Event.Ready -> {
                    var closeEmpty = false
                    synchronized(lock) {
                        if (closed) return
                        ready = true
                        if (pending.isNotEmpty()) {
                            val combined = pending.joinToString("")
                            pending.clear()
                            if (combined.isNotBlank()) {
                                sentAny = true
                                webSocket.send(textJson(combined))
                            }
                        }
                        if (finishQueued) {
                            if (sentAny) {
                                webSocket.send(CLOSE_JSON)
                            } else {
                                closed = true
                                closeEmpty = true
                            }
                        }
                    }
                    if (closeEmpty) {
                        webSocket.close(1000, "empty")
                        done.complete(TtsResult.Done)
                    }
                }

                is Event.Audio -> {
                    if (!cancelled.get()) aligner.offer(ev.pcm)
                }

                is Event.Final -> {
                    if (ev.reason == REASON_CLOSED) {
                        synchronized(lock) { closed = true }
                        webSocket.close(1000, "done")
                        done.complete(TtsResult.Done)
                    }
                }

                is Event.Error -> {
                    Log.w(TAG, "doubao tts err ${ev.code}: ${ev.message}")
                    DiagLog.log("TTS", "doubao code=${ev.code} msg=${ev.message.take(160)}")
                    synchronized(lock) { closed = true }
                    webSocket.close(1000, "error")
                    done.complete(TtsResult.Failed(ttsFaultNotice(0, ev.code, ev.message)))
                }

                Event.Skip -> Unit
            }
        }

        private fun finishOnClose(code: Int, reason: String) {
            synchronized(lock) { closed = true }
            if (cancelled.get() || done.isCompleted) return
            if (code == 1000) {
                done.complete(TtsResult.Done)
            } else {
                Log.w(TAG, "doubao tts closed $code: $reason")
                DiagLog.log("TTS", "doubao closed=$code reason=${reason.take(160)}")
                done.complete(TtsResult.Failed(ttsFaultNotice(code, reason)))
            }
        }
    }

    internal sealed interface Event {
        data object Ready : Event
        data class Audio(val pcm: ByteArray) : Event
        data class Final(val reason: String) : Event
        data class Error(val code: String, val message: String) : Event
        data object Skip : Event
    }

    internal companion object {
        private const val TAG = "DoubaoTts"
        private const val FINISH_TIMEOUT_MS = 45_000L
        const val WS_BASE = "wss://voice.cn-beijing.volces.com/api/v3/text-to-speech"
        const val MODEL = "doubao-seed-tts-3.0"
        const val REASON_CLOSED = "TTS_STREAM_FINAL_REASON_CLOSED"
        const val CLOSE_JSON = """{"event":"close"}"""

        fun buildRequest(
            apiKey: String,
            voice: String,
            requestId: String = UUID.randomUUID().toString(),
        ): Request {
            val encodedVoice = URLEncoder.encode(voice.trim(), "UTF-8").replace("+", "%20")
            return Request.Builder()
                .url("$WS_BASE/$encodedVoice/streaming-input")
                .header("X-Api-Key", apiKey.trim())
                .header("X-Request-Id", requestId)
                .build()
        }

        fun initJson(): String = buildJsonObject {
            put("event", "init")
            put("model_id", MODEL)
            putJsonObject("output_format") {
                put("format", "pcm")
                put("sample_rate", Pcm.DOWNLINK_RATE)
            }
        }.toString()

        fun textJson(content: String): String = buildJsonObject {
            put("event", "text")
            put("content", content)
        }.toString()

        fun parseEvent(raw: String): Event {
            val obj = runCatching { TtsJson.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return Event.Skip
            return when (obj["event"]?.jsonPrimitive?.contentOrNull) {
                "ready" -> Event.Ready
                "audio" -> {
                    val b64 = obj["audio"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (b64.isBlank()) return Event.Skip
                    val pcm = runCatching { Pcm.decodeBase64(b64) }.getOrNull() ?: return Event.Skip
                    if (pcm.isEmpty()) Event.Skip else Event.Audio(pcm)
                }
                "final" -> Event.Final(obj["reason"]?.jsonPrimitive?.contentOrNull.orEmpty())
                "error" -> {
                    val err = obj["error"]?.jsonObject
                    val code = err?.get("code")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val msg = err?.get("message")?.jsonPrimitive?.contentOrNull.orEmpty()
                    Event.Error(code, msg)
                }
                else -> Event.Skip
            }
        }
    }
}

/**
 * 腾讯云双向流式语音合成（stream_wsv2）：全双工 WebSocket 边收文本增量边吐 24kHz PCM 二进制帧。
 */
internal class TencentRealtimeTts(
    private val appId: String,
    private val secretId: String,
    private val secretKey: String,
    private val voiceType: String,
    private val client: OkHttpClient,
    private val openSocket: (String, WebSocketListener) -> WebSocket = { url, listener ->
        client.newWebSocket(Request.Builder().url(url).build(), listener)
    },
) : SpeechSynthesizer {

    override fun openStream(onAudio: (ByteArray) -> Unit): StreamingTtsSession =
        Session(appId, secretId, secretKey, voiceType, openSocket, onAudio)

    override suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult {
        val cleaned = SpeechSanitizer.cleanSentence(text)
        if (cleaned.isEmpty()) return TtsResult.Done
        val session = openStream(onAudio)
        return try {
            session.pushText(cleaned)
            session.finish()
        } catch (e: CancellationException) {
            session.cancel()
            throw e
        }
    }

    private class Session(
        appId: String,
        secretId: String,
        secretKey: String,
        voiceType: String,
        openSocket: (String, WebSocketListener) -> WebSocket,
        onAudio: (ByteArray) -> Unit,
    ) : StreamingTtsSession {

        private val sessionId = UUID.randomUUID().toString()
        private val lock = Any()
        private val pending = mutableListOf<String>()
        private val done = CompletableDeferred<TtsResult>()
        private val aligner = PcmByteAligner(onAudio)
        private var ready = false
        private var finishQueued = false
        private var sentAny = false
        private var closed = false
        private val cancelled = AtomicBoolean(false)

        private val ws: WebSocket = openSocket(
            tencentTtsUrl(appId, secretId, secretKey, voiceType, sessionId),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleText(webSocket, text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (cancelled.get()) return
                    val pcm = bytes.toByteArray()
                    if (pcm.isNotEmpty() && !cancelled.get()) aligner.offer(pcm)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    finishOnClose(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    finishOnClose(code, reason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (cancelled.get()) {
                        done.complete(TtsResult.Done)
                        return
                    }
                    synchronized(lock) { closed = true }
                    val code = response?.code ?: 0
                    val body = runCatching { response?.body?.string() }.getOrNull()
                    Log.w(TAG, "tencent tts fail code=$code err=${t.message}")
                    DiagLog.log("TTS", "tencent fail code=$code err=${t.message.orEmpty().take(160)}")
                    val notice = if (code > 0) ttsFaultNotice(code, body, t.message) else "语音合成未连通，请检查网络"
                    done.complete(TtsResult.Failed(notice))
                }
            },
        )

        override suspend fun pushText(delta: String) {
            val cleaned = SpeechSanitizer.cleanDelta(delta)
            if (cleaned.isEmpty() || cancelled.get() || done.isCompleted) return
            synchronized(lock) {
                if (closed || finishQueued) return
                if (!ready) {
                    pending += cleaned
                } else {
                    // 首段尚无实词时跳过纯空白增量，避免空文本触发服务端参数错误。
                    if (!sentAny && cleaned.isBlank()) return
                    sentAny = true
                    ws.send(tencentSynthesisFrame(sessionId, cleaned))
                }
            }
        }

        override suspend fun finish(): TtsResult {
            if (cancelled.get()) return TtsResult.Done
            val shouldShortCircuit: Boolean
            synchronized(lock) {
                finishQueued = true
                if (!closed && ready) {
                    if (sentAny) {
                        ws.send(tencentCompleteFrame(sessionId))
                        shouldShortCircuit = false
                    } else {
                        closed = true
                        shouldShortCircuit = true
                    }
                } else {
                    shouldShortCircuit = false
                }
            }
            if (shouldShortCircuit) {
                ws.close(1000, "empty")
                done.complete(TtsResult.Done)
                return TtsResult.Done
            }
            return try {
                val outcome = withTimeoutOrNull(FINISH_TIMEOUT_MS) { done.await() }
                if (outcome == null) {
                    synchronized(lock) { closed = true }
                    ws.cancel()
                    TtsResult.Failed("语音合成超时，请稍后重试")
                } else {
                    outcome
                }
            } catch (e: CancellationException) {
                cancel()
                throw e
            }
        }

        override fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            synchronized(lock) {
                closed = true
                pending.clear()
            }
            ws.cancel()
            done.complete(TtsResult.Done)
        }

        private fun handleText(webSocket: WebSocket, raw: String) {
            if (cancelled.get()) return
            val obj = runCatching { TtsJson.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
            val code = obj["code"]?.jsonPrimitive?.intOrNull
            if (code != null && code != 0) {
                val msg = obj["message"]?.jsonPrimitive?.contentOrNull
                Log.w(TAG, "tencent tts code=$code msg=$msg")
                DiagLog.log("TTS", "tencent code=$code msg=${msg.orEmpty().take(160)}")
                synchronized(lock) { closed = true }
                webSocket.close(1000, "error")
                done.complete(TtsResult.Failed(faultNotice(code, msg)))
                return
            }
            if (obj["ready"]?.jsonPrimitive?.intOrNull == 1) {
                var closeEmpty = false
                synchronized(lock) {
                    if (closed) return
                    ready = true
                    if (pending.isNotEmpty()) {
                        val combined = pending.joinToString("")
                        pending.clear()
                        if (combined.isNotBlank()) {
                            sentAny = true
                            webSocket.send(tencentSynthesisFrame(sessionId, combined))
                        }
                    }
                    if (finishQueued) {
                        if (sentAny) {
                            webSocket.send(tencentCompleteFrame(sessionId))
                        } else {
                            closed = true
                            closeEmpty = true
                        }
                    }
                }
                if (closeEmpty) {
                    webSocket.close(1000, "empty")
                    done.complete(TtsResult.Done)
                    return
                }
            }
            if (obj["final"]?.jsonPrimitive?.intOrNull == 1) {
                synchronized(lock) { closed = true }
                webSocket.close(1000, "done")
                done.complete(TtsResult.Done)
            }
        }

        private fun finishOnClose(code: Int, reason: String) {
            if (done.isCompleted) return
            val wasReady = synchronized(lock) {
                closed = true
                ready
            }
            when {
                cancelled.get() -> done.complete(TtsResult.Done)
                !wasReady -> {
                    Log.w(TAG, "tencent tts closed before ready $code: $reason")
                    val notice = if (code != 1000) ttsFaultNotice(code, reason) else "语音合成连接中断，请重试"
                    done.complete(TtsResult.Failed(notice))
                }
                code == 1000 -> done.complete(TtsResult.Done)
                else -> {
                    Log.w(TAG, "tencent tts closed $code: $reason")
                    done.complete(TtsResult.Failed(ttsFaultNotice(code, reason)))
                }
            }
        }
    }

    internal companion object {
        private const val TAG = "TencentTts"
        const val HOST = "tts.cloud.tencent.com"
        const val PATH = "/stream_wsv2"
        const val ACTION = "TextToStreamAudioWSv2"
        private const val FINISH_TIMEOUT_MS = 20_000L

        fun faultNotice(code: Int, message: String?): String = when (code) {
            4001, 4002, 4003, 10003 -> "语音合成：${ProviderFault.Key}"
            3022, 4004, 4005 -> "语音合成：${ProviderFault.Quota}"
            4006, 10002 -> "语音合成：${ProviderFault.Busy}"
            3009, 10001 -> "语音合成：${ProviderFault.Config}"
            else -> ttsFaultNotice(0, "$code", message)
        }
    }
}

internal fun tencentTtsParams(
    appId: String,
    secretId: String,
    voiceType: String,
    sessionId: String,
    nowSeconds: Long,
): Map<String, String> = mapOf(
    "Action" to TencentRealtimeTts.ACTION,
    "AppId" to appId.trim(),
    "Codec" to "pcm",
    "Expired" to (nowSeconds + 3600L).toString(),
    "SampleRate" to Pcm.DOWNLINK_RATE.toString(),
    "SecretId" to secretId.trim(),
    "SessionId" to sessionId,
    "Timestamp" to nowSeconds.toString(),
    "VoiceType" to voiceType.trim(),
)

internal fun tencentTtsSignOrigin(params: Map<String, String>): String {
    val sortedQuery = params.entries
        .sortedBy { it.key }
        .filter { it.key != "Signature" }
        .joinToString("&") { "${it.key}=${it.value}" }
    return "GET${TencentRealtimeTts.HOST}${TencentRealtimeTts.PATH}?$sortedQuery"
}

internal fun tencentTtsSignOrigin(
    appId: String,
    secretId: String,
    voiceType: String,
    sessionId: String,
    nowSeconds: Long,
): String = tencentTtsSignOrigin(tencentTtsParams(appId, secretId, voiceType, sessionId, nowSeconds))

internal fun tencentTtsUrl(
    appId: String,
    secretId: String,
    secretKey: String,
    voiceType: String,
    sessionId: String = UUID.randomUUID().toString(),
    nowSeconds: Long = System.currentTimeMillis() / 1000L,
): String {
    val params = tencentTtsParams(appId, secretId, voiceType, sessionId, nowSeconds)
    val signature = tencentHmacSha1(secretKey.trim(), tencentTtsSignOrigin(params))
    val encodedQuery = params.entries
        .sortedBy { it.key }
        .joinToString("&") { "${it.key}=${encodeTencentQueryValue(it.value)}" }
    return "wss://${TencentRealtimeTts.HOST}${TencentRealtimeTts.PATH}?$encodedQuery&Signature=${encodeTencentQueryValue(signature)}"
}

internal fun tencentSynthesisFrame(
    sessionId: String,
    data: String,
    messageId: String = UUID.randomUUID().toString(),
): String = buildJsonObject {
    put("session_id", sessionId)
    put("message_id", messageId)
    put("action", "ACTION_SYNTHESIS")
    put("data", data)
}.toString()

internal fun tencentCompleteFrame(
    sessionId: String,
    messageId: String = UUID.randomUUID().toString(),
): String = buildJsonObject {
    put("session_id", sessionId)
    put("message_id", messageId)
    put("action", "ACTION_COMPLETE")
    put("data", "")
}.toString()

/**
 * Gemini TTS（gemini-3.8-flash-tts）：按句返回 WAV 或裸 24kHz PCM16，统一剥离容器头后送播。
 */
internal class GeminiRestTts(
    private val apiKey: String,
    private val voice: String,
    private val client: OkHttpClient,
    private val model: String = TtsVendor.Gemini.defaultModel,
) : SentencePipelinedTts() {

    override suspend fun synthesizeSentence(
        sentence: String,
        onAudio: (ByteArray) -> Unit,
        registerCall: (Call?) -> Unit,
    ): TtsResult = withContext(Dispatchers.IO) {
        val request = buildRequest(apiKey, voice, sentence, model)
        val call = client.newCall(request)
        registerCall(call)
        try {
            call.useCancellable { response ->
                val raw = response.body.string()
                if (!response.isSuccessful) {
                    Log.w(TAG, "gemini tts ${response.code}: ${raw.take(240)}")
                    return@useCancellable TtsResult.Failed(ttsFaultNotice(response.code, raw))
                }
                val pcm = extractPcm(raw)
                if (pcm == null || pcm.isEmpty()) {
                    return@useCancellable TtsResult.Failed("语音合成返回异常，请重试")
                }
                onAudio(pcm)
                TtsResult.Done
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "gemini tts io: ${e.message}")
            TtsResult.Failed("语音合成未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "gemini tts err: ${e.message}")
            TtsResult.Failed("语音合成失败，请稍后重试")
        } finally {
            registerCall(null)
        }
    }

    internal companion object {
        private const val TAG = "GeminiTts"
        const val ENDPOINT_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
        val MODEL: String = TtsVendor.Gemini.defaultModel
        val ENDPOINT: String = "$ENDPOINT_BASE/$MODEL:generateContent"

        fun buildRequest(apiKey: String, voice: String, text: String, model: String = MODEL): Request {
            val body = buildJsonObject {
                putJsonArray("contents") {
                    add(buildJsonObject {
                        putJsonArray("parts") {
                            add(buildJsonObject { put("text", text) })
                        }
                    })
                }
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") { add(JsonPrimitive("AUDIO")) }
                    putJsonObject("speechConfig") {
                        putJsonObject("voiceConfig") {
                            putJsonObject("prebuiltVoiceConfig") { put("voiceName", voice) }
                        }
                    }
                }
            }.toString()
            return Request.Builder()
                .url("$ENDPOINT_BASE/$model:generateContent?key=${apiKey.trim()}")
                .header("Content-Type", "application/json")
                .post(body.toRequestBody(TtsJsonMedia))
                .build()
        }

        fun extractPcm(raw: String): ByteArray? {
            val root = runCatching { TtsJson.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
            val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("parts")?.jsonArray ?: return null
            for (part in parts) {
                val data = runCatching {
                    part.jsonObject["inlineData"]?.jsonObject?.get("data")?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                if (!data.isNullOrBlank()) {
                    val decoded = runCatching { Pcm.decodeBase64(data) }.getOrNull() ?: return null
                    return unwrapPcm(decoded)
                }
            }
            return null
        }

        // gemini-3.8-flash-tts 返回标准 audio/wav，剥离 RIFF 头后按 16 位采样对齐，防止爆音与错位。
        internal fun unwrapPcm(decoded: ByteArray): ByteArray {
            val pcm = Pcm.extractWavPcm(decoded) ?: decoded
            val even = pcm.size and 1.inv()
            return if (even == pcm.size) pcm else pcm.copyOf(even)
        }
    }
}

/**
 * OpenAI Realtime TTS（gpt-realtime-2.1-mini）：按句建立 Realtime WebSocket，
 * 要求逐字朗读并边收 response.output_audio.delta 24kHz PCM 边送播（替代即将停服的 gpt-4o-mini-tts）。
 */
internal class OpenAiRealtimeTts(
    private val apiKey: String,
    private val voice: String,
    private val client: OkHttpClient,
    private val model: String = TtsVendor.OpenAi.defaultModel,
    private val openSocket: (Request, WebSocketListener) -> WebSocket = { request, listener ->
        client.newWebSocket(request, listener)
    },
) : SentencePipelinedTts() {

    override suspend fun synthesizeSentence(
        sentence: String,
        onAudio: (ByteArray) -> Unit,
        registerCall: (Call?) -> Unit,
    ): TtsResult = withContext(Dispatchers.IO) {
        val done = CompletableDeferred<TtsResult>()
        val cancelled = AtomicBoolean(false)
        val request = buildHandshakeRequest(apiKey, model)
        val socket = openSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(sessionUpdateJson(voice, model))
                    webSocket.send(userItemJson(sentence))
                    webSocket.send(responseCreateJson())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (cancelled.get()) return
                    val obj = runCatching { TtsJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                    when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                        "response.output_audio.delta", "response.audio.delta" -> {
                            val b64 = obj["delta"]?.jsonPrimitive?.contentOrNull ?: return
                            if (b64.isEmpty() || cancelled.get()) return
                            val pcm = runCatching { Pcm.decodeBase64(b64) }.getOrNull() ?: return
                            if (pcm.isNotEmpty() && !cancelled.get()) onAudio(pcm)
                        }

                        "response.done" -> {
                            val resp = obj["response"]?.jsonObject
                            val status = resp?.get("status")?.jsonPrimitive?.contentOrNull
                            if (status == "failed") {
                                val err = resp["status_details"]?.jsonObject?.get("error")?.jsonObject
                                val code = err?.get("code")?.jsonPrimitive?.contentOrNull
                                val msg = err?.get("message")?.jsonPrimitive?.contentOrNull
                                Log.w(TAG, "openai tts failed $code: $msg")
                                DiagLog.log("TTS", "openai code=$code msg=${msg.orEmpty().take(160)}")
                                webSocket.close(1000, "error")
                                done.complete(TtsResult.Failed(ttsFaultNotice(0, code, msg)))
                            } else {
                                webSocket.close(1000, "done")
                                done.complete(TtsResult.Done)
                            }
                        }

                        "error" -> {
                            val err = obj["error"]?.jsonObject
                            val code = err?.get("code")?.jsonPrimitive?.contentOrNull
                            val msg = err?.get("message")?.jsonPrimitive?.contentOrNull
                            Log.w(TAG, "openai tts error $code: $msg")
                            DiagLog.log("TTS", "openai code=$code msg=${msg.orEmpty().take(160)}")
                            webSocket.close(1000, "error")
                            done.complete(TtsResult.Failed(ttsFaultNotice(0, code, msg)))
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (cancelled.get()) {
                        done.complete(TtsResult.Done)
                        return
                    }
                    val code = response?.code ?: 0
                    val body = runCatching { response?.body?.string() }.getOrNull()
                    Log.w(TAG, "openai tts fail code=$code err=${t.message}")
                    DiagLog.log("TTS", "openai fail code=$code err=${t.message.orEmpty().take(160)}")
                    val notice = if (code > 0) ttsFaultNotice(code, body, t.message) else "语音合成未连通，请检查网络"
                    done.complete(TtsResult.Failed(notice))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!done.isCompleted) {
                        if (cancelled.get() || code == 1000) {
                            done.complete(TtsResult.Done)
                        } else {
                            done.complete(TtsResult.Failed(ttsFaultNotice(code, reason)))
                        }
                    }
                }
            },
        )
        try {
            val outcome = withTimeoutOrNull(SENTENCE_TIMEOUT_MS) { done.await() }
            if (outcome == null) {
                cancelled.set(true)
                socket.cancel()
                TtsResult.Failed("语音合成超时，请稍后重试")
            } else {
                outcome
            }
        } catch (e: CancellationException) {
            cancelled.set(true)
            socket.cancel()
            throw e
        } finally {
            registerCall(null)
        }
    }

    internal companion object {
        private const val TAG = "OpenAiTts"
        const val WS_ENDPOINT_BASE = "wss://api.openai.com/v1/realtime"
        val MODEL: String = TtsVendor.OpenAi.defaultModel
        private const val SENTENCE_TIMEOUT_MS = 20_000L
        private const val VERBATIM_INSTRUCTIONS =
            "You are a text-to-speech narrator. Read the exact user text verbatim in a natural spoken voice. Do not add, omit, or reply."

        fun buildHandshakeRequest(apiKey: String, model: String = MODEL): Request =
            Request.Builder()
                .url("$WS_ENDPOINT_BASE?model=$model")
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .build()

        fun sessionUpdateJson(voice: String, model: String = MODEL): String = buildJsonObject {
            put("type", "session.update")
            putJsonObject("session") {
                put("type", "realtime")
                put("model", model)
                putJsonArray("output_modalities") { add(JsonPrimitive("audio")) }
                put("instructions", VERBATIM_INSTRUCTIONS)
                putJsonObject("audio") {
                    putJsonObject("output") {
                        putJsonObject("format") {
                            put("type", "audio/pcm")
                            put("rate", Pcm.DOWNLINK_RATE)
                        }
                        put("voice", voice)
                    }
                }
            }
        }.toString()

        fun userItemJson(text: String): String = buildJsonObject {
            put("type", "conversation.item.create")
            putJsonObject("item") {
                put("type", "message")
                put("role", "user")
                putJsonArray("content") {
                    add(buildJsonObject {
                        put("type", "input_text")
                        put("text", text)
                    })
                }
            }
        }.toString()

        fun responseCreateJson(): String = buildJsonObject {
            put("type", "response.create")
            putJsonObject("response") {
                putJsonArray("output_modalities") { add(JsonPrimitive("audio")) }
            }
        }.toString()
    }
}

/**
 * Azure 神经语音合成：返回 riff-24khz-16bit-mono-pcm，剥离 44 字节 WAV 头直推播放器。
 */
internal class AzureRestTts(
    private val key: String,
    private val region: String,
    private val voice: String,
    private val client: OkHttpClient,
) : SentencePipelinedTts() {

    override suspend fun synthesizeSentence(
        sentence: String,
        onAudio: (ByteArray) -> Unit,
        registerCall: (Call?) -> Unit,
    ): TtsResult = withContext(Dispatchers.IO) {
        val request = buildRequest(key, region, voice, sentence)
        val call = client.newCall(request)
        registerCall(call)
        try {
            call.useCancellable { response ->
                if (!response.isSuccessful) {
                    val raw = response.body.string()
                    Log.w(TAG, "azure tts ${response.code}: ${raw.take(240)}")
                    return@useCancellable TtsResult.Failed(ttsFaultNotice(response.code, raw))
                }
                val riff = response.body.bytes()
                if (riff.size <= Pcm.WAV_HEADER_BYTES) {
                    return@useCancellable TtsResult.Failed("语音合成返回异常，请重试")
                }
                onAudio(riff.copyOfRange(Pcm.WAV_HEADER_BYTES, riff.size))
                TtsResult.Done
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "azure tts io: ${e.message}")
            TtsResult.Failed("语音合成未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "azure tts err: ${e.message}")
            TtsResult.Failed("语音合成失败，请稍后重试")
        } finally {
            registerCall(null)
        }
    }

    internal companion object {
        private const val TAG = "AzureTts"
        const val OUTPUT_FORMAT = "riff-24khz-16bit-mono-pcm"

        fun buildRequest(key: String, region: String, voice: String, text: String): Request =
            Request.Builder()
                .url("https://${region.trim().lowercase()}.tts.speech.microsoft.com/cognitiveservices/v1")
                .header("Ocp-Apim-Subscription-Key", key.trim())
                .header("Content-Type", "application/ssml+xml")
                .header("X-Microsoft-OutputFormat", OUTPUT_FORMAT)
                .header("User-Agent", "voca")
                .post(ssml(voice, text).toRequestBody(SsmlMedia))
                .build()

        fun ssml(voice: String, text: String): String {
            val escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            return "<speak version=\"1.0\" xmlns=\"http://www.w3.org/2001/10/synthesis\" xml:lang=\"en-US\">" +
                "<voice name=\"$voice\">$escaped</voice></speak>"
        }
    }
}
