package com.voca.speaker.audio

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 音频落盘、按天数过期清理、按总字节配额淘汰最旧文件以及录音孤儿缓存清理验证。
 */
class TurnAudioStoreTest {

    private lateinit var tempDir: File
    private var nowMs: Long = 1_700_000_000_000L

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("voca-turn-audio-test").toFile()
        nowMs = 1_700_000_000_000L
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `写入追加读取与删除按轮次标识隔离`() = runBlocking {
        val store = TurnAudioStore(File(tempDir, "turns"), now = { nowMs })
        val part1 = byteArrayOf(1, 2, 3, 4)
        val part2 = byteArrayOf(5, 6)

        store.append("turn:1", part1)
        store.append("turn:1", part2)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), store.read("turn:1"))

        val writtenPath = store.write("turn:1", byteArrayOf(9, 8))
        assertNotNull(writtenPath)
        assertArrayEquals(byteArrayOf(9, 8), store.read("turn:1"))

        store.delete("turn:1")
        assertNull(store.read("turn:1"))
    }

    @Test
    fun `prune 先按天数清理再按配额从最旧文件开始淘汰`() = runBlocking {
        val root = File(tempDir, "turns")
        val store = TurnAudioStore(root, now = { nowMs })
        val dayMs = 24L * 60L * 60L * 1000L

        store.write("expired", ByteArray(40))
        store.write("oldest", ByteArray(50))
        store.write("middle", ByteArray(50))
        store.write("newest", ByteArray(50))

        File(store.path("expired")).setLastModified(nowMs - 10 * dayMs)
        File(store.path("oldest")).setLastModified(nowMs - 3 * dayMs)
        File(store.path("middle")).setLastModified(nowMs - 2 * dayMs)
        File(store.path("newest")).setLastModified(nowMs - 1 * dayMs)

        // 非 .pcm 伴生文件若未过期不应被配额淘汰逻辑误删。
        val note = File(root, "keep.txt").apply {
            writeText("meta")
            setLastModified(nowMs - 4 * dayMs)
        }

        store.prune(days = 7, maxBytes = 100L)

        assertNull("超过 7 天的文件应被删除", store.read("expired"))
        assertNull("超出配额时最旧的 .pcm 应优先被淘汰", store.read("oldest"))
        assertNotNull("配额内的较新文件应保留", store.read("middle"))
        assertNotNull("最新文件应保留", store.read("newest"))
        assertTrue("未过期的非 .pcm 文件应保留", note.isFile)
    }

    @Test
    fun `prune 默认参数保持向后兼容且未超配额时不删除有效文件`() = runBlocking {
        val root = File(tempDir, "turns")
        val store = TurnAudioStore(root, now = { nowMs })
        store.write("recent", ByteArray(32))
        File(store.path("recent")).setLastModified(nowMs - 1000L)

        store.prune()
        store.prune(7)

        assertNotNull(store.read("recent"))
    }

    @Test
    fun `VoiceRecorder 孤儿缓存清理只删除超龄 ogg 且支持冷启动全清`() {
        val voiceDir = File(tempDir, VoiceRecorder.Directory).apply { mkdirs() }
        val stale = File(voiceDir, "stale.ogg").apply {
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(nowMs - 15L * 60L * 1000L)
        }
        val fresh = File(voiceDir, "fresh.ogg").apply {
            writeBytes(byteArrayOf(4, 5, 6))
            setLastModified(nowMs - 2L * 60L * 1000L)
        }
        val other = File(voiceDir, "readme.txt").apply {
            writeText("keep")
            setLastModified(nowMs - 60L * 60L * 1000L)
        }

        val removedStale = VoiceRecorder.pruneOrphanCacheDir(voiceDir, nowMs = nowMs)
        assertEquals(1, removedStale)
        assertFalse(stale.exists())
        assertTrue(fresh.exists())
        assertTrue(other.exists())

        val removedColdStart = VoiceRecorder.pruneOrphanCacheDir(voiceDir, maxAgeMs = 0L, nowMs = nowMs)
        assertEquals(1, removedColdStart)
        assertFalse(fresh.exists())
        assertTrue(other.exists())
    }
}
