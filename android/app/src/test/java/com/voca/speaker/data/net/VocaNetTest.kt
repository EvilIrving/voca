package com.voca.speaker.data.net

import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.analysis.AnalysisOutcome
import com.voca.speaker.data.analysis.AuthSpec
import com.voca.speaker.data.analysis.DialogueMessage
import com.voca.speaker.data.analysis.DialogueOutcome
import com.voca.speaker.data.analysis.OpenAiCompatibleEngine
import com.voca.speaker.data.analysis.TextEngineConfig
import com.voca.speaker.data.analysis.TextProviderCatalog
import com.voca.speaker.data.speech.SentencePipelinedTts
import com.voca.speaker.data.speech.TtsResult
import java.io.IOException
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
class VocaNetTest {

    @After
    fun tearDown() {
        VocaNet.setUnauthorizedHandler(null)
    }

    @Test
    fun `client 复用 baseClient 的连接池与调度器并应用独立超时`() {
        val derived = VocaNet.client(connectSec = 5, readSec = 15, writeSec = 20, callSec = 60)

        assertSame(VocaNet.baseClient.connectionPool, derived.connectionPool)
        assertSame(VocaNet.baseClient.dispatcher, derived.dispatcher)
        assertEquals(5_000, derived.connectTimeoutMillis)
        assertEquals(15_000, derived.readTimeoutMillis)
        assertEquals(20_000, derived.writeTimeoutMillis)
        assertEquals(60_000, derived.callTimeoutMillis)
    }

    @Test
    fun `newRequestId 与 newIdempotencyKey 生成合规唯一标识`() {
        val firstReqId = VocaNet.newRequestId()
        val secondReqId = VocaNet.newRequestId()
        assertEquals(16, firstReqId.length)
        assertTrue(firstReqId.matches(Regex("[0-9a-f]{16}")))
        assertNotEquals(firstReqId, secondReqId)

        val firstKey = VocaNet.newIdempotencyKey()
        val secondKey = VocaNet.newIdempotencyKey()
        assertEquals(firstKey, UUID.fromString(firstKey).toString())
        assertNotEquals(firstKey, secondKey)
    }

    @Test
    fun `RequestIdInterceptor 补齐缺失请求标识、保留已有标识且不消费错误响应体`() {
        val seenIds = mutableListOf<String?>()
        val terminal = Interceptor { chain ->
            val req = chain.request()
            seenIds += req.header(VocaNet.HEADER_REQUEST_ID)
            val status = if (req.url.encodedPath == "/err") 500 else 200
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message(if (status == 200) "OK" else "Error")
                .header(VocaNet.HEADER_REQUEST_ID, "srv-trace-9")
                .body("payload-$status".toResponseBody(VocaNet.JSON_MEDIA_TYPE))
                .build()
        }
        val client = VocaNet.client(extraInterceptors = listOf(VocaNet.RequestIdInterceptor, terminal))

        client.newCall(Request.Builder().url("https://api.example.com/ok").build()).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("payload-200", resp.body.string())
        }
        client.newCall(
            Request.Builder()
                .url("https://api.example.com/err")
                .header(VocaNet.HEADER_REQUEST_ID, "custom-trace-1")
                .build(),
        ).execute().use { resp ->
            assertEquals(500, resp.code)
            assertEquals("payload-500", resp.body.string())
        }

