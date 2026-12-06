package com.voca.speaker.data

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 本机诊断日志的格式、结构化字段、凭据脱敏、级别分发、体积滚动、最近读取与快照导出。
 */
class DiagLogTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        DiagLog.resetForTest()
        tempDir = Files.createTempDirectory("voca-diag-log-test").toFile()
        DiagLog.initDir(tempDir)
    }

    @After
    fun tearDown() {
        DiagLog.resetForTest()
        tempDir.deleteRecursively()
    }

    @Test
    fun `单行格式包含完整日期时间戳、级别码与标签并依次追加`() {
        DiagLog.log("TTS", "started synthesis")
        DiagLog.w("Play", "underrun")
        DiagLog.e("ASR", "failed")
        DiagLog.d("VAD", "speech start")
        DiagLog.flushForTest()

        val lines = File(tempDir, DiagLog.LogFileName).readLines()
        assertEquals(4, lines.size)
        val infoPattern = Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3} I \[TTS\] started synthesis$""")
        assertTrue("INFO 行格式不符合预期: ${lines[0]}", infoPattern.matches(lines[0]))
        assertTrue("WARN 行应带 W 级别码: ${lines[1]}", lines[1].endsWith(" W [Play] underrun"))
        assertTrue("ERROR 行应带 E 级别码: ${lines[2]}", lines[2].endsWith(" E [ASR] failed"))
        assertTrue("DEBUG 行应带 D 级别码: ${lines[3]}", lines[3].endsWith(" D [VAD] speech start"))
    }

    @Test
    fun `formatFields 与结构化日志跳过空值并附带异常信息`() {
        val formatted = DiagLog.formatFields(
            "turn" to "u1",
            "ms" to 120,
            "empty" to "   ",
            "nil" to null,
            "api_key" to "plain-secret-value",
        )
        assertEquals("turn=u1 ms=120 api_key=***", formatted)

        DiagLog.w(
            tag = "ASR",
            message = "timeout",
            fields = mapOf("vendor" to "qwen", "ms" to 8500, "skip" to null, "blank" to ""),
            error = IllegalStateException("Bearer secret-jwt-token"),
        )
        DiagLog.flushForTest()

        val line = File(tempDir, DiagLog.LogFileName).readLines().single()
        assertTrue(line.contains(" W [ASR] timeout vendor=qwen ms=8500 err=IllegalStateException:Bearer ***"))
        assertFalse(line.contains("secret-jwt-token"))
    }

    @Test
    fun `脱敏管线遮蔽 Bearer、密钥前缀、敏感字段与邮箱且清洗换行并截断超长行`() {
        val bearer = DiagLog.sanitizeSecrets("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig")
        assertEquals("Authorization: Bearer ***", bearer)

        val standaloneBearer = DiagLog.sanitizeSecrets("failed with Bearer tok_abc123.xyz")
        assertEquals("failed with Bearer ***", standaloneBearer)

        val keys = DiagLog.sanitizeSecrets(
            "openai=sk-proj-abc123456789 gemini=AIzaSyAbcDef1234567890 tencent=AKIDz8krbsJ5yKBZQpn74",
        )
        assertEquals("openai=*** gemini=*** tencent=***", keys)

        val jsonPayload = DiagLog.sanitizeSecrets(
            """{"api_key":"k1","apiKey": "k2","secret":"s1","token":"t1","password":"p1","authorization":"Bearer b1","x-api-key":"x1","model":"gpt-4o"}""",
        )
        assertFalse(jsonPayload.contains("k1"))
        assertFalse(jsonPayload.contains("k2"))
        assertFalse(jsonPayload.contains("s1"))
        assertFalse(jsonPayload.contains("t1"))
        assertFalse(jsonPayload.contains("p1"))
        assertFalse(jsonPayload.contains("b1"))
        assertFalse(jsonPayload.contains("x1"))
        assertTrue(jsonPayload.contains(""""authorization":"Bearer ***""""))
        assertTrue(jsonPayload.contains(""""model":"gpt-4o""""))

        val queryAndHeader = DiagLog.sanitizeSecrets(
            "GET https://api.example.com/v1?api_key=abc123&token=def456&lang=en x-api-key: raw-999 Authorization: Basic dXNlcjpwYXNz",
        )
        assertFalse(queryAndHeader.contains("abc123"))
        assertFalse(queryAndHeader.contains("def456"))
        assertFalse(queryAndHeader.contains("raw-999"))
        assertFalse(queryAndHeader.contains("dXNlcjpwYXNz"))
        assertTrue(queryAndHeader.contains("lang=en"))

        val email = DiagLog.sanitizeSecrets("user alice.smith@example.com logged in")
        assertEquals("user a***@example.com logged in", email)
        assertEquals("二次脱敏应幂等", email, DiagLog.sanitizeSecrets(email))

        val normalLine = "start turn=user-1 vendor=qwen tokens=120 ms=450"
        assertEquals(normalLine, DiagLog.sanitizeSecrets(normalLine))

        DiagLog.log("ASR", "line1\nline2\r\nline3\rline4")
        DiagLog.log("LLM", "x".repeat(600))
        DiagLog.flushForTest()

        val lines = File(tempDir, DiagLog.LogFileName).readLines()
        assertEquals(2, lines.size)
        assertTrue("应清洗为单行: ${lines[0]}", lines[0].endsWith(" I [ASR] line1 line2 line3 line4"))
        assertFalse("清洗后不应残留回车", lines[0].contains('\r'))
        assertEquals("超长行应截断至 400 字符", 400, lines[1].length)
        assertTrue("截断行应以省略号收尾", lines[1].endsWith("…"))
    }

    @Test
    fun `自定义 Sink 可增删且 Release 模式下 LogcatSink 抑制 DEBUG`() {
        val captured = mutableListOf<Triple<DiagLevel, String, String>>()
        val sink = DiagSink { level, tag, line -> captured.add(Triple(level, tag, line)) }

        DiagLog.addSink(sink)
        DiagLog.d("Net", "probe")
        DiagLog.i("Net", "ready")
        DiagLog.removeSink(sink)
        DiagLog.w("Net", "after remove")

        assertEquals(2, captured.size)
        assertEquals(DiagLevel.DEBUG, captured[0].first)
        assertEquals(DiagLevel.INFO, captured[1].first)

        val releaseLogcat = mutableListOf<DiagLevel>()
        val releaseSink = DiagLog.LogcatSink(
            debugEnabled = { false },
            emit = { level, _, _ -> releaseLogcat.add(level) },
        )
        releaseSink.write(DiagLevel.DEBUG, "Net", "hidden")
        releaseSink.write(DiagLevel.INFO, "Net", "shown")
        releaseSink.write(DiagLevel.WARN, "Net", "warn")
        releaseSink.write(DiagLevel.ERROR, "Net", "err")
        assertEquals(listOf(DiagLevel.INFO, DiagLevel.WARN, DiagLevel.ERROR), releaseLogcat)

        val debugLogcat = mutableListOf<DiagLevel>()
        val debugSink = DiagLog.LogcatSink(
            debugEnabled = { true },
            emit = { level, _, _ -> debugLogcat.add(level) },
        )
        debugSink.write(DiagLevel.DEBUG, "Net", "visible")
        assertEquals(listOf(DiagLevel.DEBUG), debugLogcat)
    }

    @Test
    fun `超过体积上限时滚动备份并支持 readRecent 与 exportSnapshot`() {
        val maxBytes = 140L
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

        val recentAll = DiagLog.readRecent(64 * 1024)
        assertEquals(combined, recentAll)

        val recentCapped = DiagLog.readRecent(maxBytes = 90)
        assertTrue("截断读取不应超过字节上限", recentCapped.toByteArray(Charsets.UTF_8).size <= 90)
        assertTrue("截断读取应包含最新一条", recentCapped.contains("event-12"))

        val exportDir = File(tempDir, "export")
        val snapshot = DiagLog.exportSnapshot(exportDir)
        assertNotNull(snapshot)
        assertTrue(snapshot!!.isFile)
        assertEquals(exportDir, snapshot.parentFile)
        val exportedText = snapshot.readText()
        assertTrue(exportedText.contains("# Voca Diagnostic Snapshot"))
        assertTrue(exportedText.contains("event-12"))

        DiagLog.resetForTest()
        assertNull("未初始化目录时导出应返回 null", DiagLog.exportSnapshot(exportDir))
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
        assertTrue(lines[0].endsWith(" I [ASR] first entry"))
        assertTrue(lines[1].endsWith(" I [ASR] second entry"))
    }
}
