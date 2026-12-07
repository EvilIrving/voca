package com.voca.speaker.data.analysis

import com.voca.speaker.data.ProviderFault
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogueStreamTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `流式对话请求开启 stream 且不带 JSON 与 thinking 指令`() {
        val config = TextEngineConfig.of(
            provider = TextProviderCatalog.qwen,
            model = "qwen-flash-2025-07-28",
            apiKey = "sk-qwen",
            thinking = true,
            meta = TextModel(id = "qwen-flash-2025-07-28", thinking = true, defaultEffort = "high"),
        )
        val req = config.dialogueRequest(
            systemPrompt = "Speak naturally.",
            history = listOf(
                DialogueMessage("user", "Hi there"),
                DialogueMessage("assistant", "Hey! How is your day?"),
                DialogueMessage("user", "Pretty busy."),
            ),
        )!!
        assertEquals("https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions", req.url.toString())
        assertEquals("text/event-stream", req.header("Accept"))
        val body = json.parseToJsonElement(bodyOf(req)).jsonObject
        assertTrue(body["stream"]!!.jsonPrimitive.boolean)
        assertFalse("口语对话不该带 response_format", body.containsKey("response_format"))
        assertFalse("千问口语对话显式关闭思考", body["enable_thinking"]!!.jsonPrimitive.boolean)
        assertEquals(4, body["messages"]!!.jsonArray.size)

        val deepseek = TextEngineConfig.of(
            provider = TextProviderCatalog.deepseek,
            model = "deepseek-flash",
            apiKey = "sk-deep",
            thinking = true,
            meta = TextModel(id = "deepseek-flash", thinking = true, effortLevels = listOf("low", "high")),
        )
        val dsBody = json.parseToJsonElement(
            bodyOf(deepseek.dialogueRequest("Speak naturally.", listOf(DialogueMessage("user", "Hi")))!!),
        ).jsonObject
        assertEquals(
            "disabled",
            dsBody["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `SSE 行解析正确区分增量文本、结束标志与注释心跳`() {
        assertEquals(
            SseLine.Delta("Hello "),
            parseSseLine("""data: {"choices":[{"delta":{"content":"Hello "}}]}"""),
        )
        assertEquals(SseLine.Done, parseSseLine("data: [DONE]"))
        assertEquals(SseLine.Skip, parseSseLine(": keep-alive"))
        assertEquals(SseLine.Skip, parseSseLine("""data: {"choices":[{"delta":{"role":"assistant"}}]}"""))
        assertEquals(SseLine.Skip, parseSseLine("""data: {"choices":null}"""))
        assertEquals(SseLine.Skip, parseSseLine("""data: {"choices":[{"delta":null}]}"""))
        assertTrue(parseSseLine("""data: {"error":{"message":"rate limit"}}""") is SseLine.Error)
    }

    @Test
    fun `本地环回 SSE 服务器验证逐块回调与最终汇总`() = runBlocking {
        ServerSocket(0).use { server ->
            val port = server.localPort
            val worker = thread {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val out = socket.getOutputStream()
                    val sse = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: text/event-stream; charset=utf-8\r\n")
                        append("Connection: close\r\n\r\n")
                        append("data: {\"choices\":[{\"delta\":{\"content\":\"Sounds \"}}]}\n\n")
                        append("data: {\"choices\":[{\"delta\":{\"content\":\"great! \"}}]}\n\n")
                        append("data: {\"choices\":[{\"delta\":{\"content\":\"What happened next?\"}}]}\n\n")
                        append("data: [DONE]\n\n")
                    }
                    out.write(sse.toByteArray())
                    out.flush()
                }
            }
            val config = TextEngineConfig(
                provider = TextProviderCatalog.custom,
                model = "test-chat",
                endpoint = "http://127.0.0.1:$port/v1",
                auth = AuthSpec.bearer(),
                apiKey = "sk-test",
            )
            val engine = OpenAiCompatibleEngine(config)
            val chunks = mutableListOf<String>()
            val outcome = engine.streamReply(
                systemPrompt = "You are a tutor.",
                history = listOf(DialogueMessage("user", "I went hiking.")),
                onDelta = { chunks += it },
            )
            worker.join(3_000)

            assertEquals(listOf("Sounds ", "great! ", "What happened next?"), chunks)
            assertEquals(DialogueOutcome.Done("Sounds great! What happened next?"), outcome)
        }
    }

    @Test
    fun `流式接口鉴权失败时归类为密钥错误`() = runBlocking {
        ServerSocket(0).use { server ->
            val port = server.localPort
            val worker = thread {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val errBody = """{"error":"invalid api_key"}"""
                    val response = "HTTP/1.1 401 Unauthorized\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${errBody.toByteArray().size}\r\n" +
                        "Connection: close\r\n\r\n" +
                        errBody
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                }
            }
            val config = TextEngineConfig(
                provider = TextProviderCatalog.custom,
                model = "test-chat",
                endpoint = "http://127.0.0.1:$port/v1",
                auth = AuthSpec.bearer(),
                apiKey = "bad-key",
            )
            val outcome = OpenAiCompatibleEngine(config).streamReply(
                systemPrompt = "You are a tutor.",
                history = listOf(DialogueMessage("user", "Hi")),
                onDelta = {},
            )
            worker.join(3_000)

            assertEquals(DialogueOutcome.Failed("对话模型：${ProviderFault.Key}"), outcome)
        }
    }

    @Test
    fun `历史消息严格依据每个模型真实上下文窗口裁剪，未知窗口不设人为兜底截断`() {
        val longHistory = (1..40).map { i ->
            DialogueMessage(if (i % 2 == 1) "user" else "assistant", "Turn $i: I've been snowed under with work lately.")
        }
        val millionContext = TextEngineConfig.of(
            provider = TextProviderCatalog.deepseek,
            model = "deepseek-flash",
            apiKey = "sk-test",
            meta = TextModel(id = "deepseek-flash", context = 1_048_576, maxOutput = 393_216),
        )
        assertEquals(40, millionContext.historyWithinContext("System prompt.", longHistory).size)

        // 超过旧 128000 字符兜底上限（约 20 万字符）的长对话在百万窗口与未知窗口下都完整保留。
        val hugeHistory = (1..20).map { i ->
            DialogueMessage(if (i % 2 == 1) "user" else "assistant", "T$i:" + "a".repeat(10_000))
        }
        assertEquals(20, millionContext.historyWithinContext("System prompt.", hugeHistory).size)
        val unknownMetaConfig = TextEngineConfig.of(
            provider = TextProviderCatalog.custom,
            model = "custom-model",
            apiKey = "sk-test",
        )
        assertEquals(20, unknownMetaConfig.historyWithinContext("System prompt.", hugeHistory).size)

        // 真正撞到该模型自身窗口上限时从最早轮次开始裁剪，保留最新轮次。
        val smallContext = TextEngineConfig.of(
            provider = TextProviderCatalog.deepseek,
            model = "tiny-chat",
            apiKey = "sk-test",
            meta = TextModel(id = "tiny-chat", context = 1_000, maxOutput = 512),
        )
        val trimmed = smallContext.historyWithinContext("System.", longHistory)
        assertTrue("小窗口应按该模型真实预算裁剪，实际 ${trimmed.size}", trimmed.size in 1 until 40)
        assertEquals(longHistory.last(), trimmed.last())
    }

    private fun bodyOf(request: okhttp3.Request): String {
        val buffer = Buffer()
        request.body?.writeTo(buffer)
        return buffer.readUtf8()
    }
}
