package com.voca.speaker.data.net

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * 托管 WebSocket 句柄：将关闭与强断收敛成幂等状态机，防止多回调并发重复关闭或取消竞态。
 */
class ManagedWebSocket internal constructor() {

    constructor(socket: WebSocket) : this() {
        bind(socket)
    }

    private val socketRef = AtomicReference<WebSocket?>(null)
    private val state = AtomicInteger(STATE_OPEN)

    val socket: WebSocket
        get() = checkNotNull(socketRef.get()) { "WebSocket 尚未绑定" }

    val isCancelled: Boolean
        get() = state.get() == STATE_CANCELLED

    val isClosed: Boolean
        get() = state.get() != STATE_OPEN

    internal fun bind(webSocket: WebSocket) {
        // 协程在建连返回前就取消时，绑定瞬间立即补发 cancel，堵住建连与取消之间的竞态窗口。
        if (socketRef.compareAndSet(null, webSocket) && state.get() == STATE_CANCELLED) {
            webSocket.cancel()
        }
    }

    fun send(text: String): Boolean {
        if (state.get() != STATE_OPEN) return false
        return socketRef.get()?.send(text) ?: false
    }

    fun send(bytes: ByteString): Boolean {
        if (state.get() != STATE_OPEN) return false
        return socketRef.get()?.send(bytes) ?: false
    }

    /** 幂等正常关闭：同一连接只发出一次 Close 帧，取消后不再补发。 */
    fun closeGracefully(code: Int = NORMAL_CLOSURE, reason: String? = "done"): Boolean {
        if (!state.compareAndSet(STATE_OPEN, STATE_CLOSING)) return false
        return socketRef.get()?.close(code, reason) ?: false
    }

    /** 幂等强断连接：即使此前已发起优雅关闭仍可直接切断挂起握手或读流。 */
    fun cancel() {
        if (state.getAndSet(STATE_CANCELLED) == STATE_CANCELLED) return
        socketRef.get()?.cancel()
    }

    /**
     * 挂起等待异步结果并绑定协程取消与超时守卫：
     * 协程取消时立刻强断底层连接，超时同样强断并返回 null。
     */
    suspend fun <T : Any> await(
        result: CompletableDeferred<T>,
        timeoutMs: Long = 0L,
        onCancel: () -> Unit = {},
    ): T? {
        coroutineContext.ensureActive()
        if (isCancelled) {
            return if (result.isCompleted) result.await() else null
        }
        return awaitGuarded(this, onCancel) {
            if (timeoutMs > 0L) withTimeoutOrNull(timeoutMs) { result.await() } else result.await()
        }
    }

    companion object {
        const val NORMAL_CLOSURE: Int = 1000

        private const val STATE_OPEN = 0
        private const val STATE_CLOSING = 1
        private const val STATE_CANCELLED = 2
    }
}

/**
 * 统一 WebSocket 传输底座：封装 OkHttp 回调桥接、半关闭回发、取消后静默与协程生命周期绑定。
 */
object VocaWebSocket {

    fun connect(
        request: Request,
        factory: WebSocket.Factory,
        onOpen: (ManagedWebSocket, Response) -> Unit = { _, _ -> },
        onText: (ManagedWebSocket, String) -> Unit = { _, _ -> },
        onBinary: (ManagedWebSocket, ByteString) -> Unit = { _, _ -> },
        onClosed: (code: Int, reason: String) -> Unit = { _, _ -> },
        onFailure: (Throwable, Response?) -> Unit = { _, _ -> },
    ): ManagedWebSocket = connect(
        openSocket = { listener -> factory.newWebSocket(request, listener) },
        onOpen = onOpen,
        onText = onText,
        onBinary = onBinary,
        onClosed = onClosed,
        onFailure = onFailure,
    )

    fun connect(
        request: Request,
        openSocket: (Request, WebSocketListener) -> WebSocket,
        onOpen: (ManagedWebSocket, Response) -> Unit = { _, _ -> },
        onText: (ManagedWebSocket, String) -> Unit = { _, _ -> },
        onBinary: (ManagedWebSocket, ByteString) -> Unit = { _, _ -> },
        onClosed: (code: Int, reason: String) -> Unit = { _, _ -> },
        onFailure: (Throwable, Response?) -> Unit = { _, _ -> },
    ): ManagedWebSocket = connect(
        openSocket = { listener -> openSocket(request, listener) },
        onOpen = onOpen,
        onText = onText,
        onBinary = onBinary,
        onClosed = onClosed,
        onFailure = onFailure,
    )

    fun connect(
        openSocket: (WebSocketListener) -> WebSocket,
        onOpen: (ManagedWebSocket, Response) -> Unit = { _, _ -> },
        onText: (ManagedWebSocket, String) -> Unit = { _, _ -> },
        onBinary: (ManagedWebSocket, ByteString) -> Unit = { _, _ -> },
        onClosed: (code: Int, reason: String) -> Unit = { _, _ -> },
        onFailure: (Throwable, Response?) -> Unit = { _, _ -> },
    ): ManagedWebSocket = bindConnection(
        managed = ManagedWebSocket(),
        openSocket = openSocket,
        onOpen = onOpen,
        onText = onText,
        onBinary = onBinary,
        onClosed = onClosed,
        onFailure = onFailure,
    )

