package com.voca.speaker

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.ContextWrapper
import android.net.ConnectivityManager
import com.voca.speaker.audio.VoiceRecorder
import com.voca.speaker.data.CrashGuard
import com.voca.speaker.data.DiagLevel
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.DiagSink
import com.voca.speaker.data.Telemetry
import com.voca.speaker.data.db.VocaDb
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows

/**
 * 进程级单一依赖图与 VocaApp 生命周期：幂等初始化、并发安全、惰性单实例、
 * 切换 ApplicationContext 释放网络监听、内存裁剪分发以及冷启动孤儿录音清理。
 */
@RunWith(RobolectricTestRunner::class)
class AppGraphTest {

    private lateinit var app: Application
    private var originalDefaultHandler: Thread.UncaughtExceptionHandler? = null

    @Before
    fun setUp() {
        originalDefaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        AppGraph.resetForTest()
        VocaDb.resetForTest()
        CrashGuard.resetForTest()
        DiagLog.resetForTest()
        Telemetry.resetForTest()
        app = RuntimeEnvironment.getApplication()
    }

    @After
    fun tearDown() {
        AppGraph.resetForTest()
        VocaDb.resetForTest()
        CrashGuard.resetForTest()
        Thread.setDefaultUncaughtExceptionHandler(originalDefaultHandler)
        DiagLog.resetForTest()
        Telemetry.resetForTest()
    }

    @Test
    fun `get 在未显式 init 时自动初始化且按 applicationContext 幂等复用`() {
        val autoCreated = AppGraph.get(app)
        AppGraph.init(app)
        val afterInit = AppGraph.get(app)
        val fromWrapped = AppGraph.get(ContextWrapper(app))

        assertSame(autoCreated, afterInit)
        assertSame(autoCreated, fromWrapped)

        AppGraph.resetForTest()
        val recreated = AppGraph.get(app)
        assertNotSame(autoCreated, recreated)
    }

    @Test
    fun `多线程并发调用 get 只构造一个 AppContainer 实例`() {
        val threads = 8
        val gate = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val instances = CopyOnWriteArrayList<AppContainer>()

        repeat(threads) {
            Thread {
                try {
                    gate.await(5, TimeUnit.SECONDS)
                    instances.add(AppGraph.get(ContextWrapper(app)))
                } finally {
                    done.countDown()
                }
            }.start()
        }

        gate.countDown()
        assertTrue("并发线程未在超时内完成", done.await(5, TimeUnit.SECONDS))
        assertEquals(threads, instances.size)
        val expected = instances.first()
        instances.forEach { actual -> assertSame(expected, actual) }
    }

    @Test
    fun `容器按需提供惰性单例并支持注入自定义调度器`() {
        val container = AppGraph.get(app)

        assertSame(DefaultDispatcherProvider, container.dispatchers)
        assertSame(Dispatchers.IO, container.dispatchers.io)
        assertSame(Dispatchers.Default, container.dispatchers.default)
        assertSame(Dispatchers.Main, container.dispatchers.main)

        assertSame(VocaDb.open(app), container.db)
        assertSame(container.db, container.db)
        assertSame(container.sessionStore, container.sessionStore)
        assertSame(container.modelCatalogStore, container.modelCatalogStore)
        assertSame(container.turnAudioStore, container.turnAudioStore)
        assertSame(container.hostedClient, container.hostedClient)
        assertSame(container.networkMonitor, container.networkMonitor)
        assertSame(container.remoteConfigStore, container.remoteConfigStore)

        val customDispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }
        val isolated = AppContainer(app, customDispatchers)
        assertSame(customDispatchers, isolated.dispatchers)
        assertSame(Dispatchers.Unconfined, isolated.dispatchers.io)
    }

    @Test
    fun `切换 applicationContext 时释放旧容器的网络回调并重建新容器`() {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val shadowCm = Shadows.shadowOf(cm)
        val baseline = shadowCm.networkCallbacks.size

        val firstCtx = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
        }
        val secondCtx = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
        }

        val first = AppGraph.get(firstCtx)
        assertEquals("惰性初始化前不应提前注册网络回调", baseline, shadowCm.networkCallbacks.size)

        assertNotNull(first.networkMonitor)
        assertEquals(baseline + 1, shadowCm.networkCallbacks.size)

        val second = AppGraph.get(secondCtx)
        assertNotSame(first, second)
        assertEquals("切换上下文后旧容器的 NetworkMonitor 应已注销", baseline, shadowCm.networkCallbacks.size)
    }

    @Test
    fun `onTrimMemory 记录告警日志、隔离异常回调并支持反注册`() {
        val diagWarnings = mutableListOf<String>()
        DiagLog.addSink(
            DiagSink { level, tag, line ->
                if (level == DiagLevel.WARN && tag == "AppGraph") {
                    diagWarnings.add(line)
                }
            },
        )

        val receivedA = mutableListOf<Int>()
        val receivedB = mutableListOf<Int>()
        val unregisterA = AppGraph.registerTrimCallback { level -> receivedA += level }
        AppGraph.registerTrimCallback { throw IllegalStateException("listener failed") }
        val callbackB: (Int) -> Unit = { level -> receivedB += level }
        AppGraph.registerTrimCallback(callbackB)

        AppGraph.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

        assertEquals(listOf(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN), receivedA)
        assertEquals(listOf(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN), receivedB)
        assertTrue(
            "应写入包含 level 的 WARN 日志",
            diagWarnings.any { it.contains("trim_memory") && it.contains("level=${ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN}") },
        )

        unregisterA()
        AppGraph.unregisterTrimCallback(callbackB)
        AppGraph.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

        assertEquals("反注册后不应继续收到回调", 1, receivedA.size)
        assertEquals("反注册后不应继续收到回调", 1, receivedB.size)
    }

    @Test
    fun `VocaApp 生命周期转发内存裁剪并在冷启动清理孤儿 ogg 缓存`() {
        assertTrue("测试应用应使用 VocaApp", app is VocaApp)
        val vocaApp = app as VocaApp

        val trimmed = mutableListOf<Int>()
        AppGraph.registerTrimCallback { level -> trimmed += level }
        vocaApp.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(listOf(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN), trimmed)

        val voiceDir = File(vocaApp.cacheDir, VoiceRecorder.Directory).apply { mkdirs() }
        val orphan = File(voiceDir, "crash-leftover.ogg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val unrelated = File(voiceDir, "keep.txt").apply { writeText("keep") }

        vocaApp.onCreate()

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (orphan.exists() && System.nanoTime() < deadline) {
            Thread.sleep(15L)
        }
        assertFalse("冷启动后台线程应清理残留的孤儿 .ogg 文件", orphan.exists())
        assertTrue("非 .ogg 文件不应被误删", unrelated.exists())
        unrelated.delete()
    }
}
