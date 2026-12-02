package com.voca.speaker.data.realtime.qwen

import android.util.Log
import com.voca.speaker.data.realtime.Capabilities
import com.voca.speaker.data.realtime.LateTurn
import com.voca.speaker.data.realtime.Pcm
import com.voca.speaker.data.realtime.ProviderFault
import com.voca.speaker.data.realtime.RealtimeEvent
import com.voca.speaker.data.realtime.RealtimeSession
import com.voca.speaker.domain.DialogTurn
import com.voca.speaker.domain.LiveVendor
import com.voca.speaker.domain.VoiceCatalog
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * 千问实时语音（qwen-audio-3.1-realtime-flash）的适配器。
 *
 * 协议把「手动控制」列为一等交互模式：session.update 里 turn_detection 置 null 就关掉服务端自动断句。
 * 必须等 session.updated 回来才算就绪——session.created 到达时服务端仍处在默认 800ms server_vad。
 *
 * 上行采用本地完整录音 + 松手突发上传（burstUplink = true）：收音期间音频只留在本地，
 * 思考停顿、暂停回听与网络闪断都不中断录音；松手后按 100ms 块突发灌入并立刻 commit + create，
 * 实测十二秒整段音频两毫秒发完、不到一秒出首包声音，不再因为边录边传的中途断连丢掉半句话。
 *
 * 打断按响应号隔离：取消旧回复时立即把当前 activeResponseId 记进黑名单，
 * 即使旧回复的 response.done 在新一轮提交之后才迟到，也不会误杀新回合。
 */
