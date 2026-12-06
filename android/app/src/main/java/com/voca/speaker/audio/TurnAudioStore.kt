package com.voca.speaker.audio

import android.content.Context
import com.voca.speaker.data.DiagLog
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 每轮的助手音频落成一份裸 PCM，二十四千赫兹单声道十六位。
 * 写入走单线程调度，同一轮的音频块按到达顺序追加，清理与删除也排在同一条队列上。
 */
class TurnAudioStore internal constructor(
    private val root: File,
    private val now: () -> Long = System::currentTimeMillis,
) {

    constructor(context: Context) : this(
        root = File((context.applicationContext ?: context).filesDir, Directory),
    )

    private val writes = Dispatchers.IO.limitedParallelism(parallelism = 1)

    init {
        root.mkdirs()
    }

    suspend fun append(turnId: String, pcm: ByteArray) {
        if (pcm.isEmpty()) return
        withContext(writes) {
            try {
                if (!root.exists()) root.mkdirs()
                FileOutputStream(fileOf(turnId), true).use { it.write(pcm) }
            } catch (e: IOException) {
                DiagLog.w(TAG, "append failed", mapOf("turn" to turnId), e)
            }
        }
    }

    /** 整段覆盖写入单轮 24kHz PCM，用于用户录音落盘与复听。 */
    suspend fun write(turnId: String, pcm: ByteArray): String? {
        if (pcm.isEmpty()) return null
        return withContext(writes) {
            val target = fileOf(turnId)
            try {
                if (!root.exists()) root.mkdirs()
                FileOutputStream(target, false).use { it.write(pcm) }
                target.absolutePath
            } catch (e: IOException) {
                DiagLog.w(TAG, "write failed", mapOf("turn" to turnId), e)
                null
            }
        }
    }

    fun path(turnId: String): String = fileOf(turnId).absolutePath

    suspend fun read(turnId: String): ByteArray? = withContext(writes) {
        val file = fileOf(turnId)
        if (!file.isFile || file.length() == 0L) return@withContext null
        runCatching { file.readBytes() }.getOrNull()
    }

    /**
     * 先按最后修改时间清掉超过 [days] 天的文件，若剩余 .pcm 总体积仍超 [maxBytes]，
     * 再按最旧优先逐个淘汰直到回到配额以内，删不掉的留着下次再试。
     */
    suspend fun prune(days: Int = KeepDays, maxBytes: Long = DefaultMaxBytes) {
        withContext(writes) {
            val files = root.listFiles()?.filter { it.isFile } ?: return@withContext
            val cutoff = now() - days.coerceAtLeast(0) * DayMs
            val survivors = ArrayList<File>(files.size)
            for (file in files) {
                if (file.lastModified() < cutoff) {
                    runCatching { file.delete() }
                } else {
                    survivors.add(file)
                }
            }
            val quota = maxBytes.coerceAtLeast(0L)
            val pcmFiles = survivors.filter { it.name.endsWith(".pcm", ignoreCase = true) }
            var totalBytes = pcmFiles.sumOf { it.length() }
            if (totalBytes <= quota) return@withContext

            // 修改时间相同的条目用文件名兜底排序，保证配额淘汰顺序在不同文件系统上稳定。
            val ordered = pcmFiles.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
            var evicted = 0
            for (file in ordered) {
                if (totalBytes <= quota) break
                val size = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    totalBytes -= size
                    evicted++
                }
            }
            if (evicted > 0) {
                DiagLog.i(TAG, "pruned audio quota", mapOf("evicted" to evicted, "remainingBytes" to totalBytes))
            }
        }
    }

    suspend fun delete(turnId: String) {
        withContext(writes) { fileOf(turnId).delete() }
    }

    private fun fileOf(turnId: String): File = File(root, "${safeName(turnId)}.pcm")

    // 轮次标识里带冒号这类字符，各文件系统的处理不一致，落盘前收敛成一种写法。
    private fun safeName(turnId: String): String = turnId.replace(UnsafeChars, "_")

    companion object {
        const val KeepDays = 7
        const val DefaultMaxBytes = 128L * 1024L * 1024L
        private const val TAG = "TurnAudioStore"
        private const val Directory = "turns"
        private const val DayMs = 24 * 60 * 60 * 1000L
        private val UnsafeChars = Regex("[^A-Za-z0-9_-]")
    }
}
