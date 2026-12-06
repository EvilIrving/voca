package com.voca.speaker.data.speech

import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.net.ManagedWebSocket
import com.voca.speaker.data.net.VocaWebSocket
import com.voca.speaker.data.net.bearer
import com.voca.speaker.data.net.objField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.stringField
import com.voca.speaker.domain.TtsVendor
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener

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

    override suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult =
        synthesizeViaStream(text, onAudio)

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

        private val ws: ManagedWebSocket = VocaWebSocket.connect(
            request = Request.Builder()
                .url(WS_ENDPOINT)
                .bearer(apiKey)
                .build(),
            openSocket = openSocket,
            onOpen = { socket, _ ->
                socket.send(runTaskJson(taskId, voice))
            },
            onText = { socket, text ->
                handleEvent(socket, text)
            },
            onBinary = { _, bytes ->
                if (cancelled.get()) return@connect
                val pcm = bytes.toByteArray()
                if (pcm.isNotEmpty() && !cancelled.get()) aligner.offer(pcm)
            },
            onClosed = { code, reason ->
                finishOnClose(code, reason)
            },
            onFailure = { error, response ->
                if (cancelled.get()) {
                    done.complete(TtsResult.Done)
                    return@connect
                }
                synchronized(lock) { closed = true }
                done.complete(TtsResult.Failed(ttsWebSocketFailureNotice("qwen", error, response)))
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
                ws.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "empty")
                done.complete(TtsResult.Done)
                return TtsResult.Done
            }
            val outcome = ws.await(done, timeoutMs = FINISH_TIMEOUT_MS, onCancel = ::cancel)
            if (outcome == null) {
                synchronized(lock) { closed = true }
                return TtsResult.Failed(ProviderFault.TTS_TIMEOUT)
            }
            return outcome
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

        private fun handleEvent(socket: ManagedWebSocket, raw: String) {
            if (cancelled.get()) return
            val obj = parseJsonObject(raw) ?: return
            val header = obj.objField("header") ?: return
            when (header.stringField("event")) {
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
                                socket.send(continueTaskJson(taskId, combined))
                            }
                        }
                        if (finishQueued) {
                            if (sentAny) {
                                socket.send(finishTaskJson(taskId))
                            } else {
                                closed = true
                                closeEmpty = true
                            }
                        }
                    }
                    if (closeEmpty) {
                        socket.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "empty")
                        done.complete(TtsResult.Done)
                    }
                }

                "task-finished" -> {
                    synchronized(lock) { closed = true }
                    socket.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "done")
                    done.complete(TtsResult.Done)
                }

                "task-failed" -> {
                    val code = header.stringField("error_code")
                    val msg = header.stringField("error_message")
                    DiagLog.log("TTS", "qwen code=$code msg=${msg.orEmpty().take(160)}")
                    synchronized(lock) { closed = true }
                    socket.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "error")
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
                    DiagLog.log("TTS", "qwen closed-early code=$code reason=$reason")
                    val notice = if (code != ManagedWebSocket.NORMAL_CLOSURE) {
                        ttsFaultNotice(code, reason)
                    } else {
                        ProviderFault.TTS_INTERRUPTED
                    }
                    done.complete(TtsResult.Failed(notice))
                }
                code == ManagedWebSocket.NORMAL_CLOSURE -> done.complete(TtsResult.Done)
                else -> {
                    DiagLog.log("TTS", "qwen closed code=$code reason=$reason")
                    done.complete(TtsResult.Failed(ttsFaultNotice(code, reason)))
                }
            }
        }
    }

    internal companion object {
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
