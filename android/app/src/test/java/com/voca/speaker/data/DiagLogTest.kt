package com.voca.speaker.data

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 本机诊断日志的格式、单行清洗、长度截断与体积滚动边界。
 */
class DiagLogTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("voca-diag-log-test").toFile()
        DiagLog.initDir(tempDir)
    }

    @After
    fun tearDown() {
        DiagLog.flushForTest()
        tempDir.deleteRecursively()
    }

    @Test
    fun `单行格式包含时间戳与标签并依次追加`() {
        DiagLog.log("TTS", "started synthesis")
        DiagLog.log("Play", "enqueued 120ms")
        DiagLog.flushForTest()

        val lines = File(tempDir, DiagLog.LogFileName).readLines()
        assertEquals(2, lines.size)
        val pattern = Regex("""^\d{2}:\d{2}:\d{2}\.\d{3} \[TTS\] started synthesis$""")
        assertTrue("格式不符合预期: ${lines[0]}", pattern.matches(lines[0]))
        assertTrue("第二行应包含播放消息: ${lines[1]}", lines[1].endsWith("[Play] enqueued 120ms"))
    }

    @Test
    fun `换行符统一清洗为空格且超长行截断在四百字以内`() {
        DiagLog.log("ASR", "line1\nline2\r\nline3\rline4")
        DiagLog.log("LLM", "x".repeat(600))
        DiagLog.flushForTest()

        val lines = File(tempDir, DiagLog.LogFileName).readLines()
        assertEquals(2, lines.size)
        assertTrue("应清洗为单行: ${lines[0]}", lines[0].endsWith("[ASR] line1 line2 line3 line4"))
        assertFalse("清洗后不应残留回车", lines[0].contains('\r'))
        assertEquals("超长行应截断至 400 字符", 400, lines[1].length)
        assertTrue("截断行应以省略号收尾", lines[1].endsWith("…"))
    }

    @Test
    fun `超过体积上限时滚动备份并覆盖旧备份`() {
        val maxBytes = 120L
        DiagLog.initDir(tempDir, maxBytes = maxBytes)

        for (index in 1..12) {
            DiagLog.log("Play", "event-$index payload-0123456789")
        }
        DiagLog.flushForTest()

        val logFile = File(tempDir, DiagLog.LogFileName)
        val prevFile = File(tempDir, DiagLog.PrevLogFileName)
        assertTrue("主日志文件应存在", logFile.exists())
        assertTrue("滚动备份文件应存在", prevFile.exists())
        assertTrue("主文件体积应受限于上限: ${logFile.length()}", logFile.length() <= maxBytes)
        assertTrue("备份文件体积应受限于上限: ${prevFile.length()}", prevFile.length() <= maxBytes)

        val combined = prevFile.readText() + logFile.readText()
        assertTrue("最新日志应保留在主文件中", logFile.readText().contains("event-12"))
        assertFalse("最早日志在多次滚动后应被覆盖淘汰", combined.contains("event-1 "))
    }

    @Test
    fun `重复初始化同一目录不会清空已有日志`() {
        DiagLog.log("ASR", "first entry")
        DiagLog.flushForTest()

        DiagLog.initDir(tempDir)
        DiagLog.log("ASR", "second entry")
        DiagLog.flushForTest()

        val lines = File(tempDir, DiagLog.LogFileName).readLines()
        assertEquals(2, lines.size)
        assertTrue(lines[0].endsWith("[ASR] first entry"))
        assertTrue(lines[1].endsWith("[ASR] second entry"))
    }
}
