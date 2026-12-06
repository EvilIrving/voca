package com.voca.speaker.data

import android.app.Application
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.voca.speaker.data.net.VocaNet
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 托管治理配置本机缓存：判定逻辑、默认零外联、安全端点校验、持久化恢复、失败静默降级与协程取消。
 */
@RunWith(RobolectricTestRunner::class)
class RemoteConfigStoreTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        DiagLog.resetForTest()
        app = RuntimeEnvironment.getApplication()
        File(app.filesDir, RemoteConfigStore.FileName).delete()
    }

    @After
    fun tearDown() {
        DiagLog.resetForTest()
        File(app.filesDir, RemoteConfigStore.FileName).delete()
    }

    @Test
    fun `RemoteConfig 辅助方法准确判定强制更新、可选更新、维护态与特性开关`() {
        val empty = RemoteConfig()
        assertFalse(empty.requiresForceUpdate(1))
        assertFalse(empty.hasOptionalUpdate(1))
        assertFalse(empty.isInMaintenance())
        assertFalse(empty.isEnabled("anything"))
        assertTrue(empty.isEnabled("anything", default = true))

        val cfg = RemoteConfig(
            minVersionCode = 5,
            latestVersionCode = 8,
            latestVersionName = "1.8.0",
            updateUrl = "https://voca.onecat.work/download",
            maintenanceMessage = "系统维护中",
            noticeBanner = "新功能已上线",
            flags = mapOf("feature_on" to true, "feature_off" to false),
        )
        assertTrue(cfg.requiresForceUpdate(4))
        assertFalse("已触发强制更新时不再同时算可选更新", cfg.hasOptionalUpdate(4))

        assertFalse(cfg.requiresForceUpdate(5))
        assertTrue(cfg.hasOptionalUpdate(5))
        assertTrue(cfg.hasOptionalUpdate(7))
        assertFalse(cfg.hasOptionalUpdate(8))
        assertFalse(cfg.hasOptionalUpdate(9))

        assertTrue(cfg.isInMaintenance())
        assertFalse(cfg.copy(maintenanceMessage = "   ").isInMaintenance())

        assertTrue(cfg.isEnabled("feature_on"))
        assertFalse(cfg.isEnabled("feature_off", default = true))
        assertTrue(cfg.isEnabled("unknown", default = true))
        assertFalse(cfg.isEnabled("unknown"))
    }

    @Test
    fun `构造与读取阶段绝不发起网络请求，损坏缓存安全回退默认值`() {
        val sent = AtomicInteger(0)
        val countingClient = VocaNet.client(
            extraInterceptors = listOf(
                Interceptor { chain ->
                    sent.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("{}".toResponseBody(VocaNet.JSON_MEDIA_TYPE))
                        .build()
                },
            ),
        )
        val file = File(app.filesDir, "local_only_config.json")
        val fresh = RemoteConfigStore(file = file, customClient = countingClient)
        assertEquals(RemoteConfig(), fresh.config.value)
        assertEquals(0, sent.get())

        file.writeText("{corrupted-json", Charsets.UTF_8)
        val recovered = RemoteConfigStore(file = file, customClient = countingClient)
        assertEquals(RemoteConfig(), recovered.config.value)
        assertEquals(0, sent.get())

        assertSame(VocaNet.baseClient.connectionPool, RemoteConfigStore.defaultClient.connectionPool)
        assertEquals(8_000, RemoteConfigStore.defaultClient.connectTimeoutMillis)
        assertEquals(10_000, RemoteConfigStore.defaultClient.readTimeoutMillis)
    }

    @Test
    fun `refresh 拒绝非法或非 HTTPS 端点且不触发任何请求`() = runBlocking {
        val sent = AtomicInteger(0)
        val countingClient = VocaNet.client(
            extraInterceptors = listOf(
                Interceptor { chain ->
                    sent.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("{}".toResponseBody(VocaNet.JSON_MEDIA_TYPE))
                        .build()
                },
            ),
        )
        val store = RemoteConfigStore(
            file = File(app.filesDir, "unsafe_test_config.json"),
            customClient = countingClient,
            allowLocalCleartext = false,
        )

        assertEquals(RemoteConfig(), store.refresh(""))
        assertEquals(RemoteConfig(), store.refresh("not-a-url"))
        assertEquals(RemoteConfig(), store.refresh("http://api.example.com"))
        assertEquals(RemoteConfig(), store.refresh("http://127.0.0.1:8080"))
        assertEquals("不安全端点必须被拦截，不得发送请求", 0, sent.get())
    }

    @Test
    fun `refresh 拉取配置并持久化到 remote_config_json，重启后可直接恢复`() = runBlocking {
        var lastMethod = ""
        var lastPath = ""
        var lastQuery = emptyMap<String, String>()
        var mode = "snake"

        withServer({ ex ->
            lastMethod = ex.requestMethod
            lastPath = ex.requestURI.rawPath
            lastQuery = parseQuery(ex.requestURI.rawQuery)
            when (mode) {
                "snake" -> respondJson(
                    ex,
                    200,
                    """{
                        "min_version_code": 3,
                        "latest_version_code": 10,
                        "latest_version_name": "1.5.0",
                        "update_url": "https://voca.onecat.work/download",
                        "maintenance_message": "",
                        "notice_banner": "新音色已上线",
                        "flags": {"fast_tts": true, "legacy_ui": false, "ignored": "not-bool"}
                    }""",
                )
                else -> respondJson(
                    ex,
                    200,
                    """{
                        "minVersionCode": 4,
                        "latestVersionCode": 11,
                        "latestVersionName": "1.6.0",
                        "updateUrl": "http://evil.example.com/app.apk",
                        "maintenanceMessage": "短暂升级中",
                        "noticeBanner": "",
                        "flags": {"beta": true}
                    }""",
                )
            }
        }) { baseUrl ->
            val store = RemoteConfigStore(app)
            val fetched = store.refresh("$baseUrl/", currentVersionCode = 7)

            assertEquals("GET", lastMethod)
            assertEquals("/v1/client/config", lastPath)
            assertEquals("android", lastQuery["platform"])
            assertEquals("7", lastQuery["version"])

            assertEquals(3, fetched.minVersionCode)
            assertEquals(10, fetched.latestVersionCode)
            assertEquals("1.5.0", fetched.latestVersionName)
            assertEquals("https://voca.onecat.work/download", fetched.updateUrl)
            assertEquals("", fetched.maintenanceMessage)
            assertEquals("新音色已上线", fetched.noticeBanner)
            assertEquals(mapOf("fast_tts" to true, "legacy_ui" to false), fetched.flags)
            assertTrue(fetched.fetchedAtMs > 0L)
            assertEquals(fetched, store.config.value)

            val persistedFile = File(app.filesDir, RemoteConfigStore.FileName)
            assertTrue("治理配置应写入 filesDir/remote_config.json", persistedFile.isFile)

            // 模拟冷启动重建 Store：无需联网即可读回上次缓存。
            val restored = RemoteConfigStore(app)
            assertEquals(fetched, restored.config.value)

            mode = "camel"
            val timedFile = File(app.filesDir, "camel_config.json")
            val timedStore = RemoteConfigStore(
                file = timedFile,
                clock = { 1_700_000_000_000L },
                allowLocalCleartext = true,
            )
            val second = timedStore.refresh(baseUrl, currentVersionCode = 9)
            assertEquals(4, second.minVersionCode)
            assertEquals(11, second.latestVersionCode)
            assertEquals("1.6.0", second.latestVersionName)
            assertEquals("非安全 http 升级链接应被剔除", "", second.updateUrl)
            assertEquals("短暂升级中", second.maintenanceMessage)
            assertEquals(mapOf("beta" to true), second.flags)
            assertEquals(1_700_000_000_000L, second.fetchedAtMs)
        }
    }

    @Test
    fun `refresh 遇到 404、500、损坏响应与 IO 异常时静默保留上次缓存并记录告警`() = runBlocking {
        val warnings = CopyOnWriteArrayList<String>()
        DiagLog.addSink(
            DiagSink { level, tag, line ->
                if (level == DiagLevel.WARN && tag == "RemoteConfig") {
                    warnings.add(line)
                }
            },
        )

        var responseCode = 200
        var responseBody = """{"latest_version_code":9,"notice_banner":"cached notice","flags":{"ok":true}}"""

        withServer({ ex ->
            respondJson(ex, responseCode, responseBody)
        }) { baseUrl ->
            val file = File(app.filesDir, "fallback_config.json")
            var nowMs = 10_000L
            val store = RemoteConfigStore(file = file, clock = { nowMs }, allowLocalCleartext = true)

            val initial = store.refresh(baseUrl, currentVersionCode = 5)
            assertEquals("cached notice", initial.noticeBanner)
            assertEquals(9, initial.latestVersionCode)
            assertEquals(10_000L, initial.fetchedAtMs)

            nowMs = 20_000L
            responseCode = 404
            responseBody = """{"error":"not_found"}"""
            assertEquals(initial, store.refresh(baseUrl, currentVersionCode = 5))
            assertEquals(initial, store.config.value)

            responseCode = 500
            responseBody = "internal error"
            assertEquals(initial, store.refresh(baseUrl, currentVersionCode = 5))
            assertEquals(initial, store.config.value)

            responseCode = 200
            responseBody = "<html>bad gateway</html>"
            assertEquals(initial, store.refresh(baseUrl, currentVersionCode = 5))
            assertEquals(initial, store.config.value)

            val failingClient = VocaNet.client(
                extraInterceptors = listOf(
                    Interceptor { throw IOException("network unreachable") },
                ),
            )
            val ioStore = RemoteConfigStore(file = file, customClient = failingClient, allowLocalCleartext = true)
            assertEquals("重启后磁盘缓存应保持未损坏的旧配置", initial, ioStore.config.value)
            assertEquals(initial, ioStore.refresh(baseUrl, currentVersionCode = 5))
            assertEquals(initial, ioStore.config.value)

            assertTrue("异常与非 2xx 分支应通过 DiagLog.w 留痕", warnings.size >= 4)
        }
    }

    @Test
    fun `refresh 遇到协程取消时透传 CancellationException 而不吞掉`() = runBlocking {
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
                val store = RemoteConfigStore(
                    file = File(app.filesDir, "cancel_config.json"),
                    allowLocalCleartext = true,
                )
                val cancelled = AtomicBoolean(false)
                val job = launch(Dispatchers.IO) {
                    try {
                        store.refresh("http://127.0.0.1:${server.localPort}", currentVersionCode = 1)
                    } catch (e: CancellationException) {
                        cancelled.set(true)
                        throw e
                    }
                }
                assertTrue(accepted.await(3, TimeUnit.SECONDS))
                job.cancel()
                job.join()
                assertTrue("取消协程必须传播 CancellationException", cancelled.get())
                assertEquals(RemoteConfig(), store.config.value)
            } finally {
                release.countDown()
                serverThread.join(2_000)
            }
        }
    }

    @Test
    fun `checkUpdate 准确区分维护态、强制更新、可选更新与已是最新版，并持久化最新配置`() = runBlocking {
        var payload = ""
        withServer({ ex ->
            respondJson(ex, 200, payload)
        }) { baseUrl ->
            val file = File(app.filesDir, "check_update_states.json")
            var nowMs = 1_000L
            val store = RemoteConfigStore(file = file, clock = { nowMs }, allowLocalCleartext = true)

            // 维护态优先级高于版本升级，即使同时存在更高版本也返回 Maintenance。
            payload = """{
                "min_version_code": 10,
                "latest_version_code": 12,
                "latest_version_name": "2.0.0",
                "update_url": "https://voca.onecat.work/download",
                "maintenance_message": "服务维护中"
            }"""
            val maintenance = store.checkUpdate(baseUrl, currentVersionCode = 5)
            assertTrue(maintenance is UpdateCheckResult.Maintenance)
            val maintenanceCfg = (maintenance as UpdateCheckResult.Maintenance).config
            assertEquals("服务维护中", maintenanceCfg.maintenanceMessage)
            assertEquals(maintenanceCfg, store.config.value)

            nowMs = 2_000L
            payload = """{
                "min_version_code": 8,
                "latest_version_code": 12,
                "latest_version_name": "2.0.0",
                "update_url": "https://voca.onecat.work/download",
                "maintenance_message": ""
            }"""
            val force = store.checkUpdate(baseUrl, currentVersionCode = 5)
            assertTrue(force is UpdateCheckResult.ForceUpdate)
            val forceCfg = (force as UpdateCheckResult.ForceUpdate).config
            assertEquals(8, forceCfg.minVersionCode)
            assertEquals(forceCfg, store.config.value)

            nowMs = 3_000L
            payload = """{
                "min_version_code": 4,
                "latest_version_code": 12,
                "latest_version_name": "2.0.0",
                "update_url": "https://voca.onecat.work/download",
                "maintenance_message": ""
            }"""
            val optional = store.checkUpdate(baseUrl, currentVersionCode = 5)
            assertTrue(optional is UpdateCheckResult.OptionalUpdate)
            val optionalCfg = (optional as UpdateCheckResult.OptionalUpdate).config
            assertEquals("2.0.0", optionalCfg.latestVersionName)
            assertEquals(optionalCfg, store.config.value)

            nowMs = 4_000L
            val upToDate = store.checkUpdate(baseUrl, currentVersionCode = 12)
            assertTrue(upToDate is UpdateCheckResult.UpToDate)
            val upToDateCfg = (upToDate as UpdateCheckResult.UpToDate).config
            assertEquals(4_000L, upToDateCfg.fetchedAtMs)
            assertEquals(upToDateCfg, store.config.value)

            val restored = RemoteConfigStore(file = file, allowLocalCleartext = true)
            assertEquals("成功检查更新后应落盘并可冷启动恢复", upToDateCfg, restored.config.value)
        }
    }

    @Test
    fun `checkUpdate 在不安全地址、HTTP 失败、损坏响应与 IO 异常时返回 Failed 并保留旧缓存`() = runBlocking {
        val sent = AtomicInteger(0)
        val countingClient = VocaNet.client(
            extraInterceptors = listOf(
                Interceptor { chain ->
                    sent.incrementAndGet()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("{}".toResponseBody(VocaNet.JSON_MEDIA_TYPE))
                        .build()
                },
            ),
        )
        val strictStore = RemoteConfigStore(
            file = File(app.filesDir, "check_update_unsafe.json"),
            customClient = countingClient,
            allowLocalCleartext = false,
        )
        assertEquals(UpdateCheckResult.Failed(ProviderFault.HOSTED_UNAVAILABLE), strictStore.checkUpdate(""))
        assertEquals(
            UpdateCheckResult.Failed(ProviderFault.UNSAFE_ENDPOINT),
            strictStore.checkUpdate("http://api.example.com"),
        )
        assertEquals(
            UpdateCheckResult.Failed(ProviderFault.UNSAFE_ENDPOINT),
            strictStore.checkUpdate("http://127.0.0.1:8080"),
        )
        assertEquals(0, sent.get())

        var statusCode = 200
        var body = """{"latest_version_code":5,"latest_version_name":"1.5.0"}"""
        withServer({ ex ->
            respondJson(ex, statusCode, body)
        }) { baseUrl ->
            val file = File(app.filesDir, "check_update_failure.json")
            val store = RemoteConfigStore(file = file, clock = { 50_000L }, allowLocalCleartext = true)

            val initialResult = store.checkUpdate(baseUrl, currentVersionCode = 5)
            assertTrue(initialResult is UpdateCheckResult.UpToDate)
            val initial = (initialResult as UpdateCheckResult.UpToDate).config

            statusCode = 404
            body = """{"error":"not_found"}"""
            assertEquals(
                UpdateCheckResult.Failed(RemoteConfigStore.UPDATE_CHECK_FAILED),
                store.checkUpdate(baseUrl, currentVersionCode = 5),
            )
            assertEquals(initial, store.config.value)

            statusCode = 429
            body = """{"error":"rate_limited"}"""
            assertEquals(
                UpdateCheckResult.Failed(ProviderFault.Busy),
                store.checkUpdate(baseUrl, currentVersionCode = 5),
            )
            assertEquals(initial, store.config.value)

            statusCode = 500
            body = "internal error"
            assertEquals(
                UpdateCheckResult.Failed(RemoteConfigStore.UPDATE_CHECK_FAILED),
                store.checkUpdate(baseUrl, currentVersionCode = 5),
            )
            assertEquals(initial, store.config.value)

            statusCode = 200
            body = "<html>bad gateway</html>"
            assertEquals(
                UpdateCheckResult.Failed(RemoteConfigStore.UPDATE_CHECK_FAILED),
                store.checkUpdate(baseUrl, currentVersionCode = 5),
            )
            assertEquals(initial, store.config.value)

            val ioClient = VocaNet.client(
                extraInterceptors = listOf(Interceptor { throw IOException("offline") }),
            )
            val ioStore = RemoteConfigStore(file = file, customClient = ioClient, allowLocalCleartext = true)
            assertEquals(
                UpdateCheckResult.Failed(ProviderFault.NETWORK_FAILED),
                ioStore.checkUpdate(baseUrl, currentVersionCode = 5),
            )
            assertEquals(initial, ioStore.config.value)
        }
    }

    @Test
    fun `checkUpdate 遇到协程取消时透传 CancellationException`() = runBlocking {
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
                val store = RemoteConfigStore(
                    file = File(app.filesDir, "check_update_cancel.json"),
                    allowLocalCleartext = true,
                )
                val cancelled = AtomicBoolean(false)
                val job = launch(Dispatchers.IO) {
                    try {
                        store.checkUpdate("http://127.0.0.1:${server.localPort}", currentVersionCode = 1)
                    } catch (e: CancellationException) {
                        cancelled.set(true)
                        throw e
                    }
                }
                assertTrue(accepted.await(3, TimeUnit.SECONDS))
                job.cancel()
                job.join()
                assertTrue("取消协程必须传播 CancellationException", cancelled.get())
                assertEquals(RemoteConfig(), store.config.value)
            } finally {
                release.countDown()
                serverThread.join(2_000)
            }
        }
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

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) {
                null
            } else {
                URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                    URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
            }
        }.toMap()
    }
}
