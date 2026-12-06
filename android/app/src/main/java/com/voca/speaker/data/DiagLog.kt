package com.voca.speaker.data

import android.content.Context
import android.util.Log
import com.voca.speaker.BuildConfig
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionHandler
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

enum class DiagLevel(val code: Char) {
    DEBUG('D'),
    INFO('I'),
    WARN('W'),
    ERROR('E'),
}

fun interface DiagSink {
    fun write(level: DiagLevel, tag: String, line: String)
}

/**
 * 本机滚动诊断日志：部分厂商系统会过滤三方应用的 logcat 告警，
 * 统一在入池前做脱敏与单行裁剪，再通过有界异步队列落盘到应用私有目录。
 */
object DiagLog {

    internal const val DefaultMaxBytes: Long = 256L * 1024L
    internal const val DefaultReadRecentBytes: Int = 64 * 1024
    internal const val LogFileName = "diag.log"
    internal const val PrevLogFileName = "diag.prev.log"
    internal const val QueueCapacity = 1024
    internal const val MaxLineChars = 400
    private const val FileBufferBytes = 4096
    private const val WorkerThreadName = "voca-diag-log"

    private val TimeFormat: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    private val ExportTimeFormat: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.US)

    // 先匹配 JSON 键值、再匹配请求头与查询参数、再兜底 Bearer/API Key 前缀与邮箱，保证各种载体都能脱敏且幂等。
    private val JsonSecretPattern = Regex(
        """(?i)([\\]?"(?:x[-_]?api[-_]?key|api[-_]?key|api[-_]?secret|secret(?:[-_]?key|[-_]?id)?|(?:access[-_]?|refresh[-_]?|id[-_]?)?token|password|authorization)[\\]?"\s*:\s*[\\]?")(?:(Bearer\s+)[^"\\]*|[^"\\]*)([\\]?")""",
    )

    private val HeaderOrParamSecretPattern = Regex(
        """(?i)(?<![A-Za-z0-9_-])((?:x[-_]?api[-_]?key|api[-_]?key|api[-_]?secret|secret(?:[-_]?key|[-_]?id)?|(?:access[-_]?|refresh[-_]?|id[-_]?)?token|password|authorization)\s*[:=]\s*)(?:("(Bearer\s+)?[^"]*")|('(Bearer\s+)?[^']*')|(Bearer\s+)[^\s&;,#\]\}\)"']+|Basic\s+[^\s&;,#\]\}\)"']+|[^\s&;,#\]\}\)"']+)""",
    )

    private val BearerPattern = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+""")

    private val ApiKeyPrefixPattern = Regex("""(?<![A-Za-z0-9_-])(?:sk-|AIza|AKID)[A-Za-z0-9_-]{6,}""")

    private val EmailPattern = Regex(
        """(?<![A-Za-z0-9._%+-])([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*(@[A-Za-z0-9.-]+\.[A-Za-z]{2,})""",
    )

    private val SensitiveKeyPattern = Regex(
        """(?i)^(?:x[-_]?api[-_]?key|api[-_]?key|api[-_]?secret|secret(?:[-_]?key|[-_]?id)?|(?:access[-_]?|refresh[-_]?|id[-_]?)?token|password|authorization)$""",
    )

    internal class LogcatSink(
        private val debugEnabled: () -> Boolean = { BuildConfig.DEBUG },
        private val emit: (DiagLevel, String, String) -> Unit = ::writeAndroidLog,
    ) : DiagSink {
        override fun write(level: DiagLevel, tag: String, line: String) {
            // Release 包屏蔽 DEBUG 级 logcat，避免高频调试信息外泄或拖慢系统日志缓冲。
            if (level == DiagLevel.DEBUG && !debugEnabled()) return
            runCatching { emit(level, "Voca/$tag", line) }
        }
    }

    private val defaultLogcatSink = LogcatSink()
    private val sinks = CopyOnWriteArrayList<DiagSink>().apply { add(defaultLogcatSink) }

    private val droppedCount = AtomicLong(0L)
    private val workQueue = ArrayBlockingQueue<Runnable>(QueueCapacity)

    // 有界队列满时丢弃最旧任务而不阻塞调用方，防止日志风暴拖垮主线程或堆溢出。
    private val dropOldestPolicy = RejectedExecutionHandler { task, pool ->
        if (pool.isShutdown) return@RejectedExecutionHandler
        droppedCount.incrementAndGet()
        pool.queue.poll()
        pool.queue.offer(task)
    }

    private val executor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        workQueue,
        { runnable -> Thread(runnable, WorkerThreadName).apply { isDaemon = true } },
        dropOldestPolicy,
    )

    private val fileLock = Any()
    private var writerDir: File? = null
    private var bufferedOut: BufferedOutputStream? = null
    private var currentBytes: Long = 0L

    @Volatile
    private var logDir: File? = null

    @Volatile
    private var maxBytesLimit: Long = DefaultMaxBytes

    fun init(context: Context) {
        val dir = (context.applicationContext ?: context).filesDir
        initDir(dir)
    }

    internal fun initDir(dir: File, maxBytes: Long = DefaultMaxBytes) {
        logDir = dir
        maxBytesLimit = maxBytes.coerceAtLeast(1L)
    }

    fun addSink(sink: DiagSink) {
        if (!sinks.contains(sink)) sinks.add(sink)
    }

    fun removeSink(sink: DiagSink) {
        sinks.remove(sink)
    }

    fun log(tag: String, message: String) {
        i(tag, message)
    }

    fun d(
        tag: String,
        message: String,
        fields: Map<String, Any?> = emptyMap(),
        error: Throwable? = null,
    ) = record(DiagLevel.DEBUG, tag, message, fields, error)

    fun i(
        tag: String,
        message: String,
        fields: Map<String, Any?> = emptyMap(),
        error: Throwable? = null,
    ) = record(DiagLevel.INFO, tag, message, fields, error)

    fun w(
        tag: String,
        message: String,
        fields: Map<String, Any?> = emptyMap(),
        error: Throwable? = null,
    ) = record(DiagLevel.WARN, tag, message, fields, error)

    fun e(
        tag: String,
        message: String,
        fields: Map<String, Any?> = emptyMap(),
        error: Throwable? = null,
    ) = record(DiagLevel.ERROR, tag, message, fields, error)

    fun formatFields(vararg pairs: Pair<String, Any?>): String {
        if (pairs.isEmpty()) return ""
        val out = StringBuilder()
        for ((rawKey, rawValue) in pairs) {
            appendField(out, rawKey, rawValue)
        }
        return out.toString()
    }

    fun sanitizeSecrets(raw: String): String = redact(raw, MaxLineChars)

    internal fun isSensitiveKey(key: String): Boolean = SensitiveKeyPattern.matches(key.trim())

    internal fun sanitizeFieldValue(key: String, rawValue: String): String {
        if (isSensitiveKey(key)) {
            val trimmed = flattenWhitespace(rawValue).trim()
            return if (trimmed.startsWith("Bearer ", ignoreCase = true)) "Bearer ***" else "***"
        }
        return sanitizeSecrets(rawValue)
    }

    fun readRecent(maxBytes: Int = DefaultReadRecentBytes): String {
        if (maxBytes <= 0) return ""
        val dir = logDir ?: return ""
        return synchronized(fileLock) {
            runCatching { bufferedOut?.flush() }
            val logFile = File(dir, LogFileName)
            val prevFile = File(dir, PrevLogFileName)
            runCatching {
                val logLen = if (logFile.isFile) logFile.length() else 0L
                if (logLen >= maxBytes.toLong()) {
                    readTail(logFile, maxBytes, dropIfOnlyPartial = false)
                } else {
                    val logPart = readTail(logFile, maxBytes, dropIfOnlyPartial = false)
                    val usedBytes = logPart.toByteArray(Charsets.UTF_8).size
                    val remaining = maxBytes - usedBytes
                    val prevPart = if (remaining > 0) {
                        readTail(prevFile, remaining, dropIfOnlyPartial = true)
                    } else {
                        ""
                    }
                    prevPart + logPart
                }
            }.getOrDefault("")
        }
    }

    fun exportSnapshot(targetDir: File): File? {
        val dir = logDir ?: return null
        return runCatching {
            if (!targetDir.exists() && !targetDir.mkdirs()) return null
            val content = readRecent((DefaultMaxBytes * 2L).toInt())
            val stamp = LocalDateTime.now().format(ExportTimeFormat)
            var target = File(targetDir, "voca-diag-$stamp.log")
            var suffix = 1
            while (target.exists()) {
                target = File(targetDir, "voca-diag-$stamp-${suffix++}.log")
            }
            val header = buildString {
                append("# Voca Diagnostic Snapshot\n")
                append("# version=").append(BuildConfig.VERSION_NAME)
                    .append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
                append("# exportedAt=").append(LocalDateTime.now().format(TimeFormat)).append('\n')
                append("# sourceDir=").append(dir.name).append('\n')
                append('\n')
            }
            FileOutputStream(target, false).use { out ->
                out.write(header.toByteArray(Charsets.UTF_8))
                if (content.isNotEmpty()) {
                    out.write(content.toByteArray(Charsets.UTF_8))
                }
                out.flush()
            }
            target
        }.getOrNull()
    }

    internal fun flushBestEffort(timeoutMs: Long = 250L) {
        // 避免日志工作线程自身等待自己形成死锁。
        if (Thread.currentThread().name == WorkerThreadName) {
            synchronized(fileLock) { runCatching { bufferedOut?.flush() } }
            return
        }
        flushForTest(timeoutMs)
    }

    internal fun flushForTest(timeoutMs: Long = 2_000L) {
        val latch = CountDownLatch(1)
        val future = runCatching {
            executor.submit {
                synchronized(fileLock) {
                    runCatching { bufferedOut?.flush() }
                }
                latch.countDown()
            }
        }.getOrNull()
        if (future != null) {
            runCatching { future.get(timeoutMs, TimeUnit.MILLISECONDS) }
        } else {
            runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
        }
    }

    internal fun resetForTest() {
        logDir = null
        maxBytesLimit = DefaultMaxBytes
        workQueue.clear()
        val future = runCatching {
            executor.submit {
                synchronized(fileLock) { closeWriterLocked() }
            }
        }.getOrNull()
        runCatching { future?.get(2_000L, TimeUnit.MILLISECONDS) }
        synchronized(fileLock) { closeWriterLocked() }
        sinks.clear()
        sinks.add(defaultLogcatSink)
        droppedCount.set(0L)
    }

    internal fun droppedEventsForTest(): Long = droppedCount.get()

    private fun record(
        level: DiagLevel,
        tag: String,
        message: String,
        fields: Map<String, Any?>,
        error: Throwable?,
    ) {
        val cleanTag = redact(tag, maxChars = 64).trim().ifEmpty { "Voca" }
        val line = formatLine(level, cleanTag, message, fields, error)
        for (sink in sinks) {
            runCatching { sink.write(level, cleanTag, line) }
        }
        val dir = logDir ?: return
        val limit = maxBytesLimit
        runCatching {
            executor.execute {
                synchronized(fileLock) {
                    writeLineLocked(dir, limit, line)
                }
            }
        }
    }

    private fun formatLine(
        level: DiagLevel,
        cleanTag: String,
        message: String,
        fields: Map<String, Any?>,
        error: Throwable?,
    ): String {
        val stamp = LocalDateTime.now().format(TimeFormat)
        val body = buildString {
            val cleanMessage = applyRedactions(flattenWhitespace(message)).trim()
            if (cleanMessage.isNotEmpty()) append(cleanMessage)

            if (fields.isNotEmpty()) {
                val formattedFields = StringBuilder()
                for ((key, value) in fields) {
                    appendField(formattedFields, key, value)
                }
                if (formattedFields.isNotEmpty()) {
                    if (isNotEmpty()) append(' ')
                    append(formattedFields)
                }
            }

            if (error != null) {
                if (isNotEmpty()) append(' ')
                val typeName = error.javaClass.simpleName.ifBlank { "Throwable" }
                val errMsg = error.message?.let { applyRedactions(flattenWhitespace(it)).trim() }.orEmpty()
                append("err=").append(typeName)
                if (errMsg.isNotEmpty()) append(':').append(errMsg)
            }
        }
        val assembled = if (body.isEmpty()) {
            "$stamp ${level.code} [$cleanTag]"
        } else {
            "$stamp ${level.code} [$cleanTag] $body"
        }
        return truncate(applyRedactions(flattenWhitespace(assembled)), MaxLineChars)
    }

    private fun appendField(out: StringBuilder, rawKey: String, rawValue: Any?) {
        val key = flattenWhitespace(rawKey).trim()
        if (key.isBlank() || rawValue == null) return
        val text = rawValue.toString()
        if (text.isBlank()) return
        val value = sanitizeFieldValue(key, text).trim()
        if (value.isBlank()) return
        if (out.isNotEmpty()) out.append(' ')
        out.append(key).append('=').append(value)
    }

    private fun redact(raw: String, maxChars: Int): String {
        val flat = flattenWhitespace(raw)
        val redacted = applyRedactions(flat)
        return truncate(redacted, maxChars)
    }

    private fun applyRedactions(input: String): String {
        if (input.isEmpty()) return input
        var text = JsonSecretPattern.replace(input) { match ->
            val prefix = match.groupValues[1]
            val bearer = match.groupValues[2]
            val suffix = match.groupValues[3]
            val masked = if (bearer.isNotEmpty()) "Bearer ***" else "***"
            "$prefix$masked$suffix"
        }
        text = HeaderOrParamSecretPattern.replace(text) { match ->
            val prefix = match.groupValues[1]
            val doubleQuoted = match.groupValues[2]
            val singleQuoted = match.groupValues[4]
            val masked = when {
                doubleQuoted.isNotEmpty() -> if (match.groupValues[3].isNotEmpty()) "\"Bearer ***\"" else "\"***\""
                singleQuoted.isNotEmpty() -> if (match.groupValues[5].isNotEmpty()) "'Bearer ***'" else "'***'"
                match.groupValues[6].isNotEmpty() -> "Bearer ***"
                else -> "***"
            }
            "$prefix$masked"
        }
        text = BearerPattern.replace(text) { "Bearer ***" }
        text = ApiKeyPrefixPattern.replace(text) { "***" }
        text = EmailPattern.replace(text) { match ->
            "${match.groupValues[1]}***${match.groupValues[2]}"
        }
        return text
    }

    private fun flattenWhitespace(value: String): String {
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

    private fun truncate(value: String, maxChars: Int): String {
        if (maxChars <= 0 || value.length <= maxChars) return value
        if (maxChars == 1) return "…"
        return value.take(maxChars - 1) + "…"
    }

    private fun writeLineLocked(dir: File, limit: Long, line: String) {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val logFile = File(dir, LogFileName)
            val prevFile = File(dir, PrevLogFileName)
            val payload = (line + "\n").toByteArray(Charsets.UTF_8)

            if (writerDir != dir || bufferedOut == null || !logFile.exists()) {
                closeWriterLocked()
                openWriterLocked(dir, logFile)
            }

            if (currentBytes > 0L && (currentBytes >= limit || currentBytes + payload.size > limit)) {
                closeWriterLocked()
                if (prevFile.exists()) prevFile.delete()
                if (logFile.exists() && !logFile.renameTo(prevFile)) {
                    logFile.copyTo(prevFile, overwrite = true)
                    logFile.delete()
                }
                openWriterLocked(dir, logFile)
            }

            val out = bufferedOut ?: return
            out.write(payload)
            out.flush()
            currentBytes += payload.size
        }.onFailure {
            closeWriterLocked()
        }
    }

    private fun openWriterLocked(dir: File, logFile: File) {
        val existingSize = if (logFile.exists()) logFile.length() else 0L
        bufferedOut = BufferedOutputStream(FileOutputStream(logFile, true), FileBufferBytes)
        writerDir = dir
        currentBytes = existingSize
    }

    private fun closeWriterLocked() {
        val out = bufferedOut
        bufferedOut = null
        writerDir = null
        currentBytes = 0L
        if (out != null) {
            runCatching { out.flush() }
            runCatching { out.close() }
        }
    }

    private fun readTail(
        file: File,
        maxBytes: Int,
        dropIfOnlyPartial: Boolean,
    ): String {
        if (maxBytes <= 0 || !file.isFile) return ""
        val length = file.length()
        if (length <= 0L) return ""
        val toRead = minOf(length, maxBytes.toLong()).toInt()
        val offset = length - toRead
        val bytes = ByteArray(toRead)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            raf.readFully(bytes)
        }
        var start = 0
        if (offset > 0L) {
            val newline = bytes.indexOf('\n'.code.toByte())
            if (newline >= 0) {
                if (newline < bytes.lastIndex) {
                    start = newline + 1
                } else if (dropIfOnlyPartial) {
                    return ""
                } else {
                    start = skipUtf8Continuation(bytes, 0)
                }
            } else {
                if (dropIfOnlyPartial) return ""
                start = skipUtf8Continuation(bytes, 0)
            }
        }
        return String(bytes, start, bytes.size - start, Charsets.UTF_8)
    }

    private fun skipUtf8Continuation(bytes: ByteArray, from: Int): Int {
        var index = from
        while (index < bytes.size && (bytes[index].toInt() and 0xC0) == 0x80) {
            index++
        }
        return index
    }

    private fun writeAndroidLog(level: DiagLevel, tag: String, line: String) {
        when (level) {
            DiagLevel.DEBUG -> Log.d(tag, line)
            DiagLevel.INFO -> Log.i(tag, line)
            DiagLevel.WARN -> Log.w(tag, line)
            DiagLevel.ERROR -> Log.e(tag, line)
        }
    }
}
