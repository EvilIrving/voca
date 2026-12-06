package com.voca.speaker.data

import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 本地遥测环的匿名安装标识持久化、属性脱敏、NDJSON 体积裁剪与显式 flush 裁剪语义。
 */
class TelemetryTest {

    private lateinit var tempDir: File
    private var nowMs: Long = 1_700_000_000_000L

    @Before
    fun setUp() {
        Telemetry.resetForTest()
        tempDir = Files.createTempDirectory("voca-telemetry-test").toFile()
        nowMs = 1_700_000_000_000L
        Telemetry.initDir(tempDir, now = { nowMs })
    }

    @After
    fun tearDown() {
        Telemetry.resetForTest()
        tempDir.deleteRecursively()
    }

    @Test
    fun `匿名 installId 为随机 UUIDv4 且重启后保持不变`() {
        val first = Telemetry.installId()
        val parsed = UUID.fromString(first)
        assertEquals(4, parsed.version())
        assertEquals(first, File(tempDir, Telemetry.InstallIdFileName).readText().trim())

        Telemetry.resetForTest()
        Telemetry.initDir(tempDir, now = { nowMs })

        assertEquals(first, Telemetry.installId())
    }

    @Test
    fun `record 与 recordTiming 跳过空属性并对敏感字段脱敏`() {
        Telemetry.record(
            "asr_error",
            "api_key" to "raw-secret-123",
            "detail" to "Bearer tok_xyz user=bob@example.com",
            "blank" to "   ",
            "nil" to null,
            "vendor" to "qwen",
        )
        nowMs += 500L
        Telemetry.recordTiming(
            stage = "llm",
            durationMs = 420L,
            ok = true,
            vendor = "deepseek",
            errorKind = null,
        )

        val events = Telemetry.snapshot(10)
        assertEquals(2, events.size)

        val first = events[0]
        assertEquals("asr_error", first.name)
        assertEquals("***", first.attrs["api_key"])
        assertEquals("Bearer *** user=b***@example.com", first.attrs["detail"])
        assertEquals("qwen", first.attrs["vendor"])
        assertFalse(first.attrs.containsKey("blank"))
        assertFalse(first.attrs.containsKey("nil"))

        val second = events[1]
        assertEquals("timing", second.name)
        assertEquals(
            mapOf(
                "stage" to "llm",
                "duration_ms" to "420",
                "ok" to "true",
                "vendor" to "deepseek",
            ),
            second.attrs,
        )
    }

    @Test
    fun `NDJSON 超过体积上限时自动裁剪旧事件并在重启后恢复最新记录`() {
        val limit = 600L
        Telemetry.resetForTest()
        Telemetry.initDir(tempDir, maxBytes = limit, maxInMemory = 50, now = { nowMs })

        for (index in 1..30) {
            nowMs += 100L
            Telemetry.record("turn_metric", "idx" to index, "payload" to "abcdefghij")
        }

        val ndjson = File(tempDir, Telemetry.NdjsonFileName)
        assertTrue("NDJSON 文件应存在", ndjson.isFile)
        assertTrue("NDJSON 文件体积应受控于上限: ${ndjson.length()}", ndjson.length() <= limit)

        Telemetry.resetForTest()
        Telemetry.initDir(tempDir, maxBytes = limit, maxInMemory = 50, now = { nowMs })

        val restored = Telemetry.snapshot(50)
        assertTrue("重启后应恢复磁盘上保留的最新事件", restored.isNotEmpty())
        assertEquals("30", restored.last().attrs["idx"])
        assertFalse("最早的事件应已被滚动裁剪", restored.any { it.attrs["idx"] == "1" })
    }

    @Test
    fun `flush 仅在传输确认成功时裁剪已发事件并保留期间新写入事件`() = runBlocking {
        Telemetry.record("e1", "k" to "1")
        Telemetry.record("e2", "k" to "2")

        val rejected = Telemetry.flush { _, _ -> false }
        assertEquals(0, rejected)
        assertEquals(listOf("e1", "e2"), Telemetry.snapshot().map { it.name })

        val failed = Telemetry.flush { _, _ -> throw IllegalStateException("offline") }
        assertEquals(0, failed)
        assertEquals(listOf("e1", "e2"), Telemetry.snapshot().map { it.name })

        var sentId: String? = null
        var sentNames: List<String> = emptyList()
        val flushed = Telemetry.flush { id, batch ->
            sentId = id
            sentNames = batch.map { it.name }
            // 模拟网络上报期间并行落入的新事件，不能被本轮 flush 误删。
            Telemetry.record("e3", "k" to "3")
            true
        }

        assertEquals(2, flushed)
        assertEquals(Telemetry.installId(), sentId)
        assertEquals(listOf("e1", "e2"), sentNames)
        assertEquals(listOf("e3"), Telemetry.snapshot().map { it.name })

        // 验证重启后磁盘与内存一致，仅剩未发送的 e3。
        Telemetry.resetForTest()
        Telemetry.initDir(tempDir, now = { nowMs })
        assertEquals(listOf("e3"), Telemetry.snapshot().map { it.name })

        val flushedRemaining = Telemetry.flush { _, _ -> true }
        assertEquals(1, flushedRemaining)
        assertTrue(Telemetry.snapshot().isEmpty())

        var invokedWhenEmpty = false
        val emptyFlush = Telemetry.flush { _, _ ->
            invokedWhenEmpty = true
            true
        }
        assertEquals(0, emptyFlush)
        assertFalse("队列为空时不应调用 transport", invokedWhenEmpty)
    }
}
