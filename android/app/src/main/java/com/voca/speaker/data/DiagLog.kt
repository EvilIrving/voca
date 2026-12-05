package com.voca.speaker.data

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 本机滚动诊断日志：部分厂商系统会过滤三方应用的 logcat 告警，将诊断记录写入应用私有目录，
 * 以便通过 run-as 直接查看 ASR、LLM、TTS、评测与播放时序。
 */
object DiagLog {

    internal const val DefaultMaxBytes: Long = 256L * 1024L
    internal const val LogFileName = "diag.log"
    internal const val PrevLogFileName = "diag.prev.log"
    private const val MaxLineChars = 400

    private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "voca-diag-log").apply { isDaemon = true }
    }

    @Volatile
    private var logDir: File? = null

    @Volatile
    private var maxBytesLimit: Long = DefaultMaxBytes

    fun init(context: Context) {
        initDir(context.filesDir)
    }

    internal fun initDir(dir: File, maxBytes: Long = DefaultMaxBytes) {
        logDir = dir
        maxBytesLimit = maxBytes.coerceAtLeast(1L)
    }

    fun log(tag: String, message: String) {
        val cleanTag = sanitize(tag)
        val line = formatLine(cleanTag, message)
        runCatching { Log.i("Voca/$cleanTag", line) }
        val dir = logDir ?: return
        val limit = maxBytesLimit
        runCatching {
            executor.execute {
                writeLine(dir, limit, line)
            }
        }
    }

    internal fun flushForTest() {
        executor.submit {}.get()
    }

    private fun formatLine(cleanTag: String, message: String): String {
        val stamp = LocalTime.now().format(timeFormat)
        val raw = "$stamp [$cleanTag] ${sanitize(message)}"
        return if (raw.length <= MaxLineChars) raw else raw.take(MaxLineChars - 1) + "…"
    }

    private fun sanitize(value: String): String {
        if (value.indexOf('\n') < 0 && value.indexOf('\r') < 0) return value
        val out = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            if (ch == '\r') {
                out.append(' ')
                if (index + 1 < value.length && value[index + 1] == '\n') index += 1
            } else if (ch == '\n') {
                out.append(' ')
            } else {
                out.append(ch)
            }
            index += 1
        }
        return out.toString()
    }

    private fun writeLine(dir: File, limit: Long, line: String) {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val logFile = File(dir, LogFileName)
            val prevFile = File(dir, PrevLogFileName)
            val payload = (line + "\n").toByteArray(Charsets.UTF_8)
            if (logFile.exists() && logFile.length() > 0L &&
                (logFile.length() >= limit || logFile.length() + payload.size > limit)
            ) {
                if (prevFile.exists()) prevFile.delete()
                if (!logFile.renameTo(prevFile)) {
                    logFile.copyTo(prevFile, overwrite = true)
                    logFile.delete()
                }
            }
            FileOutputStream(logFile, true).use { stream ->
                stream.write(payload)
            }
        }
    }
}
