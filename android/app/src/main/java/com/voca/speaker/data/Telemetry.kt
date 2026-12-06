package com.voca.speaker.data

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class TelemetryEvent(
    val tsMs: Long,
    val name: String,
    val attrs: Map<String, String>,
)

fun interface TelemetryTransport {
    suspend fun send(installId: String, events: List<TelemetryEvent>): Boolean
}

/**
 * 本地优先的轻量指标与事件环：所有记录只落在本机滚动 NDJSON 文件中，
 * 除非调用方在托管模式下显式传入 [TelemetryTransport] 触发 [flush]，否则不产生任何网络发送。
 */
object Telemetry {

    internal const val DefaultMaxBytes: Long = 128L * 1024L
    internal const val DefaultMaxInMemory: Int = 1024
    internal const val InstallIdFileName = "install_id.txt"
    internal const val NdjsonFileName = "telemetry.ndjson"

    private data class Entry(val seq: Long, val event: TelemetryEvent)

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val flushMutex = Mutex()

    private val ring = ArrayDeque<Entry>()
    private var nextSeq: Long = 0L
    private var storageDir: File? = null
    private var cachedInstallId: String? = null
    private var maxBytesLimit: Long = DefaultMaxBytes
    private var maxMemoryLimit: Int = DefaultMaxInMemory
    private var clock: () -> Long = System::currentTimeMillis

    fun init(context: Context) {
        val dir = (context.applicationContext ?: context).filesDir
        initDir(dir)
    }

    internal fun initDir(
        dir: File,
        maxBytes: Long = DefaultMaxBytes,
        maxInMemory: Int = DefaultMaxInMemory,
        now: () -> Long = System::currentTimeMillis,
    ) {
        synchronized(lock) {
            maxBytesLimit = maxBytes.coerceAtLeast(256L)
            maxMemoryLimit = maxInMemory.coerceAtLeast(1)
            clock = now
            if (storageDir == dir && cachedInstallId != null) {
                trimMemoryLocked()
                return
            }
            val preInitEvents = if (storageDir == null && ring.isNotEmpty()) {
                ring.map { it.event }
            } else {
                emptyList()
            }
            storageDir = dir
            runCatching { if (!dir.exists()) dir.mkdirs() }
            cachedInstallId = loadOrCreateInstallIdLocked(dir)

            ring.clear()
            nextSeq = 0L
            for (event in loadEventsFromDiskLocked(dir)) {
                enqueueMemoryLocked(event)
            }
            for (event in preInitEvents) {
                enqueueMemoryLocked(event)
                appendAndTrimLocked(dir, event)
            }
        }
    }

    fun installId(): String = synchronized(lock) {
        cachedInstallId ?: storageDir?.let { dir ->
            loadOrCreateInstallIdLocked(dir).also { cachedInstallId = it }
        } ?: UUID.randomUUID().toString().also { cachedInstallId = it }
    }

    fun installId(context: Context): String {
        val dir = (context.applicationContext ?: context).filesDir
        return synchronized(lock) {
            if (storageDir == dir && cachedInstallId != null) {
                cachedInstallId!!
            } else {
                loadOrCreateInstallIdLocked(dir).also { id ->
                    if (storageDir == null || storageDir == dir) {
                        cachedInstallId = id
                    }
                }
            }
        }
    }

    fun record(name: String, vararg attrs: Pair<String, Any?>) {
        val cleanName = DiagLog.sanitizeSecrets(name).trim()
        if (cleanName.isBlank()) return
        val cleanAttrs = LinkedHashMap<String, String>(attrs.size)
        for ((rawKey, rawValue) in attrs) {
            val key = DiagLog.sanitizeSecrets(rawKey).trim()
            if (key.isBlank() || rawValue == null) continue
            val text = rawValue.toString()
            if (text.isBlank()) continue
            val sanitized = DiagLog.sanitizeFieldValue(key, text).trim()
            if (sanitized.isBlank()) continue
            cleanAttrs[key] = sanitized
        }
        synchronized(lock) {
            val event = TelemetryEvent(
                tsMs = clock(),
                name = cleanName,
                attrs = cleanAttrs,
            )
            enqueueMemoryLocked(event)
            storageDir?.let { dir -> appendAndTrimLocked(dir, event) }
        }
    }

    fun recordTiming(
        stage: String,
        durationMs: Long,
        ok: Boolean,
        vendor: String? = null,
        errorKind: String? = null,
    ) {
        record(
            "timing",
            "stage" to stage,
            "duration_ms" to durationMs.coerceAtLeast(0L),
            "ok" to ok.toString(),
            "vendor" to vendor,
            "error_kind" to errorKind,
        )
    }

