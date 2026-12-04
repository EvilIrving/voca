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

    private fun bodyOf(request: okhttp3.Request): String {
        val buffer = Buffer()
        request.body?.writeTo(buffer)
        return buffer.readUtf8()
    }
}