class QwenRealtimeSession(
    private val apiKey: String,
    private val model: String,
    private val voice: String = VoiceCatalog.defaultId(LiveVendor.Qwen),
    private val instructions: String = "",
    private val onEvent: (RealtimeEvent) -> Unit,
    /** 接着一条历史会话聊、或重连之后要先交代的成对流水，走 conversation.item.create，不进系统提示。 */
    context: List<DialogTurn> = emptyList(),
) : RealtimeSession {

    private val seed = context.map { it.role to it.text }

    override val capabilities = Capabilities(
        canInterrupt = true,
        acceptsText = true,
        streamsTranscript = true,
        phonemeScores = false,
        maxSessionMinutes = null,
        burstUplink = true,
    )

    private val client = sharedClient
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val lock = Any()

    private val late = LateTurn(LATE_WINDOW_MS) { System.nanoTime() / 1_000_000 }
    private val cancelledIds = LinkedHashSet<String>()

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var ready = false

    @Volatile
    private var turnOpen = false

    @Volatile
    private var closed = false

    /** 服务端已收到 response.create、还没回当前轮次的 response.done。 */
    @Volatile
    private var responding = false

    /** 已发出新的 response.create，正在等待该轮的 response.created 宣告新响应号。 */
    @Volatile
    private var awaitingResponse = false

    /** 当前活跃回复的响应号；取消时立刻拉黑，防迟到的旧收尾误终结下一轮。 */
    @Volatile
    private var activeResponseId: String? = null

    /** 这一轮已经在按下时取消过上一轮，按住期间拦截上一轮残留的音字。 */
    @Volatile
    private var bargeHeld = false

    @Volatile
    private var setupJob: Job? = null

    override fun connect() {
        if (closed || socket != null) return
        Log.i(TAG, "connecting model=$model voice=$voice keyLen=${apiKey.length}")
        open()
    }

    private fun open() {
        if (closed) return
        ready = false
        val request = Request.Builder()
            .url("${QwenWire.ENDPOINT}?model=$model")
            .header("Authorization", "Bearer $apiKey")
            .build()
        socket = client.newWebSocket(request, listener)
    }

    /** socket 建起来后迟迟等不到 session.updated 就当这条连接废掉，交给外层重连。 */
    private fun watchSetup(webSocket: WebSocket) {
        setupJob?.cancel()
        setupJob = scope.launch {
            delay(SetupTimeoutMs)
            if (webSocket !== socket || ready) return@launch
            Log.w(TAG, "setup timeout after ${SetupTimeoutMs}ms")
            reset()
            webSocket.close(1000, "setup timeout")
            if (!closed) onEvent(RealtimeEvent.Failed(""))
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            Log.i(TAG, "open ${response.code}")
            if (socket !== webSocket) return
            watchSetup(webSocket)
            // 音色与判停方式只认第一次 session.update，整场只发这一条。
            send(QwenWire.sessionUpdate(voice, instructions))
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            accept(webSocket, text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
            accept(webSocket, bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            Log.i(TAG, "closing $code $reason")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (socket !== webSocket) return
            reset()
            Log.w(TAG, "socket failed: ${t.message}", t)
            if (closed) return
            onEvent(RealtimeEvent.Failed(classify(t, response)))
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (socket !== webSocket) return
            reset()
            Log.i(TAG, "closed $code $reason")
            if (closed) return
            onEvent(RealtimeEvent.Failed(""))
        }
    }

    private fun reset() {
        ready = false
        responding = false
        awaitingResponse = false
        activeResponseId = null
        socket = null
        setupJob?.cancel()
        setupJob = null
    }

    private fun classify(t: Throwable, response: Response?): String = when {
        response?.code == 401 || response?.code == 403 -> ProviderFault.Key
        response?.code == 429 -> ProviderFault.Busy
        response?.code == 404 -> ProviderFault.Config
        t is java.net.SocketTimeoutException -> ""
        t is java.net.UnknownHostException -> ""
        t is javax.net.ssl.SSLException -> ""
        else -> ""
    }

    override fun startTurn() {
        turnOpen = true
        bargeHeld = false
        late.nextTurn()
        // 上一轮还在说：界面已经停播，服务端也停下，否则这一轮的 create 会被「另一条响应正在生成」顶回来。
        if (responding) {
            bargeHeld = true
            cancelInFlight()
        }
    }

    override fun sendAudio(frame: ShortArray) {
        if (!turnOpen || !ready || frame.isEmpty()) return
        send(QwenWire.appendAudio(Pcm.encodeBase64(Pcm.shortsToBytes(frame))))
    }

    override fun sendAudioTurn(pcm: ByteArray) {
        if (pcm.isEmpty() || !ready) return
        turnOpen = false
        bargeHeld = false
        dispatchAudioTurn(pcm)
    }

    override fun sendText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (!ready) {
            Log.i(TAG, "text turn dropped, session not ready")
            return
        }
        if (responding) cancelInFlight()
        bargeHeld = false
        late.seal()
        send(QwenWire.message("user", trimmed))
        send(QwenWire.createResponse())
        markAwaitingNewResponse()
    }

    override fun endTurn() {
        turnOpen = false
        if (!ready) return
        commitAndCreate()
    }

    override fun cancelTurn(turnId: String) {
        turnOpen = false
        bargeHeld = false
        val oldId = activeResponseId
        late.cancel(turnId)
        oldId?.let {
            blacklistResponse(it)
            late.bind(it)
        }
        if (!ready) return
        // 先清缓冲区：这一轮说过的话不该跟着下一轮一起提交；再掐掉可能正在生成的回复。
        send(QwenWire.clearBuffer())
        if (responding) {
            send(QwenWire.cancelResponse())
            responding = false
            awaitingResponse = false
            activeResponseId = null
        }
    }

    override fun interrupt() {
        turnOpen = false
        late.close()
        if (ready && responding) cancelInFlight()
        onEvent(RealtimeEvent.Interrupted)
    }

    override fun close() {
        closed = true
        ready = false
        turnOpen = false
        responding = false
        awaitingResponse = false
        activeResponseId = null
        setupJob?.cancel()
        setupJob = null
        val current = socket
        socket = null
        current?.close(1000, "bye")
        scope.cancel()
    }

    private fun dispatchAudioTurn(pcm: ByteArray) {
        if (responding) cancelInFlight()
        bargeHeld = false
        late.seal()
        // 先清掉服务端缓冲里可能残留的碎片，再把整段完整录音按 100ms 块突发灌入。
        send(QwenWire.clearBuffer())
        var offset = 0
        while (offset < pcm.size) {
            val end = minOf(offset + BURST_CHUNK_BYTES, pcm.size)
            val chunk = pcm.copyOfRange(offset, end)
            send(QwenWire.appendAudio(Pcm.encodeBase64(chunk)))
            offset = end
        }
        send(QwenWire.commit())
        send(QwenWire.createResponse())
        markAwaitingNewResponse()
    }

    private fun commitAndCreate() {
        bargeHeld = false
        late.seal()
        send(QwenWire.commit())
        send(QwenWire.createResponse())
        markAwaitingNewResponse()
    }

    private fun markAwaitingNewResponse() {
        responding = true
        awaitingResponse = true
        activeResponseId = null
    }

    /** 停下正在生成的那条回复，立即把已知响应号拉黑并开启迟到窗口。 */
    private fun cancelInFlight() {
        val oldId = activeResponseId
        late.cancel(BARGE_TURN)
        oldId?.let {
            blacklistResponse(it)
            late.bind(it)
        }
        send(QwenWire.cancelResponse())
        responding = false
        awaitingResponse = false
        activeResponseId = null
    }

    private fun blacklistResponse(id: String) {
        synchronized(lock) {
            cancelledIds.add(id)
            while (cancelledIds.size > MAX_CANCELLED_IDS) {
                val first = cancelledIds.first()
                cancelledIds.remove(first)
            }
        }
    }

    private fun isBlacklisted(id: String?): Boolean {
        if (id == null) return false
        return synchronized(lock) { id in cancelledIds }
    }

    private fun flushPending() {
        // 接着聊的那段流水先落地：它不触发推理，只补齐对话项。
        seed.forEach { (role, text) -> send(QwenWire.message(role, text)) }
    }

    private fun send(payload: JsonObject) {
        socket?.send(payload.toString())
    }

    private fun accept(webSocket: WebSocket, text: String) {
        if (socket !== webSocket) return
        receive(text)
    }

    internal fun receive(text: String) {
        val parsed = QwenWire.parse(text) ?: return
        val id = parsed.responseId
        val blacklisted = isBlacklisted(id)
        val tag = late.tag(id)
        val event = parsed.event
        if (event == null) {
            if (id != null) {
                if (blacklisted || turnOpen || bargeHeld || tag != null) {
                    blacklistResponse(id)
                    late.bind(id)
                } else {
                    activeResponseId = id
                    awaitingResponse = false
                }
            }
            return
        }
        when (event) {
            RealtimeEvent.Ready -> {
                val first = !ready
                ready = true
                setupJob?.cancel()
                setupJob = null
                if (first) flushPending()
                if (first) onEvent(RealtimeEvent.Ready)
            }

            is RealtimeEvent.Audio -> deliver(event, id, blacklisted, tag)
            is RealtimeEvent.AssistantText -> deliver(event, id, blacklisted, tag)

            is RealtimeEvent.UserText -> {
                if (!blacklisted && tag == null) onEvent(event)
            }

            RealtimeEvent.TurnComplete -> {
                val stale = awaitingResponse || (id != null && activeResponseId != null && id != activeResponseId)
                if (parsed.cancelled || blacklisted || tag != null || stale) {
                    if (!awaitingResponse && (id == null || id == activeResponseId)) {
                        responding = false
                        activeResponseId = null
                    }
                    return
                }
                responding = false
                awaitingResponse = false
                activeResponseId = null
                late.close()
                onEvent(RealtimeEvent.TurnComplete)
            }

            RealtimeEvent.Interrupted -> onEvent(RealtimeEvent.Interrupted)

            is RealtimeEvent.Failed -> {
                if (blacklisted) return
                responding = false
                awaitingResponse = false
                activeResponseId = null
                Log.w(TAG, "server error: ${event.message}")
                onEvent(event)
            }
        }
    }

    /**
     * 模型这一侧的内容。按住时它到了就是上一轮的尾巴：立即把响应号拉黑并取消，
     * 已经拉黑或不属于当前活跃响应的内容一律在此拦截，界面拿不到半块错位音频。
     */
    private fun deliver(event: RealtimeEvent, responseId: String?, blacklisted: Boolean, tag: String?) {
        if (blacklisted) return
        if (turnOpen) {
            responseId?.let {
                blacklistResponse(it)
                late.bind(it)
            }
            if (!bargeHeld) {
                bargeHeld = true
                late.cancel(BARGE_TURN)
                responseId?.let { late.bind(it) }
                send(QwenWire.cancelResponse())
                responding = false
                awaitingResponse = false
                activeResponseId = null
                Log.i(TAG, "barge-in cancelled")
            }
            return
        }
        if (tag != null || bargeHeld) return
        if (responseId != null) {
            if (activeResponseId == null && awaitingResponse) {
                activeResponseId = responseId
                awaitingResponse = false
            } else if (activeResponseId != null && responseId != activeResponseId) {
                return
            }
        }
        onEvent(event)
    }

    companion object {
        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .pingInterval(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
        }

        private const val TAG = "QwenRealtime"
        private const val BARGE_TURN = "barge"
        private const val SetupTimeoutMs = 8_000L

        /** 突发上传单片 100ms（16kHz 单声道 16 位 = 3200 字节），兼顾帧数少与单帧小。 */
        private const val BURST_CHUNK_BYTES = 3_200
        private const val MAX_CANCELLED_IDS = 8

        /** 取消之后等迟到内容的窗口，够覆盖一轮生成来回。 */
        private const val LATE_WINDOW_MS = 1_500L
    }
}