    suspend fun <T : Any> openAndAwait(
        request: Request,
        factory: WebSocket.Factory,
        timeoutMs: Long = 0L,
        onOpen: (ManagedWebSocket, Response) -> Unit = { _, _ -> },
        onText: (ManagedWebSocket, String, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
        onBinary: (ManagedWebSocket, ByteString, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
        onClosed: (code: Int, reason: String, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
        onFailure: (Throwable, Response?, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
    ): T? = openAndAwait(
        openSocket = { listener -> factory.newWebSocket(request, listener) },
        timeoutMs = timeoutMs,
        onOpen = onOpen,
        onText = onText,
        onBinary = onBinary,
        onClosed = onClosed,
        onFailure = onFailure,
    )

    suspend fun <T : Any> openAndAwait(
        request: Request,
        openSocket: (Request, WebSocketListener) -> WebSocket,
        timeoutMs: Long = 0L,
        onOpen: (ManagedWebSocket, Response) -> Unit = { _, _ -> },
        onText: (ManagedWebSocket, String, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
        onBinary: (ManagedWebSocket, ByteString, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
        onClosed: (code: Int, reason: String, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
        onFailure: (Throwable, Response?, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
    ): T? = openAndAwait(
        openSocket = { listener -> openSocket(request, listener) },
        timeoutMs = timeoutMs,
        onOpen = onOpen,
        onText = onText,
        onBinary = onBinary,
        onClosed = onClosed,
        onFailure = onFailure,
    )

    /**
     * 在当前协程内建连并等待结果：取消监听在建连前就已就绪，消除建连瞬间漏取消的窗口。
     */
    suspend fun <T : Any> openAndAwait(
        openSocket: (WebSocketListener) -> WebSocket,
        timeoutMs: Long = 0L,
        onOpen: (ManagedWebSocket, Response) -> Unit = { _, _ -> },
        onText: (ManagedWebSocket, String, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
        onBinary: (ManagedWebSocket, ByteString, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
        onClosed: (code: Int, reason: String, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
        onFailure: (Throwable, Response?, CompletableDeferred<T>) -> Unit = { _, _, _ -> },
    ): T? {
        val result = CompletableDeferred<T>()
        val managed = ManagedWebSocket()
        return awaitGuarded(managed, onCancel = {}) {
            bindConnection(
                managed = managed,
                openSocket = openSocket,
                onOpen = onOpen,
                onText = { ws, text -> onText(ws, text, result) },
                onBinary = { ws, bytes -> onBinary(ws, bytes, result) },
                onClosed = { code, reason -> onClosed(code, reason, result) },
                onFailure = { error, response -> onFailure(error, response, result) },
            )
            if (timeoutMs > 0L) withTimeoutOrNull(timeoutMs) { result.await() } else result.await()
        }
    }

    private fun bindConnection(
        managed: ManagedWebSocket,
        openSocket: (WebSocketListener) -> WebSocket,
        onOpen: (ManagedWebSocket, Response) -> Unit,
        onText: (ManagedWebSocket, String) -> Unit,
        onBinary: (ManagedWebSocket, ByteString) -> Unit,
        onClosed: (code: Int, reason: String) -> Unit,
        onFailure: (Throwable, Response?) -> Unit,
    ): ManagedWebSocket {
        val terminalDelivered = AtomicBoolean(false)
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                managed.bind(webSocket)
                if (managed.isCancelled) {
                    webSocket.cancel()
                    return
                }
                if (managed.isClosed) return
                onOpen(managed, response)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                managed.bind(webSocket)
                if (managed.isCancelled) return
                onText(managed, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                managed.bind(webSocket)
                if (managed.isCancelled) return
                onBinary(managed, bytes)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                managed.bind(webSocket)
                // 对端发起关闭时立刻回发 Close 帧，避免底层连接悬停在半关闭态。
                managed.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, null)
                if (!managed.isCancelled && terminalDelivered.compareAndSet(false, true)) {
                    onClosed(code, reason)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                managed.bind(webSocket)
                if (!managed.isCancelled && terminalDelivered.compareAndSet(false, true)) {
                    onClosed(code, reason)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                managed.bind(webSocket)
                if (!managed.isCancelled && terminalDelivered.compareAndSet(false, true)) {
                    onFailure(t, response)
                }
            }
        }
        managed.bind(openSocket(listener))
        return managed
    }
}

private suspend fun <T : Any> awaitGuarded(
    managed: ManagedWebSocket,
    onCancel: () -> Unit,
    body: suspend () -> T?,
): T? {
    coroutineContext.ensureActive()
    val finished = AtomicBoolean(false)
    val cancelHandled = AtomicBoolean(false)
    fun abort() {
        if (cancelHandled.compareAndSet(false, true)) {
            managed.cancel()
            onCancel()
        }
    }
    return try {
        coroutineScope {
            // 使用 Unconfined 监听取消，在父 Job 进入 Cancelling 的当前调用栈立刻断开连接，无需等待调度器切回。
            val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!finished.get()) abort()
                }
            }
            try {
                val outcome = body()
                if (outcome == null) managed.cancel()
                outcome
            } finally {
                finished.set(true)
                watcher.cancel()
            }
        }
    } catch (e: CancellationException) {
        abort()
        throw e
    }
}