    fun snapshot(limit: Int = 100): List<TelemetryEvent> {
        if (limit <= 0) return emptyList()
        return synchronized(lock) {
            ring.takeLast(limit).map { it.event }
        }
    }

    /**
     * 通过显式传入的 [transport] 批量上报；仅当返回 true 时裁剪已发送条目并同步落盘，
     * 期间新写入的事件通过单调序号保留，不会被误删。
     */
    suspend fun flush(transport: TelemetryTransport): Int = flushMutex.withLock {
        val (id, batch) = synchronized(lock) {
            val current = ring.toList()
            val install = cachedInstallId ?: storageDir?.let { loadOrCreateInstallIdLocked(it) }
                ?: UUID.randomUUID().toString().also { cachedInstallId = it }
            install to current
        }
        if (batch.isEmpty()) return@withLock 0
        val accepted = try {
            transport.send(id, batch.map { it.event })
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
        if (!accepted) return@withLock 0

        val maxSentSeq = batch.last().seq
        synchronized(lock) {
            while (ring.isNotEmpty() && ring.first().seq <= maxSentSeq) {
                ring.removeFirst()
            }
            storageDir?.let { dir -> rewriteDiskFromMemoryLocked(dir) }
        }
        batch.size
    }

    internal fun resetForTest() {
        synchronized(lock) {
            ring.clear()
            nextSeq = 0L
            storageDir = null
            cachedInstallId = null
            maxBytesLimit = DefaultMaxBytes
            maxMemoryLimit = DefaultMaxInMemory
            clock = System::currentTimeMillis
        }
    }

    private fun enqueueMemoryLocked(event: TelemetryEvent) {
        nextSeq += 1L
        ring.addLast(Entry(nextSeq, event))
        trimMemoryLocked()
    }

    private fun trimMemoryLocked() {
        while (ring.size > maxMemoryLimit) {
            ring.removeFirst()
        }
    }

    private fun loadOrCreateInstallIdLocked(dir: File): String {
        val file = File(dir, InstallIdFileName)
        val existing = runCatching {
            if (file.isFile) file.readText(Charsets.UTF_8).trim() else ""
        }.getOrDefault("")
        if (existing.isNotEmpty() && runCatching { UUID.fromString(existing) }.isSuccess) {
            return existing
        }
        val generated = UUID.randomUUID().toString()
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            FileOutputStream(file, false).use { out ->
                out.write(generated.toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
        return generated
    }

    private fun loadEventsFromDiskLocked(dir: File): List<TelemetryEvent> {
        val file = File(dir, NdjsonFileName)
        if (!file.isFile) return emptyList()
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        val parsed = ArrayList<TelemetryEvent>(lines.size)
        for (line in lines) {
            if (line.isBlank()) continue
            val event = runCatching { json.decodeFromString(TelemetryEvent.serializer(), line) }.getOrNull()
            if (event != null) parsed.add(event)
        }
        return parsed
    }

    private fun appendAndTrimLocked(dir: File, event: TelemetryEvent) {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, NdjsonFileName)
            val line = json.encodeToString(TelemetryEvent.serializer(), event) + "\n"
            FileOutputStream(file, true).use { out ->
                out.write(line.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            if (file.length() > maxBytesLimit) {
                trimFileLocked(file, maxBytesLimit)
            }
        }
    }

    private fun trimFileLocked(file: File, limit: Long) {
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return
        val nonBlank = lines.filter { it.isNotBlank() }
        if (nonBlank.isEmpty()) return
        // 截断至上限的四分之三，避免满载后每写一条都重写整文件。
        val target = (limit * 3L / 4L).coerceAtLeast(1L)
        val kept = ArrayDeque<String>()
        var totalBytes = 0L
        for (index in nonBlank.lastIndex downTo 0) {
            val candidate = nonBlank[index]
            val size = candidate.toByteArray(Charsets.UTF_8).size + 1L
            if (kept.isNotEmpty() && totalBytes + size > target) break
            if (kept.isEmpty() && size > limit) break
            kept.addFirst(candidate)
            totalBytes += size
        }
        writeLinesAtomicallyLocked(file, kept)
    }

    private fun rewriteDiskFromMemoryLocked(dir: File) {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, NdjsonFileName)
            val lines = ring.map { json.encodeToString(TelemetryEvent.serializer(), it.event) }
            writeLinesAtomicallyLocked(file, lines)
        }
    }

    private fun writeLinesAtomicallyLocked(file: File, lines: Collection<String>) {
        val tmp = File(file.parentFile, "$NdjsonFileName.tmp")
        FileOutputStream(tmp, false).use { out ->
            for (line in lines) {
                out.write(line.toByteArray(Charsets.UTF_8))
                out.write('\n'.code)
            }
            out.flush()
        }
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }
}
