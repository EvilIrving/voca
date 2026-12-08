package com.voca.speaker.ui.chat

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.room.Room
import com.voca.speaker.BuildConfig
import com.voca.speaker.data.ClientReporter
import com.voca.speaker.data.CrashGuard
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.FallbackSpeechSynthesizer
import com.voca.speaker.data.FallbackSpeechTranscriber
import com.voca.speaker.data.FallbackTurnAnalyzer
import com.voca.speaker.data.FeedbackResult
import com.voca.speaker.data.ProbeResult
import com.voca.speaker.data.RemoteConfigStore
import com.voca.speaker.data.SeedContent
import com.voca.speaker.data.SessionStore
import com.voca.speaker.data.Telemetry
import com.voca.speaker.data.UpdateCheckResult
import com.voca.speaker.data.analysis.GeminiNativeEngine
import com.voca.speaker.data.analysis.ModelCatalogFetcher
import com.voca.speaker.data.analysis.ModelCatalogStore
import com.voca.speaker.data.analysis.OpenAiCompatibleEngine
import com.voca.speaker.data.analysis.OpenAiResponsesEngine
import com.voca.speaker.data.db.MemoryRow
import com.voca.speaker.data.db.TurnRow
import com.voca.speaker.data.db.VocaDatabase
import com.voca.speaker.data.hosted.HostedSpeechAssessor
import com.voca.speaker.data.hosted.HostedSpeechSynthesizer
import com.voca.speaker.data.hosted.HostedSpeechTranscriber
import com.voca.speaker.data.settings.SettingsStore
import com.voca.speaker.data.startOfLocalDay
import com.voca.speaker.domain.AnalysisCredentials
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.AsrVendor
import com.voca.speaker.domain.AssessorProvider
import com.voca.speaker.domain.CoreLexicon
import com.voca.speaker.domain.CoreLexiconAssetName
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.ProviderGroup
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.TtsVendor
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SettingsControllerTest {

    private val app: Application = RuntimeEnvironment.getApplication()
    private lateinit var prefs: SharedPreferences
    private lateinit var settingsStore: SettingsStore
    private lateinit var db: VocaDatabase
    private lateinit var sessionStore: SessionStore
    private lateinit var catalogServer: FakeCatalogServer
    private lateinit var catalogStore: ModelCatalogStore
    private lateinit var scope: CoroutineScope
    private lateinit var notices: CopyOnWriteArrayList<String>

    @Before
    fun setUp() {
        DiagLog.resetForTest()
        Telemetry.resetForTest()
        CrashGuard.resetForTest()
        CrashGuard.clearLastCrash(app)
        File(app.filesDir, RemoteConfigStore.FileName).delete()
        File(app.filesDir, Telemetry.NdjsonFileName).delete()
        File(app.filesDir, DiagLog.LogFileName).delete()
        File(app.filesDir, DiagLog.PrevLogFileName).delete()
        deleteDiagSnapshots()
        prefs = app.getSharedPreferences("settings_controller_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        settingsStore = SettingsStore(prefs)
        // 清空本机 BuildConfig.DEV_* 注入的默认凭据，确保用例结果与宿主环境无关。
        settingsStore.update { AppSettings(prompt = settingsStore.defaultPrompt) }
        db = Room.inMemoryDatabaseBuilder(app, VocaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        sessionStore = SessionStore(db)
        catalogServer = FakeCatalogServer()
        catalogStore = ModelCatalogStore(
            dao = db.modelCatalogs(),
            fetcher = ModelCatalogFetcher(OkHttpClient.Builder().addInterceptor(catalogServer).build()),
            now = { 1_760_000_000_000L },
        )
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        notices = CopyOnWriteArrayList()
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
        prefs.edit().clear().commit()
        CrashGuard.clearLastCrash(app)
        File(app.filesDir, RemoteConfigStore.FileName).delete()
        File(app.filesDir, Telemetry.NdjsonFileName).delete()
        File(app.filesDir, DiagLog.LogFileName).delete()
        File(app.filesDir, DiagLog.PrevLogFileName).delete()
        deleteDiagSnapshots()
        CrashGuard.resetForTest()
        Telemetry.resetForTest()
        DiagLog.resetForTest()
    }

    @Test
    fun `saveAsr、selectAsr 与 clearAsr 同步更新设置与供应商投影`() {
        val controller = newController()

        controller.saveAsr(AsrVendor.Qwen, mapOf("key" to "sk-qwen"))
        assertEquals(AsrVendor.Qwen, controller.settings.value.asr.provider)
        assertTrue(line(controller, ProviderGroup.Asr, "qwen").let { it.configured && it.active })

        controller.saveAsr(AsrVendor.Doubao, mapOf("key" to "db-key"))
        assertEquals(AsrVendor.Doubao, controller.settings.value.asr.provider)
        assertTrue(line(controller, ProviderGroup.Asr, "qwen").configured)
        assertTrue(line(controller, ProviderGroup.Asr, "doubao").active)

        // 未配置密钥的供应商不允许被选中。
        controller.selectAsr(AsrVendor.OpenAi)
        assertEquals(AsrVendor.Doubao, controller.settings.value.asr.provider)

        controller.selectAsr(AsrVendor.Qwen)
        assertEquals(AsrVendor.Qwen, controller.settings.value.asr.provider)

        // 清空当前生效项后自动回落到另一家已配置的语音识别。
        controller.clearAsr(AsrVendor.Qwen)
        assertEquals(AsrVendor.Doubao, controller.settings.value.asr.provider)
        assertFalse(line(controller, ProviderGroup.Asr, "qwen").configured)
        assertTrue(line(controller, ProviderGroup.Asr, "doubao").active)
    }

    @Test
    fun `saveTts、selectTtsVoice、selectTts 与 clearTts 维护音色与生效供应商`() {
        val controller = newController()

        controller.saveTts(
            vendor = TtsVendor.Doubao,
            values = mapOf("key" to "db-tts"),
            voice = "multi_male_tim_v3_uranus_bigtts",
        )
        assertEquals(TtsVendor.Doubao, controller.settings.value.tts.provider)
        assertTrue(line(controller, ProviderGroup.Tts, "doubao").detail.startsWith("Tim"))

        controller.saveTts(TtsVendor.Azure, mapOf("key" to "az-key", "region" to "eastasia"))
        assertEquals(TtsVendor.Azure, controller.settings.value.tts.provider)

        controller.selectTtsVoice(TtsVendor.Doubao, "multi_female_xiaohe_taiwan_v3_uranus_bigtts")
        assertTrue(line(controller, ProviderGroup.Tts, "doubao").detail.startsWith("小何"))

        controller.selectTts(TtsVendor.Doubao)
        assertEquals(TtsVendor.Doubao, controller.settings.value.tts.provider)

        controller.clearTts(TtsVendor.Doubao)
        assertEquals(TtsVendor.Azure, controller.settings.value.tts.provider)
        assertFalse(line(controller, ProviderGroup.Tts, "doubao").configured)
    }

    @Test
    fun `saveAssessor、selectAssessor 与 clearAssessor 按凭据齐备生效并回落`() {
        val controller = newController()

        controller.saveAssessor(AssessorProvider.Azure, mapOf("key" to "az-k", "region" to "eastasia"))
        assertEquals(AssessorProvider.Azure, controller.settings.value.assessor.resolvedProvider)
        assertTrue(line(controller, ProviderGroup.Assessor, "azure").active)

        controller.saveAssessor(
            AssessorProvider.Xfyun,
            mapOf("appId" to "app-1", "apiKey" to "key-1", "apiSecret" to "sec-1"),
        )
        assertEquals(AssessorProvider.Xfyun, controller.settings.value.assessor.resolvedProvider)

        controller.selectAssessor(AssessorProvider.Tencent)
        assertEquals(AssessorProvider.Xfyun, controller.settings.value.assessor.resolvedProvider)

        controller.selectAssessor(AssessorProvider.Azure)
        assertEquals(AssessorProvider.Azure, controller.settings.value.assessor.resolvedProvider)

        controller.clearAssessor(AssessorProvider.Azure)
        assertEquals(AssessorProvider.Xfyun, controller.settings.value.assessor.resolvedProvider)
    }

    @Test
    fun `savePrompt 与 resetPrompt 更新并恢复出厂提示词`() {
        val controller = newController()

        controller.savePrompt("只练美式职场寒暄")
        assertEquals("只练美式职场寒暄", controller.settings.value.prompt)

        controller.resetPrompt()
        assertEquals(SeedContent.DefaultPrompt, controller.settings.value.prompt)
    }

    @Test
    fun `saveAnalysis 与 clearAnalysis 同步模型目录、采用最新模型且不留幽灵配置`() = runBlocking {
        val controller = newController()

        controller.saveAnalysis("deepseek", AnalysisCredentials(apiKey = "sk-deep"))
        awaitUntil {
            controller.textProviders.value.first { it.id == "deepseek" }.models.isNotEmpty() &&
                controller.settings.value.analysis.of("deepseek").model == "deepseek-chat"
        }

        val models = controller.textProviders.value.first { it.id == "deepseek" }.models.map { it.id }
        assertEquals(listOf("deepseek-chat", "deepseek-v3", "deepseek-coder"), models)
        assertEquals("deepseek-chat", line(controller, ProviderGroup.Text, "deepseek").detail)

        controller.clearAnalysis("deepseek")
        awaitUntil {
            controller.textProviders.value.first { it.id == "deepseek" }.models.isEmpty()
        }
        assertEquals(AnalysisCredentials(), controller.settings.value.analysis.of("deepseek"))
        assertFalse(line(controller, ProviderGroup.Text, "deepseek").configured)
    }

    @Test
    fun `loadInitial 种入默认记忆，updateMemory 与 resetMemory 持久化，跨天每日刷新仅跑一次`() = runBlocking {
        val controller = newController()

        controller.loadInitial()
        assertEquals(SeedContent.DefaultMemory, controller.memoryText.value)
        assertEquals(SeedContent.DefaultMemory, sessionStore.globalMemory())

        controller.updateMemory("  他在准备雅思口语。  ")
        awaitUntil { controller.memoryText.value == "他在准备雅思口语。" && notices.isNotEmpty() }
        assertEquals("他在准备雅思口语。", sessionStore.globalMemory())
        assertEquals(listOf("记忆已更新"), notices.toList())

        notices.clear()
        controller.resetMemory()
        awaitUntil { controller.memoryText.value == SeedContent.DefaultMemory && notices.isNotEmpty() }
        assertEquals(SeedContent.DefaultMemory, sessionStore.globalMemory())

        // 构造昨天落库的记忆与新对话，验证跨天后仅触发一次每日记忆改写。
        val now = System.currentTimeMillis()
        val yesterday = startOfLocalDay(now) - 3_600_000L
        db.memory().put(MemoryRow(id = "global", text = "旧记忆", updatedAt = yesterday))
        db.turns().insertIfAbsent(
            TurnRow(
                id = "u-mem-1",
                speaker = Speaker.User.name,
                text = "I am preparing for my IELTS speaking test next month.",
                reviewJson = null,
                createdAt = yesterday + 60_000L,
                seq = 1,
            ),
        )

        val rewriteCalls = AtomicInteger(0)
        val capturedCurrent = AtomicReference("")
        val dailyController = newController(
            nowMs = { now },
            memoryRewrite = { current, _ ->
                capturedCurrent.set(current)
                rewriteCalls.incrementAndGet()
                "他在准备下个月的雅思口语考试。"
            },
        )
        dailyController.loadInitial()
        awaitUntil {
            rewriteCalls.get() == 1 &&
                dailyController.memoryText.value == "他在准备下个月的雅思口语考试。" &&
                sessionStore.globalMemory() == "他在准备下个月的雅思口语考试。"
        }
        assertEquals("旧记忆", capturedCurrent.get())

        // 同一天内再次刷新直接跳过，不重复发起文本请求。
        assertFalse(dailyController.refreshDailyMemory())
        assertEquals(1, rewriteCalls.get())
    }

    @Test
    fun `每日记忆刷新携带本机核心词库离线统计出的主动口语水平画像`() = runBlocking {
        val now = System.currentTimeMillis()
        val yesterday = startOfLocalDay(now) - 3_600_000L
        db.memory().put(MemoryRow(id = "global", text = "旧记忆", updatedAt = yesterday))
        val sampleTurns = listOf(
            "Yesterday I went to the office early and talked with my manager about our quarterly budget plan.",
            "We need to analyze customer feedback, organize the project schedule, and solve the delivery issue.",
            "After dinner I walked home, watched a short movie, and practiced English speaking with my friends.",
        )
        sampleTurns.forEachIndexed { idx, text ->
            db.turns().insertIfAbsent(
                TurnRow(
                    id = "u-lex-$idx",
                    speaker = Speaker.User.name,
                    text = text,
                    reviewJson = null,
                    createdAt = yesterday + (idx + 1) * 60_000L,
                    seq = idx.toLong() + 1L,
                ),
            )
        }
        val lexiconFile = listOf(
            File("src/main/assets/$CoreLexiconAssetName"),
            File("app/src/main/assets/$CoreLexiconAssetName"),
        ).first { it.isFile }
        val lexicon = CoreLexicon.parse(lexiconFile.readText())
        val capturedMaterial = AtomicReference("")
        val controller = SettingsController(
            scope = scope,
            settingsStore = settingsStore,
            catalogs = catalogStore,
            store = sessionStore,
            showNotice = notices::add,
            ioDispatcher = Dispatchers.IO,
            nowMs = { now },
            memoryRewrite = { _, material ->
                capturedMaterial.set(material)
                "已吸收主动词汇画像的新记忆。"
            },
            lexiconProvider = { lexicon },
        )

        assertTrue(controller.refreshDailyMemory())
        assertTrue(
            "每日记忆材料应附带本机词库统计摘要，实际=${capturedMaterial.get()}",
            capturedMaterial.get().contains("本机词库统计："),
        )
    }

    @Test
    fun `四路服务装配与厂商标签在托管与自带密钥之间正确切换`() {
        val controller = newController()

        assertFalse(controller.canTranscribe())
        assertFalse(controller.canReply())
        assertFalse(controller.canNameSession())
        assertNull(controller.transcriber())
        assertNull(controller.synthesizer())
        assertNull(controller.assessor())

        controller.updateSettings {
            it.copy(
                hosted = HostedSettings(
                    enabled = true,
                    baseUrl = "https://hosted.voca.test",
                    sessionToken = "tok-live",
                    email = "user@example.com",
                    credits = 100L,
                ),
            )
        }
        assertTrue(controller.canTranscribe())
        assertTrue(controller.canReply())
        assertTrue(controller.canNameSession())
        assertTrue(controller.transcriber() is HostedSpeechTranscriber)
        assertTrue(controller.synthesizer() is HostedSpeechSynthesizer)
        assertTrue(controller.assessor() is HostedSpeechAssessor)
        assertEquals("hosted", controller.asrVendorLabel())
        assertEquals("hosted", controller.llmVendorLabel())
        assertEquals("hosted", controller.ttsVendorLabel())
        assertEquals("multi_female_lisa_v3_uranus_bigtts", controller.ttsVoiceLabel())
        assertEquals("hosted", controller.assessorVendorLabel())

        controller.updateSettings {
            it.copy(hosted = it.hosted.copy(voice = "multi_male_tim_v3_uranus_bigtts"))
        }
        assertEquals("multi_male_tim_v3_uranus_bigtts", controller.ttsVoiceLabel())

        controller.updateSettings { it.copy(hosted = it.hosted.copy(enabled = false)) }
        controller.saveAsr(AsrVendor.Qwen, mapOf("key" to "sk-qwen"))
        controller.saveTts(TtsVendor.Qwen, mapOf("key" to "sk-qwen"))
        controller.saveAssessor(AssessorProvider.Azure, mapOf("key" to "az-k", "region" to "eastasia"))
        controller.saveAnalysis("deepseek", AnalysisCredentials(apiKey = "sk-deep", model = "deepseek-chat"))

        assertNotNull(controller.transcriber())
        assertNotNull(controller.synthesizer())
        assertNotNull(controller.assessor())
        assertEquals("qwen", controller.asrVendorLabel())
        assertEquals("deepseek/deepseek-chat", controller.llmVendorLabel())
        assertEquals("qwen", controller.ttsVendorLabel())
        assertEquals("longanhuan_v3.1", controller.ttsVoiceLabel())
        assertEquals("azure", controller.assessorVendorLabel())

        controller.saveTts(
            vendor = TtsVendor.Doubao,
            values = mapOf("key" to "db-key"),
            voice = "multi_female_stokie_v3_uranus_bigtts",
        )
        assertEquals("doubao", controller.ttsVendorLabel())
        assertEquals("multi_female_stokie_v3_uranus_bigtts", controller.ttsVoiceLabel())
    }

    @Test
    fun `单纯切换对话模型不重拉目录也不会被远端清单覆写`() = runBlocking {
        val controller = newController()

        controller.saveAnalysis("deepseek", AnalysisCredentials(apiKey = "sk-deep"))
        awaitUntil {
            controller.textProviders.value.first { it.id == "deepseek" }.models.isNotEmpty() &&
                controller.settings.value.analysis.of("deepseek").model == "deepseek-chat"
        }
        val callsAfterSave = catalogServer.requestCount.get()

        // 切换到目录外的手动或新发布模型名时，仅变更 model 不应触发目录重拉，也不应被回写覆盖。
        controller.updateSettings {
            it.copy(
                analysis = it.analysis.amend("deepseek") { creds -> creds.copy(model = "deepseek-flash") },
            )
        }
        delay(120L)
        assertEquals(callsAfterSave, catalogServer.requestCount.get())
        assertEquals("deepseek-flash", controller.settings.value.analysis.of("deepseek").model)
        assertEquals("deepseek/deepseek-flash", controller.llmVendorLabel())
    }

    @Test
    fun `checkForUpdates 在未登录托管账号时也可走默认地址检查更新并更新缓存`() = runBlocking {
        val nextCode = BuildConfig.VERSION_CODE + 10
        var statusCode = 200
        val backend = FakeHostedBackend(
            configJson = {
                """{"min_version_code":0,"latest_version_code":$nextCode,"latest_version_name":"9.9.9","update_url":"https://voca.onecat.work/app.apk"}"""
            },
            statusForPath = { statusCode },
        )
        val http = OkHttpClient.Builder().addInterceptor(backend).build()
        val remoteStore = RemoteConfigStore(
            file = File(app.filesDir, RemoteConfigStore.FileName),
            customClient = http,
        )
        val controller = newController(remoteConfigStore = remoteStore)

        // 未启用托管且 baseUrl 为空时，用户手动检查更新仍应走 BuildConfig.VOCA_HOSTED_URL。
        val defaultResult = controller.checkForUpdates()
        assertTrue(defaultResult is UpdateCheckResult.OptionalUpdate)
        val optional = defaultResult as UpdateCheckResult.OptionalUpdate
        assertEquals(nextCode, optional.config.latestVersionCode)
        assertEquals("9.9.9", optional.config.latestVersionName)
        assertEquals(nextCode, controller.remoteConfig.value.latestVersionCode)
        assertEquals(1, backend.requests.size)
        assertTrue(
            backend.requests[0].url.startsWith(
                BuildConfig.VOCA_HOSTED_URL.trim().trimEnd('/') + "/v1/client/config",
            ),
        )

        // 配置自定义地址时优先使用已配置地址，服务端失败时返回 Failed。
        controller.updateSettings { it.copy(hosted = HostedSettings(enabled = false, baseUrl = "https://custom.voca.test/")) }
        statusCode = 500
        val failed = controller.checkForUpdates()
        assertTrue(failed is UpdateCheckResult.Failed)
        assertEquals(2, backend.requests.size)
        assertTrue(backend.requests[1].url.startsWith("https://custom.voca.test/v1/client/config"))
    }

    @Test
    fun `submitFeedback 与 uploadDiagLog 上传日志快照并在结束后清理临时文件`() = runBlocking {
        DiagLog.init(app)
        DiagLog.i("TEST", "diag trace for feedback")
        DiagLog.flushForTest()

        val backend = FakeHostedBackend()
        val http = OkHttpClient.Builder().addInterceptor(backend).build()
        val controller = newController(clientReporter = ClientReporter(client = http))
        controller.updateSettings {
            it.copy(
                hosted = HostedSettings(
                    enabled = false,
                    baseUrl = "https://hosted.voca.test",
                    sessionToken = "tok-fb",
                ),
            )
        }

        val withLog = controller.submitFeedback(app, "语音识别偶尔卡顿", "user@example.com", includeLog = true)
        assertEquals(FeedbackResult.Sent, withLog)
        assertEquals(1, backend.requests.size)
        val first = backend.requests[0]
        assertEquals("/v1/client/feedback", first.path)
        assertEquals("POST", first.method)
        assertEquals("Bearer tok-fb", first.authHeader)
        assertTrue(first.bodyText.contains("语音识别偶尔卡顿"))
        assertTrue(first.bodyText.contains("user@example.com"))
        assertTrue(first.bodyText.contains("name=\"diag_log\"; filename=\"diag.log\""))
        assertTrue(first.bodyText.contains("diag trace for feedback"))
        assertTrue("临时日志快照应在提交后删除", listDiagSnapshots().isEmpty())

        val withoutLog = controller.submitFeedback(app, "界面交互建议", "", includeLog = false)
        assertEquals(FeedbackResult.Sent, withoutLog)
        assertEquals(2, backend.requests.size)
        val second = backend.requests[1]
        assertEquals("/v1/client/feedback", second.path)
        assertTrue(second.bodyText.contains("界面交互建议"))
        assertFalse(second.bodyText.contains("name=\"diag_log\""))

        assertTrue(controller.uploadDiagLog(app))
        assertEquals(3, backend.requests.size)
        val third = backend.requests[2]
        assertEquals("/v1/client/logs", third.path)
        assertEquals("POST", third.method)
        assertEquals("Bearer tok-fb", third.authHeader)
        assertTrue(third.bodyText.contains("name=\"reason\""))
        assertTrue(third.bodyText.contains("settings"))
        assertTrue(third.bodyText.contains("name=\"diag_log\"; filename=\"diag.log\""))
        assertTrue(third.bodyText.contains("diag trace for feedback"))
        assertTrue("独立直传后的临时日志快照应删除", listDiagSnapshots().isEmpty())
    }

    @Test
    fun `syncHostedRuntime 与 maybeFlushTelemetry 仅在托管开启时触发且按 60 秒节流`() = runBlocking {
        Telemetry.init(app)
        File(app.filesDir, CrashGuard.LastCrashFileName).writeText("boom crash report", Charsets.UTF_8)
        Telemetry.recordTiming("asr", 120L, ok = true, vendor = "hosted")

        val backend = FakeHostedBackend()
        val http = OkHttpClient.Builder().addInterceptor(backend).build()
        val remoteStore = RemoteConfigStore(
            file = File(app.filesDir, RemoteConfigStore.FileName),
            customClient = http,
        )
        val reporter = ClientReporter(client = http)
        val clockMs = AtomicLong(10_000L)
        val controller = newController(
            remoteConfigStore = remoteStore,
            clientReporter = reporter,
            nowMs = { clockMs.get() },
        )

        // 未开启托管时即使填了地址也不得产生任何后台外联。
        controller.updateSettings {
            it.copy(hosted = HostedSettings(enabled = false, baseUrl = "https://hosted.voca.test", sessionToken = "tok"))
        }
        controller.syncHostedRuntime(app)
        controller.maybeFlushTelemetry()
        delay(150L)
        assertTrue(backend.requests.isEmpty())
        assertEquals("boom crash report", CrashGuard.readLastCrash(app))
        assertEquals(1, Telemetry.snapshot(10).size)

        // 开启托管后同步依次完成崩溃上报、遥测清空与远端配置刷新。
        controller.updateSettings {
            it.copy(hosted = it.hosted.copy(enabled = true))
        }
        controller.syncHostedRuntime(app)
        awaitUntil {
            backend.requests.size == 3 &&
                CrashGuard.readLastCrash(app) == null &&
                Telemetry.snapshot(10).isEmpty() &&
                controller.remoteConfig.value.latestVersionName == "9.9.9"
        }
        assertEquals(
            listOf("/v1/client/crash", "/v1/client/events", "/v1/client/config"),
            backend.requests.map { it.path },
        )

        // 验证 60 秒遥测节流：首次立即发，30 秒内跳过，满 60 秒后放行。
        backend.requests.clear()
        Telemetry.recordTiming("llm", 210L, ok = true, vendor = "hosted")
        controller.maybeFlushTelemetry()
        awaitUntil { backend.requests.size == 1 && Telemetry.snapshot(10).isEmpty() }
        assertEquals("/v1/client/events", backend.requests[0].path)

        clockMs.set(40_000L)
        Telemetry.recordTiming("assess", 150L, ok = true, vendor = "hosted")
        controller.maybeFlushTelemetry()
        delay(150L)
        assertEquals(1, backend.requests.size)
        assertEquals(1, Telemetry.snapshot(10).size)

        clockMs.set(70_000L)
        controller.maybeFlushTelemetry()
        awaitUntil { backend.requests.size == 2 && Telemetry.snapshot(10).isEmpty() }
        assertEquals("/v1/client/events", backend.requests[1].path)
    }

    @Test
    fun `自带密钥单家直连原生引擎，多供应商自动装配回退链路且托管模式不包回退`() = runBlocking {
        val controller = newController()

        // 单家 ASR / TTS / Text 分别直出对应原生实现，不额外包裹 Fallback。
        controller.saveAsr(AsrVendor.Qwen, mapOf("key" to "sk-qwen"))
        controller.saveTts(TtsVendor.Qwen, mapOf("key" to "sk-qwen"))
        controller.saveAnalysis("openai", AnalysisCredentials(apiKey = "sk-oa", model = "gpt-4o"))
        assertFalse(controller.transcriber() is FallbackSpeechTranscriber)
        assertFalse(controller.synthesizer() is FallbackSpeechSynthesizer)
        assertTrue(controller.analyzer() is OpenAiResponsesEngine)

        // 切单家 Gemini 时按原生协议走 GeminiNativeEngine。
        controller.clearAnalysis("openai")
        controller.saveAnalysis("gemini", AnalysisCredentials(apiKey = "AIza-1", model = "gemini-3.8-flash"))
        assertTrue(controller.analyzer() is GeminiNativeEngine)

        // 再配第二家 ASR / TTS / Text 后自动装配成多供应商回退适配器。
        controller.saveAsr(AsrVendor.Doubao, mapOf("key" to "db-asr"))
        controller.saveTts(TtsVendor.Doubao, mapOf("key" to "db-tts"))
        controller.saveAnalysis("deepseek", AnalysisCredentials(apiKey = "sk-deep", model = "deepseek-chat"))
        assertTrue(controller.transcriber() is FallbackSpeechTranscriber)
        assertTrue(controller.synthesizer() is FallbackSpeechSynthesizer)
        assertTrue(controller.analyzer() is FallbackTurnAnalyzer)

        // 开启托管模式后忽略本地多供应商回退，直连托管网关适配器。
        controller.updateSettings {
            it.copy(
                hosted = HostedSettings(
                    enabled = true,
                    baseUrl = "https://hosted.voca.test",
                    sessionToken = "tok-hosted",
                    email = "u@example.com",
                    credits = 50L,
                ),
            )
        }
        assertTrue(controller.transcriber() is HostedSpeechTranscriber)
        assertTrue(controller.synthesizer() is HostedSpeechSynthesizer)
        assertTrue(controller.analyzer() is OpenAiCompatibleEngine)
    }

    @Test
    fun `probeGroup 防止重叠探测、按四组回传耗时或错误并在结束后复位探测态`() = runBlocking {
        // 未配置时走真实 ProviderProbe 返回对应分组的引导提示。
        val unconfigured = newController()
        unconfigured.probeGroup(ProviderGroup.Asr)
        awaitUntil { unconfigured.probingGroup.value == null && notices.size == 1 }
        assertEquals("请先配置语音识别", notices[0])

        unconfigured.probeGroup(ProviderGroup.Text)
        awaitUntil { unconfigured.probingGroup.value == null && notices.size == 2 }
        assertEquals("请先配置对话模型", notices[1])

        unconfigured.probeGroup(ProviderGroup.Tts)
        awaitUntil { unconfigured.probingGroup.value == null && notices.size == 3 }
        assertEquals("请先配置语音合成", notices[2])

        unconfigured.probeGroup(ProviderGroup.Assessor)
        awaitUntil { unconfigured.probingGroup.value == null && notices.size == 4 }
        assertEquals("请先选择发音评测", notices[3])

        // 在途探测期间第二次触发不同分组必须被忽略，结束后正确复位并展示耗时/失败提示。
        notices.clear()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<ProbeResult>()
        val probedGroups = CopyOnWriteArrayList<ProviderGroup>()
        val controller = newController(
            probeRunner = { group, _ ->
                probedGroups.add(group)
                if (probedGroups.size == 1) {
                    started.complete(Unit)
                    gate.await()
                } else {
                    ProbeResult.Failed("apikey 无效，请在设置中检查")
                }
            },
        )

        controller.probeGroup(ProviderGroup.Text)
        started.await()
        assertEquals(ProviderGroup.Text, controller.probingGroup.value)

        // 重叠触发应被拦截。
        controller.probeGroup(ProviderGroup.Asr)
        assertEquals(ProviderGroup.Text, controller.probingGroup.value)
        assertEquals(listOf(ProviderGroup.Text), probedGroups.toList())

        gate.complete(ProbeResult.Ok(latencyMs = 148L))
        awaitUntil { controller.probingGroup.value == null && notices.size == 1 }
        assertEquals("连接正常 · 148ms", notices[0])

        controller.probeGroup(ProviderGroup.Tts)
        awaitUntil { controller.probingGroup.value == null && notices.size == 2 }
        assertEquals("apikey 无效，请在设置中检查", notices[1])
        assertEquals(listOf(ProviderGroup.Text, ProviderGroup.Tts), probedGroups.toList())
    }

    private fun newController(
        remoteConfigStore: RemoteConfigStore? = null,
        clientReporter: ClientReporter? = null,
        nowMs: () -> Long = System::currentTimeMillis,
        memoryRewrite: (suspend (current: String, material: String) -> String?)? = null,
        probeRunner: (suspend (ProviderGroup, AppSettings) -> ProbeResult)? = null,
    ): SettingsController = SettingsController(
        scope = scope,
        settingsStore = settingsStore,
        catalogs = catalogStore,
        store = sessionStore,
        showNotice = { notices.add(it) },
        remoteConfigStore = remoteConfigStore,
        clientReporter = clientReporter,
        nowMs = nowMs,
        memoryRewrite = memoryRewrite,
        probeRunner = probeRunner,
    )

    private fun listDiagSnapshots(): List<File> =
        app.cacheDir.listFiles { _, name -> name.startsWith("voca-diag-") && name.endsWith(".log") }?.toList().orEmpty()

    private fun deleteDiagSnapshots() {
        listDiagSnapshots().forEach { it.delete() }
    }

    private fun line(controller: SettingsController, group: ProviderGroup, key: String) =
        controller.providers.value.first { it.group == group && it.key == key }

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, condition: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("condition not met within ${timeoutMs}ms")
            }
            delay(10L)
        }
    }
}

