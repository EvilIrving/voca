package com.voca.speaker.data

import android.app.Application
import android.os.Build
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.voca.speaker.BuildConfig
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.arrayField
import com.voca.speaker.data.net.intField
import com.voca.speaker.data.net.objField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.stringField
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import okhttp3.Interceptor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 客户端上报通道：崩溃上报成功才清文件、遥测上报成功才裁剪队列、反馈与日志 multipart 直传与鉴权头。
 */
@RunWith(RobolectricTestRunner::class)
class ClientReporterTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        DiagLog.resetForTest()
        Telemetry.resetForTest()
        CrashGuard.resetForTest()
        VocaNet.setUnauthorizedHandler(null)
        app = RuntimeEnvironment.getApplication()
        File(app.filesDir, Telemetry.NdjsonFileName).delete()
        Telemetry.init(app)
        CrashGuard.clearLastCrash(app)
    }

    @After
    fun tearDown() {
        VocaNet.setUnauthorizedHandler(null)
        CrashGuard.clearLastCrash(app)
        File(app.filesDir, Telemetry.NdjsonFileName).delete()
        CrashGuard.resetForTest()
        DiagLog.resetForTest()
        Telemetry.resetForTest()
    }

    @Test
    fun `clientMetaJson 包含设备与应用元信息且 defaultClient 共享连接池与超时`() {
        val reporter = ClientReporter()
        val meta = reporter.clientMetaJson()
        val expectedModel = "${Build.MANUFACTURER.orEmpty().trim()} ${Build.MODEL.orEmpty().trim()}".trim()

        assertEquals("android", meta.stringField("platform"))
        assertEquals(BuildConfig.VERSION_NAME, meta.stringField("app_version"))
        assertEquals(BuildConfig.VERSION_CODE, meta.intField("version_code"))
        assertEquals(Build.VERSION.SDK_INT, meta.intField("sdk_int"))
        assertEquals(expectedModel, meta.stringField("device_model"))
        assertEquals(Telemetry.installId(), meta.stringField("install_id"))

        assertSame(VocaNet.baseClient.connectionPool, ClientReporter.defaultClient.connectionPool)
        assertEquals(10_000, ClientReporter.defaultClient.connectTimeoutMillis)
        assertEquals(20_000, ClientReporter.defaultClient.readTimeoutMillis)
        assertEquals(20_000, ClientReporter.defaultClient.writeTimeoutMillis)
        assertEquals(30_000, ClientReporter.defaultClient.callTimeoutMillis)
    }

    @Test
    fun `uploadPendingCrash 仅在 200 时清理崩溃文件，失败与不安全端点均保留待重试`() = runBlocking {
        val logs = CopyOnWriteArrayList<Pair<DiagLevel, String>>()
        DiagLog.addSink(
            DiagSink { level, tag, line ->
                if (tag == "REPORT") logs.add(level to line)
            },
        )

        val requestCount = AtomicInteger(0)
        var statusCode = 500
        var lastMethod = ""
        var lastPath = ""
        var lastBody = ""

        withServer({ ex ->
            requestCount.incrementAndGet()
            lastMethod = ex.requestMethod
            lastPath = ex.requestURI.rawPath
            lastBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            respondJson(ex, statusCode, """{"ok":true}""")
        }) { baseUrl ->
            val reporter = ClientReporter()

            // 没有崩溃文件时直接返回 false，不发起网络请求。
            assertFalse(reporter.uploadPendingCrash(app, baseUrl))
            assertEquals(0, requestCount.get())

            val crashReport = "time=2026-12-05 10:00:00.000\nthread=main\nIllegalStateException: boom\n"
            File(app.filesDir, CrashGuard.LastCrashFileName).writeText(crashReport, Charsets.UTF_8)

            val strictReporter = ClientReporter(allowLocalCleartext = false)
            assertFalse(strictReporter.uploadPendingCrash(app, "http://api.example.com"))
            assertFalse(strictReporter.uploadPendingCrash(app, baseUrl))
            assertEquals("不安全端点必须被拦截，不得发起请求", 0, requestCount.get())
            assertEquals(crashReport, CrashGuard.readLastCrash(app))

            // 服务端 500：保留 last_crash.txt 供下次启动重试。
            statusCode = 500
            assertFalse(reporter.uploadPendingCrash(app, baseUrl))
            assertEquals(1, requestCount.get())
            assertEquals(crashReport, CrashGuard.readLastCrash(app))
            assertTrue(logs.any { (level, line) -> level == DiagLevel.WARN && line.contains("crash upload http failed") })

            // IO 异常：同样保留 last_crash.txt。
            val ioReporter = ClientReporter(client = failingIoClient())
            assertFalse(ioReporter.uploadPendingCrash(app, baseUrl))
            assertEquals(crashReport, CrashGuard.readLastCrash(app))

            // 服务端 200：校验报文、清理文件并记录 INFO 日志。
            statusCode = 200
            assertTrue(reporter.uploadPendingCrash(app, "$baseUrl/"))
            assertEquals(2, requestCount.get())
            assertEquals("POST", lastMethod)
            assertEquals("/v1/client/crash", lastPath)

            val json = parseJsonObject(lastBody)
            assertNotNull(json)
            assertEquals("android", json!!.stringField("platform"))
            assertEquals(BuildConfig.VERSION_NAME, json.stringField("app_version"))
            assertEquals(BuildConfig.VERSION_CODE, json.intField("version_code"))
            assertEquals(Build.VERSION.SDK_INT, json.intField("sdk_int"))
            assertEquals(Telemetry.installId(), json.stringField("install_id"))
            assertEquals(crashReport, json.stringField("report"))

            assertNull("200 上传成功后应删除 last_crash.txt", CrashGuard.readLastCrash(app))
            assertTrue(logs.any { (level, line) -> level == DiagLevel.INFO && line.contains("crash uploaded") })

            // 已清理后再次调用应直接空操作。
            assertFalse(reporter.uploadPendingCrash(app, baseUrl))
            assertEquals(2, requestCount.get())
        }
    }

    @Test
    fun `telemetryTransport 仅在 200 时裁剪已发事件，500 与 IO 失败均保留队列`() = runBlocking {
        Telemetry.record("session_start", "mode" to "hosted")
        Telemetry.recordTiming(stage = "asr", durationMs = 310L, ok = true, vendor = "hosted")

        val requestCount = AtomicInteger(0)
        var statusCode = 500
        var lastMethod = ""
        var lastPath = ""
        var lastBody = ""

        withServer({ ex ->
            requestCount.incrementAndGet()
            lastMethod = ex.requestMethod
            lastPath = ex.requestURI.rawPath
            lastBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            respondJson(ex, statusCode, """{"accepted":true}""")
        }) { baseUrl ->
            val strictReporter = ClientReporter(allowLocalCleartext = false)
            assertEquals(0, Telemetry.flush(strictReporter.telemetryTransport("http://api.example.com")))
            assertEquals(0, Telemetry.flush(strictReporter.telemetryTransport(baseUrl)))
            assertEquals(0, requestCount.get())
            assertEquals(2, Telemetry.snapshot().size)

            val reporter = ClientReporter()
            statusCode = 500
            assertEquals(0, Telemetry.flush(reporter.telemetryTransport(baseUrl)))
            assertEquals(1, requestCount.get())
            assertEquals("500 响应后事件队列必须保留", 2, Telemetry.snapshot().size)

            val ioReporter = ClientReporter(client = failingIoClient())
            assertEquals(0, Telemetry.flush(ioReporter.telemetryTransport(baseUrl)))
            assertEquals("IO 异常后事件队列必须保留", 2, Telemetry.snapshot().size)

            statusCode = 200
            val delivered = Telemetry.flush(reporter.telemetryTransport("$baseUrl/"))
            assertEquals(2, delivered)
            assertEquals(2, requestCount.get())
            assertEquals("POST", lastMethod)
            assertEquals("/v1/client/events", lastPath)

            val json = parseJsonObject(lastBody)
            assertNotNull(json)
            assertEquals("android", json!!.stringField("platform"))
            assertEquals(BuildConfig.VERSION_NAME, json.stringField("app_version"))
            assertEquals(BuildConfig.VERSION_CODE, json.intField("version_code"))
            assertEquals(Build.VERSION.SDK_INT, json.intField("sdk_int"))
            assertEquals(Telemetry.installId(), json.stringField("install_id"))

            val events = json.arrayField("events")
            assertNotNull(events)
            assertEquals(2, events!!.size)
            val firstEvent = events[0] as JsonObject
            val secondEvent = events[1] as JsonObject
            assertEquals("session_start", firstEvent.stringField("name"))
            assertEquals("hosted", firstEvent.objField("attrs")?.stringField("mode"))
            assertEquals("timing", secondEvent.stringField("name"))
            assertEquals("asr", secondEvent.objField("attrs")?.stringField("stage"))
            assertEquals("310", secondEvent.objField("attrs")?.stringField("duration_ms"))

            assertTrue("200 上报成功后已发事件应已裁剪", Telemetry.snapshot().isEmpty())
        }
    }

    @Test
    fun `submitFeedback 通过 multipart 上传真实日志文件、元信息与鉴权头，并在无文件时脱敏回退日志`() = runBlocking {
        val requestCount = AtomicInteger(0)
        var statusCode = 200
        var lastMethod = ""
        var lastPath = ""
        var lastAuth: String? = null
        var lastRequestId: String? = null
        var lastContentType = ""
        var lastRawBody = ByteArray(0)

        withServer({ ex ->
            requestCount.incrementAndGet()
            lastMethod = ex.requestMethod
            lastPath = ex.requestURI.rawPath
            lastAuth = ex.requestHeaders.getFirst("Authorization")
            lastRequestId = ex.requestHeaders.getFirst(VocaNet.HEADER_REQUEST_ID)
            lastContentType = ex.requestHeaders.getFirst("Content-Type").orEmpty()
            lastRawBody = ex.requestBody.readBytes()
            respondJson(ex, statusCode, """{"received":true}""")
        }) { baseUrl ->
            val reporter = ClientReporter()

            // 空消息与不安全地址在本地拦截，不触发网络请求。
            val emptyResult = reporter.submitFeedback(baseUrl = baseUrl, message = "   ")
            assertEquals(FeedbackResult.Failed(ClientReporter.FEEDBACK_EMPTY), emptyResult)

            val strictReporter = ClientReporter(allowLocalCleartext = false)
            val unsafeResult = strictReporter.submitFeedback(baseUrl = "http://api.example.com", message = "bug")
            assertEquals(FeedbackResult.Failed(ProviderFault.UNSAFE_ENDPOINT), unsafeResult)
            assertEquals(0, requestCount.get())

            // 真实日志文件上传 + Bearer 鉴权头。
            val logFile = File(app.cacheDir, "feedback_real_diag.log")
            val logContent = "2026-12-05 10:01:00.000 I [ASR] started\n2026-12-05 10:01:02.000 W [NET] timeout\n"
            logFile.writeText(logContent, Charsets.UTF_8)
            try {
                val sent = reporter.submitFeedback(
                    baseUrl = "$baseUrl/",
                    message = "  Audio stopped mid-turn  ",
                    contact = "  user@example.com  ",
                    diagLogFile = logFile,
                    fallbackLogText = "fallback should be ignored when file exists",
                    sessionToken = "tok_live_987",
                )
                assertEquals(FeedbackResult.Sent, sent)
                assertEquals(1, requestCount.get())
                assertEquals("POST", lastMethod)
                assertEquals("/v1/client/feedback", lastPath)
                assertEquals("Bearer tok_live_987", lastAuth)
                assertFalse("应由 RequestIdInterceptor 注入 X-Request-Id", lastRequestId.isNullOrBlank())
                assertTrue(lastContentType.startsWith("multipart/form-data"))

                val parts = parseMultipart(lastContentType, lastRawBody).associateBy { it.name }
                assertEquals("Audio stopped mid-turn", parts["message"]?.body)
                assertEquals("user@example.com", parts["contact"]?.body)
                assertEquals("android", parts["platform"]?.body)
                assertEquals(BuildConfig.VERSION_NAME, parts["app_version"]?.body)
                assertEquals(BuildConfig.VERSION_CODE.toString(), parts["version_code"]?.body)
                assertEquals(Build.VERSION.SDK_INT.toString(), parts["sdk_int"]?.body)
                assertEquals(Telemetry.installId(), parts["install_id"]?.body)
                assertNotNull(parts["device_model"])

                val filePart = parts["diag_log"]
                assertNotNull("应包含 diag_log 文件分段", filePart)
                assertEquals("diag.log", filePart!!.filename)
                assertEquals(logContent, filePart.body)
            } finally {
                logFile.delete()
            }

            // 文件不存在时回退到脱敏后的 fallbackLogText，无 token 时不附带 Authorization 头。
            val missingFile = File(app.cacheDir, "does_not_exist.log")
            val fallbackSent = reporter.submitFeedback(
                baseUrl = baseUrl,
                message = "Fallback log case",
                diagLogFile = missingFile,
                fallbackLogText = "auth=Bearer sk-secret123456\nemail=alice@example.com",
                sessionToken = null,
            )
            assertEquals(FeedbackResult.Sent, fallbackSent)
            assertNull("未传 sessionToken 时不应附带 Authorization 头", lastAuth)
            val fallbackParts = parseMultipart(lastContentType, lastRawBody).associateBy { it.name }
            val fallbackLogPart = fallbackParts["diag_log"]
            assertNotNull(fallbackLogPart)
            assertEquals("diag.log", fallbackLogPart!!.filename)
            assertTrue(fallbackLogPart.body.contains("Bearer ***"))
            assertTrue(fallbackLogPart.body.contains("a***@example.com"))
            assertTrue("多行回退日志应保留换行", fallbackLogPart.body.contains('\n'))
            assertFalse(fallbackLogPart.body.contains("sk-secret123456"))
            assertFalse(fallbackLogPart.body.contains("alice@example.com"))

            // 500 归类为通用提交失败。
            statusCode = 500
            val serverFail = reporter.submitFeedback(baseUrl = baseUrl, message = "Retry test")
            assertEquals(FeedbackResult.Failed(ClientReporter.FEEDBACK_FAILED), serverFail)

            // 带 token 的 401 触发未授权回调并归类为登录态失效。
            val revokedToken = AtomicReference<String?>(null)
            VocaNet.setUnauthorizedHandler { snapshot -> revokedToken.set(snapshot) }
            statusCode = 401
            val unauth = reporter.submitFeedback(
                baseUrl = baseUrl,
                message = "Auth expired",
                sessionToken = "expired_tok_1",
            )
            assertEquals(FeedbackResult.Failed(ProviderFault.HOSTED_SESSION_EXPIRED), unauth)
            assertEquals("expired_tok_1", revokedToken.get())

            // IO 异常归类为网络未连通。
            val ioReporter = ClientReporter(client = failingIoClient())
            val netFail = ioReporter.submitFeedback(baseUrl = baseUrl, message = "Offline test")
            assertEquals(FeedbackResult.Failed(ProviderFault.NETWORK_FAILED), netFail)
        }
    }

    @Test
    fun `uploadDiagLog 直传本地日志文件并校验空文件与失败分支`() = runBlocking {
        val requestCount = AtomicInteger(0)
        var statusCode = 200
        var lastPath = ""
        var lastAuth: String? = null
        var lastContentType = ""
        var lastRawBody = ByteArray(0)

        withServer({ ex ->
            requestCount.incrementAndGet()
            lastPath = ex.requestURI.rawPath
            lastAuth = ex.requestHeaders.getFirst("Authorization")
            lastContentType = ex.requestHeaders.getFirst("Content-Type").orEmpty()
            lastRawBody = ex.requestBody.readBytes()
            respondJson(ex, statusCode, """{"ok":true}""")
        }) { baseUrl ->
            val reporter = ClientReporter()
            val missing = File(app.cacheDir, "missing_diag.log")
            assertFalse(reporter.uploadDiagLog(baseUrl, missing))

            val empty = File(app.cacheDir, "empty_diag.log").apply { writeText("") }
            try {
                assertFalse(reporter.uploadDiagLog(baseUrl, empty))
                assertEquals(0, requestCount.get())
            } finally {
                empty.delete()
            }

            val logFile = File(app.cacheDir, "direct_diag.log")
            val bodyText = "2026-12-05 11:00:00.000 I [DIAG] healthy\n"
            logFile.writeText(bodyText, Charsets.UTF_8)
            try {
                assertTrue(
                    reporter.uploadDiagLog(
                        baseUrl = "$baseUrl/",
                        diagLogFile = logFile,
                        reason = "support_upload",
                        sessionToken = "tok_log_7",
                    ),
                )
                assertEquals(1, requestCount.get())
                assertEquals("/v1/client/logs", lastPath)
                assertEquals("Bearer tok_log_7", lastAuth)

                val parts = parseMultipart(lastContentType, lastRawBody).associateBy { it.name }
                assertEquals("support_upload", parts["reason"]?.body)
                assertEquals("diag.log", parts["diag_log"]?.filename)
                assertEquals(bodyText, parts["diag_log"]?.body)

                statusCode = 500
                assertFalse(reporter.uploadDiagLog(baseUrl, logFile))

                val ioReporter = ClientReporter(client = failingIoClient())
                assertFalse(ioReporter.uploadDiagLog(baseUrl, logFile))
            } finally {
                logFile.delete()
            }
        }
    }

    @Test
    fun `上传遇到协程取消时透传 CancellationException 且不误删崩溃文件`() = runBlocking {
        val crashText = "fatal crash waiting to upload\n"
        File(app.filesDir, CrashGuard.LastCrashFileName).writeText(crashText, Charsets.UTF_8)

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
                val reporter = ClientReporter()
                val cancelled = AtomicBoolean(false)
                val job = launch(Dispatchers.IO) {
                    try {
                        reporter.uploadPendingCrash(app, "http://127.0.0.1:${server.localPort}")
                    } catch (e: CancellationException) {
                        cancelled.set(true)
                        throw e
                    }
                }
                assertTrue(accepted.await(3, TimeUnit.SECONDS))
                job.cancel()
                job.join()
                assertTrue("取消协程必须传播 CancellationException", cancelled.get())
                assertEquals("取消上传不能误删 last_crash.txt", crashText, CrashGuard.readLastCrash(app))
            } finally {
                release.countDown()
                serverThread.join(2_000)
            }
        }
    }

    private fun failingIoClient() = VocaNet.client(
        extraInterceptors = listOf(
            Interceptor { throw IOException("network unreachable") },
        ),
    )

    private data class MultipartPart(
        val name: String,
        val filename: String?,
        val contentType: String?,
        val body: String,
    )

    private fun parseMultipart(contentType: String, rawBody: ByteArray): List<MultipartPart> {
        val boundary = Regex("""boundary=([^;\s]+)""")
            .find(contentType)
            ?.groupValues
            ?.get(1)
            ?.trim('"')
            ?: error("Missing multipart boundary in $contentType")
        val text = rawBody.toString(Charsets.UTF_8)
        val segments = text.split("--$boundary")
        val parts = mutableListOf<MultipartPart>()
        for (segment in segments) {
            if (!segment.startsWith("\r\n")) continue
            val content = segment.removePrefix("\r\n").removeSuffix("\r\n")
            val splitIdx = content.indexOf("\r\n\r\n")
            if (splitIdx < 0) continue
            val headerBlock = content.substring(0, splitIdx)
            val body = content.substring(splitIdx + 4)
            var name = ""
            var filename: String? = null
            var partContentType: String? = null
            for (line in headerBlock.split("\r\n")) {
                val lower = line.lowercase()
                if (lower.startsWith("content-disposition:")) {
                    name = Regex("""name="([^"]+)"""").find(line)?.groupValues?.get(1).orEmpty()
                    filename = Regex("""filename="([^"]+)"""").find(line)?.groupValues?.get(1)
                } else if (lower.startsWith("content-type:")) {
                    partContentType = line.substringAfter(':').trim()
                }
            }
            if (name.isNotEmpty()) {
                parts += MultipartPart(name, filename, partContentType, body)
            }
        }
        return parts
    }

    private suspend fun withServer(
        handler: (HttpExchange) -> Unit,
        block: suspend (baseUrl: String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/") { ex ->
            try {
                handler(ex)
            } catch (t: Throwable) {
                runCatching {
                    val bytes = """{"error":"${t.message}"}""".toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(500, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private fun respondJson(ex: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
