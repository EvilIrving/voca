package com.voca.speaker.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.voca.speaker.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 进程级崩溃与历史异常退出留痕：
 * 幂等挂接默认未捕获异常处理器，同步把脱敏后的栈与版本落进本机文件后再交回原处理器，
 * 不吞掉崩溃；Android 11 以上补读系统历史退出记录并用水位线去重。
 */
object CrashGuard {

    internal const val LastCrashFileName = "last_crash.txt"
    internal const val LastExitTsFileName = "last_exit_ts.txt"
    private const val MaxExitReasons = 10
    private const val MaxStackLines = 80
    private const val MaxReportChars = 16 * 1024
    private const val Tag = "CrashGuard"

    private val TimeFormat: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    private val installed = AtomicBoolean(false)

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Volatile
    private var guardHandler: GuardHandler? = null

    internal data class ExitRecord(
        val reason: Int,
        val timestamp: Long,
        val status: Int,
        val description: String?,
    )

    fun install(context: Context) {
        val appContext = context.applicationContext ?: context
        val filesDir = appContext.filesDir
        if (!installed.compareAndSet(false, true)) return

        val existing = Thread.getDefaultUncaughtExceptionHandler()
        if (existing is GuardHandler) {
            guardHandler = existing
        } else {
            previousHandler = existing
            val handler = GuardHandler(filesDir, existing)
            guardHandler = handler
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { recordHistoricalExitReasons(appContext, filesDir) }
        }
    }

    fun readLastCrash(context: Context): String? = readLastCrashFromDir(filesDirOf(context))

    fun clearLastCrash(context: Context) = clearLastCrashInDir(filesDirOf(context))

    internal fun readLastCrashFromDir(filesDir: File): String? = runCatching {
        val file = File(filesDir, LastCrashFileName)
        if (!file.isFile) return null
        file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
    }.getOrNull()

    internal fun clearLastCrashInDir(filesDir: File) {
        runCatching {
            val file = File(filesDir, LastCrashFileName)
            if (file.exists()) file.delete()
        }
    }

    internal fun formatCrashReport(
        threadName: String,
        throwable: Throwable,
        timestamp: String = LocalDateTime.now().format(TimeFormat),
        versionName: String = BuildConfig.VERSION_NAME,
        versionCode: Int = BuildConfig.VERSION_CODE,
    ): String {
        val safeThread = DiagLog.sanitizeSecrets(threadName)
        val rawTrace = StringWriter().use { sw ->
            PrintWriter(sw).use { pw -> throwable.printStackTrace(pw) }
            sw.toString()
        }
        val lines = rawTrace.lineSequence().take(MaxStackLines + 1).toList()
        val sanitizedTrace = buildString {
            val limit = minOf(lines.size, MaxStackLines)
            for (index in 0 until limit) {
                if (index > 0) append('\n')
                append(DiagLog.sanitizeSecrets(lines[index]))
            }
            if (lines.size > MaxStackLines) {
                append("\n... truncated")
            }
        }
        val report = buildString {
            append("time=").append(timestamp).append('\n')
            append("version=").append(versionName).append(" (").append(versionCode).append(")\n")
            append("thread=").append(safeThread).append('\n')
            append(sanitizedTrace).append('\n')
        }
        return if (report.length <= MaxReportChars) report else report.take(MaxReportChars - 1) + "…"
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun recordHistoricalExitReasons(context: Context, filesDir: File) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, MaxExitReasons)
        if (reasons.isEmpty()) return
        val records = reasons.map { info ->
            ExitRecord(
                reason = info.reason,
                timestamp = info.timestamp,
                status = info.status,
                description = info.description,
            )
        }
        processExitRecords(filesDir, records)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    internal fun processExitRecords(filesDir: File, records: List<ExitRecord>): Int {
        if (records.isEmpty()) return 0
        val watermark = readExitWatermark(filesDir)
        val relevant = records
            .filter { it.timestamp > watermark && exitReasonName(it.reason) != null }
            .sortedBy { it.timestamp }
        if (relevant.isEmpty()) return 0

        var maxTs = watermark
        for (record in relevant) {
            val reasonName = exitReasonName(record.reason) ?: continue
            val cleanDesc = record.description?.let { DiagLog.sanitizeSecrets(it) }
            DiagLog.w(
                Tag,
                "previous_exit",
                mapOf(
                    "reason" to reasonName,
                    "status" to record.status,
                    "ts" to record.timestamp,
                    "desc" to cleanDesc,
                ),
            )
            Telemetry.record(
                "process_exit",
                "reason" to reasonName,
                "status" to record.status,
                "ts" to record.timestamp,
                "desc" to cleanDesc,
            )
            if (record.timestamp > maxTs) maxTs = record.timestamp
        }
        if (maxTs > watermark) {
            writeExitWatermark(filesDir, maxTs)
        }
        return relevant.size
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun exitReasonName(reason: Int): String? = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        else -> null
    }

    private fun readExitWatermark(filesDir: File): Long = runCatching {
        val file = File(filesDir, LastExitTsFileName)
        if (!file.isFile) return 0L
        file.readText(Charsets.UTF_8).trim().toLongOrNull() ?: 0L
    }.getOrDefault(0L)

    private fun writeExitWatermark(filesDir: File, timestamp: Long) {
        runCatching {
            if (!filesDir.exists()) filesDir.mkdirs()
            val file = File(filesDir, LastExitTsFileName)
            FileOutputStream(file, false).use { out ->
                out.write(timestamp.toString().toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
    }

    private fun writeCrashSync(filesDir: File, report: String) {
        runCatching {
            if (!filesDir.exists()) filesDir.mkdirs()
            val file = File(filesDir, LastCrashFileName)
            FileOutputStream(file, false).use { out ->
                out.write(report.toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
    }

    private fun filesDirOf(context: Context): File = (context.applicationContext ?: context).filesDir

    internal fun resetForTest() {
        val wasInstalled = installed.getAndSet(false)
        val prev = previousHandler
        val ours = guardHandler
        previousHandler = null
        guardHandler = null
        if (wasInstalled && Thread.getDefaultUncaughtExceptionHandler() === ours) {
            Thread.setDefaultUncaughtExceptionHandler(prev)
        }
    }

    private class GuardHandler(
        private val filesDir: File,
        private val delegate: Thread.UncaughtExceptionHandler?,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            try {
                val report = formatCrashReport(thread.name, throwable)
                writeCrashSync(filesDir, report)
                DiagLog.e(
                    Tag,
                    "uncaught",
                    mapOf(
                        "thread" to thread.name,
                        "version" to BuildConfig.VERSION_NAME,
                        "code" to BuildConfig.VERSION_CODE,
                    ),
                    throwable,
                )
                DiagLog.flushBestEffort()
            } catch (_: Throwable) {
                // 崩溃捕获路径自身失败时绝不能吞掉原始异常或阻断系统默认处理。
            } finally {
                delegate?.uncaughtException(thread, throwable)
            }
        }
    }
}