private class FakeCatalogServer : Interceptor {
    val requestCount = AtomicInteger(0)

    override fun intercept(chain: Interceptor.Chain): Response {
        requestCount.incrementAndGet()
        val request = chain.request()
        val isDirectory = request.url.toString() == ModelCatalogFetcher.DirectoryUrl
        val payload = if (isDirectory) DIRECTORY_JSON else MODELS_JSON
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(payload.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private companion object {
        const val MODELS_JSON = """{"object": "list", "data": [
            {"id": "deepseek-coder"},
            {"id": "deepseek-chat"},
            {"id": "deepseek-v3"}]}"""

        const val DIRECTORY_JSON = """{
            "deepseek": {"id": "deepseek", "models": {
                "deepseek-chat": {"release_date": "2025-03-24", "limit": {"context": 128000}},
                "deepseek-coder": {"release_date": "2024-06-14", "limit": {"context": 128000}},
                "deepseek-v3": {"release_date": "2024-12-26", "limit": {"context": 128000}}}}}"""
    }
}

private data class RecordedRequest(
    val method: String,
    val url: String,
    val path: String,
    val authHeader: String?,
    val bodyText: String,
)

private class FakeHostedBackend(
    private val configJson: () -> String = { DEFAULT_CONFIG_JSON },
    private val statusForPath: (String) -> Int = { 200 },
) : Interceptor {
    val requests = CopyOnWriteArrayList<RecordedRequest>()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val bodyText = request.body?.let { body ->
            Buffer().also { body.writeTo(it) }.readUtf8()
        }.orEmpty()
        val path = request.url.encodedPath
        requests.add(
            RecordedRequest(
                method = request.method,
                url = request.url.toString(),
                path = path,
                authHeader = request.header("Authorization"),
                bodyText = bodyText,
            ),
        )
        val code = statusForPath(path)
        val payload = if (path == "/v1/client/config") configJson() else """{"ok":true}"""
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(payload.toResponseBody("application/json".toMediaType()))
            .build()
    }

    companion object {
        const val DEFAULT_CONFIG_JSON =
            """{"min_version_code":0,"latest_version_code":999,"latest_version_name":"9.9.9","update_url":"https://voca.onecat.work/app.apk"}"""
    }
}
