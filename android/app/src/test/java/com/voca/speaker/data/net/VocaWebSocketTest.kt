package com.voca.speaker.data.net

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VocaWebSocketTest {

    @Test
    fun `本地环回 WebSocket 完成建连、文本与二进制往返及优雅关闭`() = runBlocking {
        ServerSocket(0).use { server ->
            val serverThread = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { clientSocket ->
                        val input = BufferedInputStream(clientSocket.getInputStream())
                        val output = clientSocket.getOutputStream()
                        val wsKey = readUpgradeKey(input) ?: return@use
                        val accept = websocketAccept(wsKey)
                        val upgrade = "HTTP/1.1 101 Switching Protocols\r\n" +
                            "Upgrade: websocket\r\n" +
                            "Connection: Upgrade\r\n" +
                            "Sec-WebSocket-Accept: $accept\r\n\r\n"
                        output.write(upgrade.toByteArray(Charsets.US_ASCII))
                        output.flush()

                        while (true) {
                            val b0 = input.read()
                            if (b0 < 0) break
                            val b1 = input.read()
                            if (b1 < 0) break
                            val opcode = b0 and 0x0F
                            val masked = (b1 and 0x80) != 0
                            val len = b1 and 0x7F
                            val mask = ByteArray(4)
                            if (masked && !readFully(input, mask)) break
                            val payload = ByteArray(len)
                            if (!readFully(input, payload)) break
                            if (masked) {
                                for (i in 0 until len) {
                                    payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                                }
                            }
                            when (opcode) {
                                0x1, 0x2 -> {
                                    output.write(0x80 or opcode)
                                    output.write(payload.size)
                                    output.write(payload)
                                    output.flush()
                                }
                                0x8 -> {
                                    output.write(0x88)
                                    output.write(payload.size)
                                    output.write(payload)
                                    output.flush()
                                    // 先半关闭写端等待对端收完关闭帧，防止环回套接字直接关闭触发 RST。
                                    clientSocket.shutdownOutput()
                                    while (input.read() >= 0) {
                                        // 排空对端关闭前的剩余字节。
                                    }
                                    break
                                }
                            }
                        }
                    }
                }
            }
            try {
                val opened = AtomicBoolean(false)
                val receivedText = mutableListOf<String>()
                val receivedBinary = mutableListOf<ByteArray>()
                val closedCount = AtomicInteger(0)
                val binaryPayload = byteArrayOf(11, 22, 33, 44)
                val req = Request.Builder().url("ws://127.0.0.1:${server.localPort}/echo").build()

                val outcome = VocaWebSocket.openAndAwait<String>(
                    request = req,
                    factory = VocaNet.client(connectSec = 5, readSec = 5),
                    timeoutMs = 5_000L,
                    onOpen = { ws, _ ->
                        opened.set(true)
                        ws.send("hello-ws")
                        ws.send(binaryPayload.toByteString())
                    },
                    onText = { ws, text, _ ->
                        receivedText += text
                        if (receivedBinary.isNotEmpty()) {
                            ws.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "done")
                        }
                    },
                    onBinary = { ws, bytes, _ ->
                        receivedBinary += bytes.toByteArray()
                        if (receivedText.isNotEmpty()) {
                            ws.closeGracefully(ManagedWebSocket.NORMAL_CLOSURE, "done")
                        }
                    },
                    onClosed = { code, reason, done ->
                        closedCount.incrementAndGet()
                        done.complete("closed:$code:$reason")
                    },
                    onFailure = { error, _, done ->
                        done.completeExceptionally(error)
                    },
                )

                assertTrue(opened.get())
                assertEquals(listOf("hello-ws"), receivedText)
                assertEquals(1, receivedBinary.size)
                assertArrayEquals(binaryPayload, receivedBinary[0])
                assertEquals("closed:1000:done", outcome)
                assertEquals(1, closedCount.get())
            } finally {
                serverThread.join(2_000)
            }
        }
    }

    @Test
    fun `Fake Factory 下回调桥接、半关闭回发与 closeGracefully 幂等成立`() {
        val sentText = mutableListOf<String>()
        val sentBinary = mutableListOf<ByteArray>()
        val closeCalls = AtomicInteger(0)
        val cancelCalls = AtomicInteger(0)
        val closedEvents = mutableListOf<Pair<Int, String>>()
        val receivedText = mutableListOf<String>()
        val receivedBinary = mutableListOf<ByteArray>()
        lateinit var capturedListener: WebSocketListener
        lateinit var fakeSocket: WebSocket

        val factory = fakeFactory { _, listener ->
            capturedListener = listener
            fakeSocket = fakeWebSocket(
                onSendText = { sentText += it; true },
                onSendBytes = { sentBinary += it.toByteArray(); true },
                onClose = { _, _ -> closeCalls.incrementAndGet(); true },
                onCancel = { cancelCalls.incrementAndGet() },
            )
            fakeSocket
        }
        val req = Request.Builder().url("https://example.com/ws").build()
        val managed = VocaWebSocket.connect(
            request = req,
            factory = factory,
            onOpen = { ws, _ ->
                assertSame(fakeSocket, ws.socket)
                assertTrue(ws.send("ping"))
                assertTrue(ws.send(byteArrayOf(1, 2).toByteString()))
            },
            onText = { _, text -> receivedText += text },
            onBinary = { _, bytes -> receivedBinary += bytes.toByteArray() },
            onClosed = { code, reason -> closedEvents += code to reason },
        )

        capturedListener.onOpen(fakeSocket, ok101Response(req))
        capturedListener.onMessage(fakeSocket, "pong")
        capturedListener.onMessage(fakeSocket, byteArrayOf(3, 4).toByteString())
        capturedListener.onClosing(fakeSocket, 1000, "peer-done")
        capturedListener.onClosed(fakeSocket, 1000, "peer-done")

        assertEquals(listOf("ping"), sentText)
        assertArrayEquals(byteArrayOf(1, 2), sentBinary.single())
        assertEquals(listOf("pong"), receivedText)
        assertArrayEquals(byteArrayOf(3, 4), receivedBinary.single())
        assertEquals(listOf(1000 to "peer-done"), closedEvents)
        assertEquals(1, closeCalls.get())
        assertFalse(managed.closeGracefully(1000, "again"))
        assertEquals(1, closeCalls.get())

        // 发起优雅关闭后仍可调用 cancel 强断，且重复 cancel 幂等。
        managed.cancel()
        managed.cancel()
        assertEquals(1, cancelCalls.get())
        assertTrue(managed.isCancelled)
    }

    @Test
    fun `协程取消立即触发底层 WebSocket cancel 并屏蔽后续滞后回调`() = runBlocking {
        val cancelCalls = AtomicInteger(0)
        val lateCallbacks = AtomicInteger(0)
        lateinit var capturedListener: WebSocketListener
        lateinit var fakeSocket: WebSocket

        val factory = fakeFactory { _, listener ->
            capturedListener = listener
            fakeSocket = fakeWebSocket(onCancel = { cancelCalls.incrementAndGet() })
            fakeSocket
        }
        val req = Request.Builder().url("https://example.com/hang").build()

        // UNDISPATCHED 确保建连绑定与取消监听就绪后才交回控制权，消除线程调度竞态。
        val job = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            VocaWebSocket.openAndAwait<String>(
                request = req,
                factory = factory,
                timeoutMs = 30_000L,
                onText = { _, _, _ -> lateCallbacks.incrementAndGet() },
                onFailure = { _, _, _ -> lateCallbacks.incrementAndGet() },
                onClosed = { _, _, _ -> lateCallbacks.incrementAndGet() },
            )
        }

        job.cancel()
        assertEquals("协程取消必须在当前调用栈立刻强断 socket", 1, cancelCalls.get())
        withTimeout(3_000L) { job.join() }

        // 取消之后滞后到达的消息与异常回调必须被静默丢弃。
        capturedListener.onMessage(fakeSocket, "late-frame")
        capturedListener.onFailure(fakeSocket, IOException("canceled"), null)
        capturedListener.onClosed(fakeSocket, 1000, "late")
        assertEquals(0, lateCallbacks.get())
    }

    @Test
    fun `本地环回握手挂起时协程取消立即结束等待不拖到超时`() = runBlocking {
        ServerSocket(0).use { server ->
            val accepted = CountDownLatch(1)
            val release = CountDownLatch(1)
            val serverThread = thread(isDaemon = true) {
                runCatching {
                    server.accept().use {
                        accepted.countDown()
                        release.await(5, TimeUnit.SECONDS)
                    }
                }
            }
            try {
                val req = Request.Builder().url("ws://127.0.0.1:${server.localPort}/hang").build()
                val job = launch(Dispatchers.IO) {
                    VocaWebSocket.openAndAwait<String>(
                        request = req,
                        factory = VocaNet.client(connectSec = 5, readSec = 30),
                        timeoutMs = 30_000L,
                    )
                }
                assertTrue(accepted.await(3, TimeUnit.SECONDS))
                job.cancel()
                withTimeout(3_000L) { job.join() }
            } finally {
                release.countDown()
                serverThread.join(2_000)
            }
        }
    }

    @Test
    fun `超时守卫强断连接并返回 null，失败响应与异常完整向上传播`() = runBlocking {
        val timeoutCancels = AtomicInteger(0)
        val timeoutFactory = fakeFactory { _, _ ->
            fakeWebSocket(onCancel = { timeoutCancels.incrementAndGet() })
        }
        val req = Request.Builder().url("https://example.com/slow").build()
        val timedOut = VocaWebSocket.openAndAwait<String>(
            request = req,
            factory = timeoutFactory,
            timeoutMs = 40L,
        )
        assertNull(timedOut)
        assertEquals(1, timeoutCancels.get())

        val awaitCancels = AtomicInteger(0)
        val onCancelCalls = AtomicInteger(0)
        val managed = VocaWebSocket.connect(
            request = req,
            factory = fakeFactory { _, _ -> fakeWebSocket(onCancel = { awaitCancels.incrementAndGet() }) },
        )
        val pending = CompletableDeferred<String>()
        val awaitJob = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            managed.await(pending, timeoutMs = 30_000L, onCancel = { onCancelCalls.incrementAndGet() })
        }
        awaitJob.cancel()
        assertEquals(1, awaitCancels.get())
        assertEquals(1, onCancelCalls.get())
        withTimeout(3_000L) { awaitJob.join() }

        val fakeFailureFactory = fakeFactory { request, listener ->
            val socket = fakeWebSocket()
            val resp = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(401)
                .message("Unauthorized")
                .body("invalid key".toResponseBody(VocaNet.JSON_MEDIA_TYPE))
                .build()
            listener.onFailure(socket, IOException("handshake rejected"), resp)
            socket
        }
        try {
            VocaWebSocket.openAndAwait<String>(
                request = req,
                factory = fakeFailureFactory,
                onFailure = { error, response, done ->
                    val body = response?.body?.string().orEmpty()
                    done.completeExceptionally(IllegalStateException("http=${response?.code}:$body", error))
                },
            )
            fail("预期传播失败异常")
        } catch (e: IllegalStateException) {
            assertEquals("http=401:invalid key", e.message)
            assertTrue(generateSequence<Throwable>(e) { it.cause }.any { it is IOException })
        }

        // 真实环回非 101 拒绝握手同样通过 onFailure 携带状态码与响应体。
        ServerSocket(0).use { server ->
            val serverThread = thread(isDaemon = true) {
                runCatching {
                    server.accept().use { socket ->
                        val input = BufferedInputStream(socket.getInputStream())
                        readUpgradeKey(input)
                        val resp = "HTTP/1.1 401 Unauthorized\r\n" +
                            "Content-Length: 7\r\n" +
                            "Connection: close\r\n\r\n" +
                            "bad key"
                        socket.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                        socket.getOutputStream().flush()
                        socket.shutdownOutput()
                        while (input.read() >= 0) {
                            // 等待客户端读完错误体并断开连接。
                        }
                    }
                }
            }
            try {
                val failReq = Request.Builder().url("ws://127.0.0.1:${server.localPort}/reject").build()
                val failure = VocaWebSocket.openAndAwait<Triple<Throwable, Int?, String>>(
                    request = failReq,
                    factory = VocaNet.client(connectSec = 5, readSec = 5),
                    timeoutMs = 5_000L,
                    onFailure = { error, response, done ->
                        val body = runCatching { response?.body?.string() }.getOrNull().orEmpty()
                        done.complete(Triple(error, response?.code, body))
                    },
                )
                assertTrue(failure?.first is IOException)
                assertEquals(401, failure?.second)
                assertEquals("bad key", failure?.third)
            } finally {
                serverThread.join(2_000)
            }
        }
    }

    private fun readUpgradeKey(input: InputStream): String? {
        val headerBuf = StringBuilder()
        var wsKey: String? = null
        while (true) {
            val ch = input.read()
            if (ch < 0) return wsKey
            headerBuf.append(ch.toChar())
            if (headerBuf.endsWith("\r\n")) {
                val line = headerBuf.substring(0, headerBuf.length - 2)
                headerBuf.setLength(0)
                if (line.isEmpty()) return wsKey
                if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) {
                    wsKey = line.substringAfter(':').trim()
                }
            }
        }
    }

    private fun websocketAccept(key: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII))
        return Base64.getEncoder().encodeToString(digest)
    }

    private fun readFully(input: InputStream, dst: ByteArray): Boolean {
        var offset = 0
        while (offset < dst.size) {
            val read = input.read(dst, offset, dst.size - offset)
            if (read < 0) return false
            offset += read
        }
        return true
    }

    private fun ok101Response(request: Request): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(101)
        .message("Switching Protocols")
        .build()

    private fun fakeFactory(block: (Request, WebSocketListener) -> WebSocket): WebSocket.Factory =
        object : WebSocket.Factory {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket =
                block(request, listener)
        }

    private fun fakeWebSocket(
        onSendText: (String) -> Boolean = { true },
        onSendBytes: (ByteString) -> Boolean = { true },
        onClose: (Int, String?) -> Boolean = { _, _ -> true },
        onCancel: () -> Unit = {},
    ): WebSocket = object : WebSocket {
        override fun request(): Request = Request.Builder().url("https://example.com").build()
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean = onSendText(text)
        override fun send(bytes: ByteString): Boolean = onSendBytes(bytes)
        override fun close(code: Int, reason: String?): Boolean = onClose(code, reason)
        override fun cancel() = onCancel()
    }
}
