package com.voca.speaker.data.speech

import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.net.ManagedWebSocket
import com.voca.speaker.data.net.VocaWebSocket
import com.voca.speaker.data.net.objField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.stringField
import java.net.URLEncoder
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

    override suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult =
        synthesizeViaStream(text, onAudio)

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

        private val ws: ManagedWebSocket = VocaWebSocket.connect(
            request = buildRequest(apiKey, voice),
            openSocket = openSocket,
            onOpen = { socket, _ ->
                socket.send(initJson())
            },
            onText = { socket, text ->
                handleEvent(socket, text)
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
                done.complete(TtsResult.Failed(ttsWebSocketFailureNotice("doubao", error, response)))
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
                                socket.send(textJson(combined))
                            }
                        }
                        if (finishQueued) {
                            if (sentAny) {
                                socket.send(CLOSE_JSON)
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

                is Event.Audio -> {
                    if (!cancelled.get()) aligner.offer(ev.pcm)
                }

                is Event.Final -> {
                    if (ev.reason == REASON_CLOSED) {
                        synchronized(lock) { closed = true }
                        socket.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "done")
                        done.complete(TtsResult.Done)
                    }
                }

                is Event.Error -> {
                    DiagLog.log("TTS", "doubao code=${ev.code} msg=${ev.message.take(160)}")
                    synchronized(lock) { closed = true }
                    socket.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "error")
                    done.complete(TtsResult.Failed(ttsFaultNotice(0, ev.code, ev.message)))
                }

                Event.Skip -> Unit
            }
        }

        private fun finishOnClose(code: Int, reason: String) {
            synchronized(lock) { closed = true }
            if (cancelled.get() || done.isCompleted) return
            if (code == ManagedWebSocket.NORMAL_CLOSURE) {
                done.complete(TtsResult.Done)
            } else {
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
            val obj = parseJsonObject(raw) ?: return Event.Skip
            return when (obj.stringField("event")) {
                "ready" -> Event.Ready
                "audio" -> {
                    val b64 = obj.stringField("audio").orEmpty()
                    if (b64.isBlank()) return Event.Skip
                    val pcm = runCatching { Pcm.decodeBase64(b64) }.getOrNull() ?: return Event.Skip
                    if (pcm.isEmpty()) Event.Skip else Event.Audio(pcm)
                }
                "final" -> Event.Final(obj.stringField("reason").orEmpty())
                "error" -> {
                    val err = obj.objField("error")
                    val code = err?.stringField("code").orEmpty()
                    val msg = err?.stringField("message").orEmpty()
                    Event.Error(code, msg)
                }
                else -> Event.Skip
            }
        }
    }
}
