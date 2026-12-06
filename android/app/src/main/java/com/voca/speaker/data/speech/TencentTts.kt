package com.voca.speaker.data.speech

import com.voca.speaker.audio.Pcm
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.net.ManagedWebSocket
import com.voca.speaker.data.net.VocaWebSocket
import com.voca.speaker.data.net.intField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.stringField
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener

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

    override suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult =
        synthesizeViaStream(text, onAudio)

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

        private val ws: ManagedWebSocket = VocaWebSocket.connect(
            openSocket = { listener ->
                openSocket(tencentTtsUrl(appId, secretId, secretKey, voiceType, sessionId), listener)
            },
            onText = { socket, text ->
                handleText(socket, text)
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
                done.complete(TtsResult.Failed(ttsWebSocketFailureNotice("tencent", error, response)))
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

        private fun handleText(socket: ManagedWebSocket, raw: String) {
            if (cancelled.get()) return
            val obj = parseJsonObject(raw) ?: return
            val code = obj.intField("code")
            if (code != null && code != 0) {
                val msg = obj.stringField("message")
                DiagLog.log("TTS", "tencent code=$code msg=${msg.orEmpty().take(160)}")
                synchronized(lock) { closed = true }
                socket.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "error")
                done.complete(TtsResult.Failed(faultNotice(code, msg)))
                return
            }
            if (obj.intField("ready") == 1) {
                var closeEmpty = false
                synchronized(lock) {
                    if (closed) return
                    ready = true
                    if (pending.isNotEmpty()) {
                        val combined = pending.joinToString("")
                        pending.clear()
                        if (combined.isNotBlank()) {
                            sentAny = true
                            socket.send(tencentSynthesisFrame(sessionId, combined))
                        }
                    }
                    if (finishQueued) {
                        if (sentAny) {
                            socket.send(tencentCompleteFrame(sessionId))
                        } else {
                            closed = true
                            closeEmpty = true
                        }
                    }
                }
                if (closeEmpty) {
                    socket.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "empty")
                    done.complete(TtsResult.Done)
                    return
                }
            }
            if (obj.intField("final") == 1) {
                synchronized(lock) { closed = true }
                socket.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "done")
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
                    DiagLog.log("TTS", "tencent closed-early code=$code reason=$reason")
                    val notice = if (code != ManagedWebSocket.NORMAL_CLOSURE) {
                        ttsFaultNotice(code, reason)
                    } else {
                        ProviderFault.TTS_INTERRUPTED
                    }
                    done.complete(TtsResult.Failed(notice))
                }
                code == ManagedWebSocket.NORMAL_CLOSURE -> done.complete(TtsResult.Done)
                else -> {
                    DiagLog.log("TTS", "tencent closed code=$code reason=$reason")
                    done.complete(TtsResult.Failed(ttsFaultNotice(code, reason)))
                }
            }
        }
    }

    internal companion object {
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