        assertEquals(2, seenIds.size)
        assertNotNull(seenIds[0])
        assertTrue(seenIds[0]!!.matches(Regex("[0-9a-f]{16}")))
        assertEquals("custom-trace-1", seenIds[1])
    }

    @Test
    fun `newTraceparent 生成合规 W3C 追踪头且 RequestIdInterceptor 注入并保留已有值`() {
        val pattern = Regex("^00-[0-9a-f]{32}-[0-9a-f]{16}-01$")
        val first = VocaNet.newTraceparent()
        val second = VocaNet.newTraceparent()
        assertTrue(pattern.matches(first))
        assertTrue(pattern.matches(second))
        assertNotEquals(first, second)

        val seenTraceparents = mutableListOf<String?>()
        val seenRequestIds = mutableListOf<String?>()
        val terminal = Interceptor { chain ->
            val req = chain.request()
            seenTraceparents += req.header(VocaNet.HEADER_TRACEPARENT)
            seenRequestIds += req.header(VocaNet.HEADER_REQUEST_ID)
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("ok".toResponseBody(VocaNet.JSON_MEDIA_TYPE))
                .build()
        }
        val client = VocaNet.client(extraInterceptors = listOf(VocaNet.RequestIdInterceptor, terminal))

        client.newCall(Request.Builder().url("https://api.example.com/auto").build()).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        val customTrace = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        client.newCall(
            Request.Builder()
                .url("https://api.example.com/custom")
                .header(VocaNet.HEADER_TRACEPARENT, customTrace)
                .build(),
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        assertEquals(2, seenTraceparents.size)
        assertNotNull(seenTraceparents[0])
        assertTrue(pattern.matches(seenTraceparents[0]!!))
        assertEquals(customTrace, seenTraceparents[1])
        assertNotNull(seenRequestIds[0])
        assertNotNull(seenRequestIds[1])
    }

    @Test
    fun `isSafeEndpointUrl 在正式模式强制 HTTPS，在调试模式额外放行本机环回`() {
        assertTrue(VocaNet.isSafeEndpointUrl("https://api.example.com/v1", allowLocalCleartext = false))
        assertTrue(VocaNet.isSafeEndpointUrl("https://api.example.com/v1", allowLocalCleartext = true))

        assertFalse(VocaNet.isSafeEndpointUrl("http://api.example.com/v1", allowLocalCleartext = false))
        assertFalse(VocaNet.isSafeEndpointUrl("http://api.example.com/v1", allowLocalCleartext = true))

        assertTrue(VocaNet.isSafeEndpointUrl("http://127.0.0.1:8080/v1", allowLocalCleartext = true))
        assertTrue(VocaNet.isSafeEndpointUrl("http://localhost:8080/v1", allowLocalCleartext = true))
        assertTrue(VocaNet.isSafeEndpointUrl("http://10.0.2.2:8080/v1", allowLocalCleartext = true))

        assertFalse(VocaNet.isSafeEndpointUrl("http://127.0.0.1:8080/v1", allowLocalCleartext = false))
        assertFalse(VocaNet.isSafeEndpointUrl("http://localhost:8080/v1", allowLocalCleartext = false))
        assertFalse(VocaNet.isSafeEndpointUrl("http://10.0.2.2:8080/v1", allowLocalCleartext = false))

        assertFalse(VocaNet.isSafeEndpointUrl("", allowLocalCleartext = true))
        assertFalse(VocaNet.isSafeEndpointUrl("not-a-url", allowLocalCleartext = true))
        assertFalse(VocaNet.isSafeEndpointUrl("ftp://example.com/v1", allowLocalCleartext = true))
    }

    @Test
    fun `OpenAiCompatibleEngine 拒绝非 HTTPS 自定义端点且不发网络请求`() = runBlocking {
        val sent = AtomicInteger(0)
        val client = VocaNet.client(
            extraInterceptors = listOf(
                Interceptor { chain ->
                    sent.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"choices":[{"message":{"content":"ok"}}]}""".toResponseBody(VocaNet.JSON_MEDIA_TYPE))
                        .build()
                },
            ),
        )
        val config = TextEngineConfig(
            provider = TextProviderCatalog.custom,
            model = "custom-model",
            endpoint = "http://api.example.com/v1",
            auth = AuthSpec.bearer(),
            apiKey = "sk-test",
        )
        val engine = OpenAiCompatibleEngine(config, client)

        assertEquals(
            DialogueOutcome.Failed(ProviderFault.UNSAFE_ENDPOINT),
            engine.streamReply("Be concise.", listOf(DialogueMessage("user", "Hi"))) {},
        )
        assertEquals(
            AnalysisOutcome.Failed(ProviderFault.UNSAFE_ENDPOINT),
            engine.analyzeOutcome("Hello there", "turn-1"),
        )
        assertNull(engine.translate("Hello"))
        assertEquals(0, sent.get())
    }

    @Test
    fun `全局 401 回调上报去除空白后的令牌并容忍空令牌与回调异常`() {
        val captured = mutableListOf<String>()
        VocaNet.setUnauthorizedHandler { captured += it }

        VocaNet.notifyUnauthorized("  tok_live_1  ")
        VocaNet.notifyUnauthorized("   ")
        assertEquals(listOf("tok_live_1"), captured)

        VocaNet.setUnauthorizedHandler { throw IllegalStateException("listener crash") }
        VocaNet.notifyUnauthorized("tok_live_2")

        VocaNet.setUnauthorizedHandler(null)
        VocaNet.notifyUnauthorized("tok_live_3")
        assertEquals(listOf("tok_live_1"), captured)
    }

    @Test
    fun `withRetry 按条件重试瞬态异常且绝不重试 CancellationException`() = runBlocking {
        val attempts = mutableListOf<Int>()
        val result = VocaNet.withRetry(
            maxAttempts = 3,
            initialDelayMs = 0L,
            shouldRetry = { it is IOException },
        ) { attempt ->
            attempts += attempt
            if (attempt < 3) throw IOException("transient-$attempt")
            "ok"
        }
        assertEquals("ok", result)
        assertEquals(listOf(1, 2, 3), attempts)

        var nonRetryCount = 0
        try {
            VocaNet.withRetry(
                maxAttempts = 3,
                initialDelayMs = 0L,
                shouldRetry = { it is IOException },
            ) {
                nonRetryCount += 1
                throw IllegalArgumentException("bad input")
            }
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            assertEquals(1, nonRetryCount)
        }

        var cancelCount = 0
        try {
            VocaNet.withRetry(
                maxAttempts = 3,
                initialDelayMs = 0L,
                shouldRetry = { true },
            ) {
                cancelCount += 1
                throw CancellationException("cancelled")
            }
            fail("expected CancellationException")
        } catch (_: CancellationException) {
            assertEquals(1, cancelCount)
        }

        var exhaustedCount = 0
        try {
            VocaNet.withRetry(
                maxAttempts = 2,
                initialDelayMs = 0L,
                shouldRetry = { it is IOException },
            ) {
                exhaustedCount += 1
                throw IOException("still down")
            }
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("still down", e.message)
            assertEquals(2, exhaustedCount)
        }
    }

    @Test
    fun `useCancellable 正常返回响应并在协程取消时立即取消底层 Call`() = runBlocking {
        val okClient = VocaNet.client(
            extraInterceptors = listOf(
                Interceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("hello".toResponseBody(VocaNet.JSON_MEDIA_TYPE))
                        .build()
                },
            ),
        )
        val body = okClient.newCall(Request.Builder().url("https://api.example.com/ping").build())
            .useCancellable { it.body.string() }
        assertEquals("hello", body)

        ServerSocket(0).use { server ->
            val accepted = CountDownLatch(1)
            val release = CountDownLatch(1)
            val serverThread = thread {
                runCatching {
                    server.accept().use {
                        accepted.countDown()
                        release.await(5, TimeUnit.SECONDS)
                    }
                }
            }
            try {
                val call = VocaNet.client(connectSec = 5, readSec = 30)
                    .newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/hang").build())
                val job = launch(Dispatchers.IO) {
                    call.useCancellable { it.body.string() }
                }
                assertTrue(accepted.await(3, TimeUnit.SECONDS))
                job.cancel()
                job.join()
                assertTrue("协程取消必须立刻触发 Call.cancel()", call.isCanceled())
            } finally {
                release.countDown()
                serverThread.join(2_000)
            }
        }
    }

    @Test
    fun `JSON 字段读取、Bearer 鉴权头与流式按行读取安全处理边界输入`() = runBlocking {
        val obj = parseJsonObject(
            """{"s":"  hi ","blank":"   ","n":42,"snum":" 99 ","l":9876543210,"d":88.5,"b":true,"nil":null,"obj":{"k":"v"},"arr":[1,2]}""",
        )!!
        assertEquals("  hi ", obj.stringField("s"))
        assertEquals("hi", obj.nonBlankStringField("s"))
        assertNull(obj.nonBlankStringField("blank"))
        assertEquals(42, obj.intField("n"))
        assertEquals(99, obj.intField("snum"))
        assertEquals(9_876_543_210L, obj.longField("l"))
        assertEquals(88.5, obj.doubleField("d")!!, 0.001)
        assertEquals(true, obj.boolField("b"))
        assertNull(obj.stringField("nil"))
        assertNull(obj.intField("nil"))
        assertNull(obj.longField("nil"))
        assertNull(obj.doubleField("nil"))
        assertNull(obj.boolField("nil"))
        assertEquals("v", obj.objField("obj")?.stringField("k"))
        assertEquals(2, obj.arrayField("arr")?.size)
        assertNull(parseJsonObject("not json"))

        val req = Request.Builder().url("https://api.example.com/v1").bearer("  sk-123  ").build()
        assertEquals("Bearer sk-123", req.header("Authorization"))

        val lines = Buffer().writeUtf8("line1\nline2\nline3\n").readLineSequence().toList()
        assertEquals(listOf("line1", "line2", "line3"), lines)

        val seen = mutableListOf<String>()
        Buffer().writeUtf8("a\nb\nc\n").forEachLineCancellable { line ->
            seen += line
            line != "b"
        }
        assertEquals(listOf("a", "b"), seen)
    }

    @Test
    fun `SentencePipelinedTts cancel 会中止在途句合成协程并干净收敛`() = runBlocking {
        val started = CountDownLatch(1)
        val workerCancelled = AtomicBoolean(false)
        val tts = object : SentencePipelinedTts() {
            override suspend fun synthesizeSentence(
                sentence: String,
                onAudio: (ByteArray) -> Unit,
                registerCall: (Call?) -> Unit,
            ): TtsResult {
                started.countDown()
                try {
                    delay(10_000L)
                    return TtsResult.Done
                } catch (e: CancellationException) {
                    workerCancelled.set(true)
                    throw e
                }
            }
        }
        val session = tts.openStream {}
        session.pushText("Hello world. ")
        assertTrue(started.await(3, TimeUnit.SECONDS))
        session.cancel()
        assertEquals(TtsResult.Done, session.finish())
        // 给取消协程一个调度片落地 catch 块。
        var waited = 0
        while (!workerCancelled.get() && waited < 50) {
            delay(20L)
            waited += 1
        }
        assertTrue("cancel 必须取消后台 scope 里的在途合成协程", workerCancelled.get())
    }

    @Test
    fun `NetworkMonitor 跟踪已校验网络并在 close 与 SecurityException 时安全回落`() {
        val app = RuntimeEnvironment.getApplication()
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val shadowCm = Shadows.shadowOf(cm)
        val active = cm.activeNetwork!!

        val validatedCaps = ShadowNetworkCapabilities.newInstance().also { caps ->
            Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        val unvalidatedCaps = ShadowNetworkCapabilities.newInstance().also { caps ->
            Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        shadowCm.setNetworkCapabilities(active, validatedCaps)

        val monitor = NetworkMonitor(app)
        assertTrue(monitor.isOnline.value)

        val callback = shadowCm.networkCallbacks.single()
        callback.onCapabilitiesChanged(active, unvalidatedCaps)
        assertFalse(monitor.isOnline.value)

        callback.onCapabilitiesChanged(active, validatedCaps)
        assertTrue(monitor.isOnline.value)

        callback.onLost(active)
        assertFalse(monitor.isOnline.value)

        callback.onAvailable(active)
        assertTrue(monitor.isOnline.value)

        monitor.close()
        assertTrue(shadowCm.networkCallbacks.isEmpty())
        monitor.close()

        val nullMonitor = NetworkMonitor(null)
        assertTrue(nullMonitor.isOnline.value)
        nullMonitor.close()

        val deniedContext = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? {
                throw SecurityException("ACCESS_NETWORK_STATE denied")
            }
        }
        val fallbackMonitor = NetworkMonitor(deniedContext)
        assertTrue(fallbackMonitor.isOnline.value)
        fallbackMonitor.close()
    }
}
