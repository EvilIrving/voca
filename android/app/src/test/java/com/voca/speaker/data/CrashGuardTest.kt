package com.voca.speaker.data

import android.app.Application
import android.app.ApplicationExitInfo
import com.voca.speaker.BuildConfig
import java.io.File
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
 * 崩溃守护的幂等安装、同步落盘脱敏、原处理器委派与 Android 11+ 历史退出原因去重。
 */
@RunWith(RobolectricTestRunner::class)
class CrashGuardTest {

    private lateinit var app: Application
    private var originalDefaultHandler: Thread.UncaughtExceptionHandler? = null

    @Before
    fun setUp() {
        originalDefaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        CrashGuard.resetForTest()
        DiagLog.resetForTest()
        Telemetry.resetForTest()

        app = RuntimeEnvironment.getApplication()
        DiagLog.init(app)
        Telemetry.init(app)
        CrashGuard.clearLastCrash(app)
    }

    @After
    fun tearDown() {
        CrashGuard.resetForTest()
        Thread.setDefaultUncaughtExceptionHandler(originalDefaultHandler)
        DiagLog.resetForTest()
        Telemetry.resetForTest()
    }

    @Test
    fun `幂等安装捕获未处理异常并脱敏落盘后委派原默认处理器`() {
        val delegated = mutableListOf<Pair<Thread, Throwable>>()
        val previous = Thread.UncaughtExceptionHandler { thread, throwable ->
            delegated.add(thread to throwable)
        }
        Thread.setDefaultUncaughtExceptionHandler(previous)

        CrashGuard.install(app)
        val firstInstalled = Thread.getDefaultUncaughtExceptionHandler()
        CrashGuard.install(app)
        val secondInstalled = Thread.getDefaultUncaughtExceptionHandler()

        assertNotNull(firstInstalled)
        assertSame("重复 install 不能二次包裹处理器", firstInstalled, secondInstalled)

        val diagLines = mutableListOf<Pair<DiagLevel, String>>()
        val sink = DiagSink { level, _, line -> diagLines.add(level to line) }
        DiagLog.addSink(sink)

        val boom = IllegalStateException(
            "fatal auth=Bearer sk-secret123456 user=alice@example.com",
        )
        firstInstalled!!.uncaughtException(Thread.currentThread(), boom)

        assertEquals("必须把崩溃交给原默认处理器，不能吞掉", 1, delegated.size)
        assertSame(boom, delegated.single().second)

        val crashReport = CrashGuard.readLastCrash(app)
        assertNotNull("崩溃报告应同步写入 last_crash.txt", crashReport)
        assertTrue(crashReport!!.contains("thread=${Thread.currentThread().name}"))
        assertTrue(crashReport.contains("version=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"))
        assertTrue(crashReport.contains("IllegalStateException"))
        assertTrue(crashReport.contains("CrashGuardTest"))
        assertTrue(crashReport.contains("Bearer ***"))
        assertTrue(crashReport.contains("a***@example.com"))
        assertFalse(crashReport.contains("sk-secret123456"))
        assertFalse(crashReport.contains("alice@example.com"))

        assertTrue(
            "DiagLog 应收到 ERROR 级崩溃记录",
            diagLines.any { (level, line) -> level == DiagLevel.ERROR && line.contains("[CrashGuard] uncaught") },
        )

        CrashGuard.clearLastCrash(app)
        assertNull("清理后不应再读到旧崩溃报告", CrashGuard.readLastCrash(app))
    }

    @Test
    fun `历史退出原因过滤无关退出并按持久化水位线去重`() {
        val diagWarnings = mutableListOf<String>()
        DiagLog.addSink { level, tag, line ->
            if (level == DiagLevel.WARN && tag == "CrashGuard") diagWarnings.add(line)
        }

        val initialBatch = listOf(
            CrashGuard.ExitRecord(ApplicationExitInfo.REASON_EXIT_SELF, 1000L, 0, "normal exit"),
            CrashGuard.ExitRecord(ApplicationExitInfo.REASON_ANR, 2000L, 0, "input timeout token=secret999"),
            CrashGuard.ExitRecord(ApplicationExitInfo.REASON_LOW_MEMORY, 1500L, 9, "lmk kill"),
            CrashGuard.ExitRecord(ApplicationExitInfo.REASON_CRASH_NATIVE, 2500L, 11, "SIGSEGV"),
            CrashGuard.ExitRecord(ApplicationExitInfo.REASON_CRASH, 3000L, 1, "uncaught"),
        )

        val recordedFirst = CrashGuard.processExitRecords(app.filesDir, initialBatch)
        assertEquals(4, recordedFirst)
        assertEquals(4, diagWarnings.size)

        val events = Telemetry.snapshot(10)
        assertEquals(
            listOf("LOW_MEMORY", "ANR", "CRASH_NATIVE", "CRASH"),
            events.map { it.attrs["reason"] },
        )
        val anrEvent = events.first { it.attrs["reason"] == "ANR" }
        assertTrue(anrEvent.attrs["desc"]!!.contains("token=***"))
        assertFalse(anrEvent.attrs["desc"]!!.contains("secret999"))

        val watermarkFile = File(app.filesDir, CrashGuard.LastExitTsFileName)
        assertEquals("3000", watermarkFile.readText().trim())

        val secondBatch = initialBatch + CrashGuard.ExitRecord(
            ApplicationExitInfo.REASON_ANR,
            4000L,
            0,
            "second anr",
        )
        val recordedSecond = CrashGuard.processExitRecords(app.filesDir, secondBatch)
        assertEquals("已记录过的水位线以内记录不应重复上报", 1, recordedSecond)
        assertEquals("4000", watermarkFile.readText().trim())
        assertEquals(5, Telemetry.snapshot(10).size)
    }
}
