package com.voca.speaker.data.analysis

import android.content.Context
import android.content.SharedPreferences
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.settings.putAnalysis
import com.voca.speaker.data.settings.readAnalysis
import com.voca.speaker.domain.AnalysisCredentials
import com.voca.speaker.domain.AnalysisSettings
import com.voca.speaker.domain.AuthKind
import com.voca.speaker.domain.analysisOf
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 原生文本协议引擎、协议路由工厂、Gemini 清单解析与旧配置迁移的端到端断言。
 */
@RunWith(RobolectricTestRunner::class)
class NativeTextEnginesTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `OpenAI Responses 请求体包含 responses 路径、instructions、input、store=false 与格式约束`() {
        val reasoningModel = TextModel(
            id = "o4-mini",
            maxOutput = 8_192,
            thinking = true,
            defaultEffort = "high",
        )
        val config = TextEngineConfig.of(
            provider = TextProviderCatalog.openai,
            model = "o4-mini",
            apiKey = "sk-openai-1",
            thinking = true,
            meta = reasoningModel,
        )

        val analysisReq = config.responsesRequest("I goed yesterday.", TextTask.Analysis)!!
        assertEquals("https://api.openai.com/v1/responses", analysisReq.url.toString())
        assertEquals("Bearer sk-openai-1", analysisReq.header("Authorization"))
        val analysisBody = bodyJson(analysisReq)
        assertEquals("o4-mini", analysisBody["model"]!!.jsonPrimitive.content)
        assertEquals(TextTask.Analysis.systemPrompt, analysisBody["instructions"]!!.jsonPrimitive.content)
        assertFalse(analysisBody["store"]!!.jsonPrimitive.boolean)
        assertFalse(analysisBody["stream"]!!.jsonPrimitive.boolean)
        assertEquals(AnalysisMaxOutput, analysisBody["max_output_tokens"]!!.jsonPrimitive.int)
        assertEquals(
            "json_object",
            analysisBody["text"]!!.jsonObject["format"]!!.jsonObject["type"]!!.jsonPrimitive.content,
        )
        assertEquals("high", analysisBody["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
        val input = analysisBody["input"]!!.jsonArray
        assertEquals(1, input.size)
        assertEquals("user", input[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("I goed yesterday.", input[0].jsonObject["content"]!!.jsonPrimitive.content)

        // 轻任务不发 JSON 约束与 reasoning；非推理模型即使打开思考开关也不发 reasoning。
        val plainBody = bodyJson(config.responsesRequest("Hello", TextTask.Plain)!!)
        assertFalse(plainBody.containsKey("text"))
        assertFalse(plainBody.containsKey("reasoning"))

        val nonThinking = TextEngineConfig.of(
            provider = TextProviderCatalog.openai,
            model = "gpt-4o",
            apiKey = "sk-openai-1",
            thinking = true,
            meta = TextModel(id = "gpt-4o", maxOutput = 200, thinking = false),
        )
        val nonThinkingBody = bodyJson(nonThinking.responsesRequest("Hi", TextTask.Analysis)!!)
        assertFalse(nonThinkingBody.containsKey("reasoning"))
        assertEquals(200, nonThinkingBody["max_output_tokens"]!!.jsonPrimitive.int)

        val dialogueReq = nonThinking.responsesDialogueRequest(
            systemPrompt = "Speak naturally.",
            history = listOf(
                DialogueMessage("user", "Hi"),
                DialogueMessage("assistant", "Hey there!"),
                DialogueMessage("user", "How are you?"),
            ),
        )!!
        assertEquals("text/event-stream", dialogueReq.header("Accept"))
        val dialogueBody = bodyJson(dialogueReq)
        assertTrue(dialogueBody["stream"]!!.jsonPrimitive.boolean)
        assertFalse(dialogueBody["store"]!!.jsonPrimitive.boolean)
        assertEquals("Speak naturally.", dialogueBody["instructions"]!!.jsonPrimitive.content)
        assertEquals(200, dialogueBody["max_output_tokens"]!!.jsonPrimitive.int)
        assertEquals(3, dialogueBody["input"]!!.jsonArray.size)
        assertEquals("assistant", dialogueBody["input"]!!.jsonArray[1].jsonObject["role"]!!.jsonPrimitive.content)
    }

    @Test
    fun `OpenAI Responses 流式 SSE 正确聚合 output_text_delta 并识别错误帧`() = runBlocking {
        val sse = listOf(
            "event: response.created",
            """data: {"type":"response.created","response":{"id":"resp_1"}}""",
            "event: response.output_text.delta",
            """data: {"type":"response.output_text.delta","delta":"Sounds "}""",
            "event: response.output_text.delta",
            """data: {"type":"response.output_text.delta","delta":"great!"}""",
            "event: response.completed",
            """data: {"type":"response.completed","response":{"id":"resp_1"}}""",
            """data: {"type":"response.output_text.delta","delta":"should-not-read"}""",
        ).joinToString("\n") + "\n"

        val client = mockClient { req ->
            jsonOrSseResponse(req, 200, sse, "text/event-stream; charset=utf-8")
        }
        val config = TextEngineConfig.of(TextProviderCatalog.openai, "gpt-4o-mini", "sk-openai-1")
        val deltas = mutableListOf<String>()
        val outcome = OpenAiResponsesEngine(config, client).streamReply(
            systemPrompt = "Be concise.",
            history = listOf(DialogueMessage("user", "I went hiking.")),
            onDelta = { deltas += it },
        )

        assertEquals(listOf("Sounds ", "great!"), deltas)
        assertEquals(DialogueOutcome.Done("Sounds great!"), outcome)

        val failedSse = """data: {"type":"response.failed","response":{"error":{"code":"rate_limit_exceeded","message":"Rate limit reached"}}}""" + "\n"
        val failedClient = mockClient { req ->
            jsonOrSseResponse(req, 200, failedSse, "text/event-stream; charset=utf-8")
        }
        val failedOutcome = OpenAiResponsesEngine(config, failedClient).streamReply(
            systemPrompt = "Be concise.",
            history = listOf(DialogueMessage("user", "Hi")),
            onDelta = {},
        )
        assertEquals(DialogueOutcome.Failed("对话模型：${ProviderFault.Busy}"), failedOutcome)
    }

    @Test
    fun `OpenAI Responses 非流式解析兼容 output_text 与 output content 数组并在 503 后重试成功`() = runBlocking {
        val nestedResponse = """{
            "id": "resp_2",
            "output": [
                {"type": "reasoning", "summary": [{"type": "summary_text", "text": "thinking..."}]},
                {"type": "message", "role": "assistant", "content": [
                    {"type": "output_text", "text": "{\"score\": 88, \"note\": \"自然流畅\", "},
                    {"type": "output_text", "text": "\"idiomatic\": {\"text\": \"I went there yesterday.\", \"gloss\": \"我昨天去了那儿\"}, \"vocab\": []}"}
                ]}
            ]
        }"""
        val attempts = AtomicInteger(0)
        val client = mockClient { req ->
            if (attempts.incrementAndGet() == 1) {
                jsonOrSseResponse(req, 503, """{"error":{"message":"Service temporarily unavailable"}}""")
            } else {
                jsonOrSseResponse(req, 200, nestedResponse)
            }
        }
        val config = TextEngineConfig.of(TextProviderCatalog.openai, "gpt-4o-mini", "sk-openai-1")
        val outcome = OpenAiResponsesEngine(config, client).analyzeOutcome("I goed there yesterday.", "turn-1")

        assertEquals(2, attempts.get())
        assertTrue(outcome is AnalysisOutcome.Done)
        val analysis = (outcome as AnalysisOutcome.Done).analysis
        assertEquals(88, analysis.review.grammar.score)
        assertEquals("自然流畅", analysis.review.grammar.note)

        assertEquals(
            "直接正文",
            responsesReplyText("""{"output_text":"直接正文","output":[]}"""),
        )
    }

    @Test
    fun `Gemini 原生请求构造正确路径、鉴权、systemInstruction、JSON 模式与 thinkingBudget`() {
        val config = TextEngineConfig.of(
            provider = TextProviderCatalog.gemini,
            model = "models/gemini-2.5-flash",
            apiKey = "AIza-gem-1",
            thinking = false,
            meta = TextModel(id = "gemini-2.5-flash", maxOutput = 65_536, thinking = true),
        )

        val streamReq = config.geminiDialogueRequest(
            systemPrompt = "You are a warm tutor.",
            history = listOf(
                DialogueMessage("user", "Hi"),
                DialogueMessage("assistant", "Hello!"),
            ),
        )!!
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse",
            streamReq.url.toString(),
        )
        assertEquals("AIza-gem-1", streamReq.header("x-goog-api-key"))
        assertNull(streamReq.header("Authorization"))
        val streamBody = bodyJson(streamReq)
        assertEquals(
            "You are a warm tutor.",
            streamBody["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content,
        )
        val contents = streamBody["contents"]!!.jsonArray
        assertEquals("user", contents[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("model", contents[1].jsonObject["role"]!!.jsonPrimitive.content)
        val streamGen = streamBody["generationConfig"]!!.jsonObject
        assertEquals(DialogueMaxOutput, streamGen["maxOutputTokens"]!!.jsonPrimitive.int)
        assertEquals(0, streamGen["thinkingConfig"]!!.jsonObject["thinkingBudget"]!!.jsonPrimitive.int)
        assertFalse(streamGen.containsKey("responseMimeType"))

        val analysisReq = config.geminiRequest("I goed there.", TextTask.Analysis)!!
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            analysisReq.url.toString(),
        )
        val analysisGen = bodyJson(analysisReq)["generationConfig"]!!.jsonObject
        assertEquals("application/json", analysisGen["responseMimeType"]!!.jsonPrimitive.content)
        assertEquals(0, analysisGen["thinkingConfig"]!!.jsonObject["thinkingBudget"]!!.jsonPrimitive.int)
        assertEquals(AnalysisMaxOutput, analysisGen["maxOutputTokens"]!!.jsonPrimitive.int)

        // 开启思考时分析请求不下发 thinkingBudget=0，但轻任务仍关闭思考。
        val thinkingConfig = config.copy(thinking = true)
        val thinkingAnalysisGen = bodyJson(thinkingConfig.geminiRequest("Hi", TextTask.Analysis)!!)["generationConfig"]!!.jsonObject
        assertFalse(thinkingAnalysisGen.containsKey("thinkingConfig"))
        val plainGen = bodyJson(thinkingConfig.geminiRequest("Hi", TextTask.Plain)!!)["generationConfig"]!!.jsonObject
        assertEquals(0, plainGen["thinkingConfig"]!!.jsonObject["thinkingBudget"]!!.jsonPrimitive.int)
        assertFalse(plainGen.containsKey("responseMimeType"))

        // Query 鉴权保留 ?alt=sse 并追加 key 参数。
        val queryAuthConfig = config.copy(auth = AuthSpec.query("key"))
        val queryStreamReq = queryAuthConfig.geminiDialogueRequest("Sys", listOf(DialogueMessage("user", "Hi")))!!
        assertEquals("sse", queryStreamReq.url.queryParameter("alt"))
        assertEquals("AIza-gem-1", queryStreamReq.url.queryParameter("key"))
        assertNull(queryStreamReq.header("x-goog-api-key"))
    }

    @Test
    fun `Gemini 原生流式与非流式响应跳过 thought 分段并拼接全部正文`() = runBlocking {
        val sse = listOf(
            """data: {"candidates":[{"content":{"parts":[{"thought":true,"text":"先组织一下口语回应"}]}}]}""",
            """data: {"candidates":[{"content":{"parts":[{"thought":true,"text":"再确认语调"},{"text":"Nice "}]}}]}""",
            """data: {"candidates":[{"content":{"parts":[{"text":"job!"}]}}]}""",
        ).joinToString("\n") + "\n"

        val streamClient = mockClient { req ->
            jsonOrSseResponse(req, 200, sse, "text/event-stream; charset=utf-8")
        }
        val config = TextEngineConfig.of(TextProviderCatalog.gemini, "gemini-2.5-flash", "AIza-gem-1")
        val chunks = mutableListOf<String>()
        val outcome = GeminiNativeEngine(config, streamClient).streamReply(
            systemPrompt = "Be friendly.",
            history = listOf(DialogueMessage("user", "I finished my run.")),
            onDelta = { chunks += it },
        )
        assertEquals(listOf("Nice ", "job!"), chunks)
        assertEquals(DialogueOutcome.Done("Nice job!"), outcome)

        val nonStreamPayload = """{
            "candidates": [{
                "content": {
                    "parts": [
                        {"thought": true, "text": "内部草稿"},
                        {"text": "{\"score\": 91, "},
                        {"text": "\"note\": \"用词自然\", \"vocab\": []}"}
                    ]
                }
            }]
        }"""
        val attempts = AtomicInteger(0)
        val nonStreamClient = mockClient { req ->
            if (attempts.incrementAndGet() == 1) {
                jsonOrSseResponse(req, 502, """{"error":{"message":"Bad Gateway"}}""")
            } else {
                jsonOrSseResponse(req, 200, nonStreamPayload)
            }
        }
        val analysisOutcome = GeminiNativeEngine(config, nonStreamClient).analyzeOutcome("I just wrapped up my run.", "t-2")
        assertEquals(2, attempts.get())
        assertTrue(analysisOutcome is AnalysisOutcome.Done)
        assertEquals(91, (analysisOutcome as AnalysisOutcome.Done).analysis.review.grammar.score)
    }

    @Test
    fun `TextEngineFactory 按协议路由且 Anthropic 已从目录彻底移除`() {
        assertNull(TextProviderCatalog.of("anthropic"))
        assertNull(TextProviderCatalog.catalogKeyOf("anthropic"))
        assertEquals(
            listOf("deepseek", "qwen", "gemini", "openai", "kimi", "glm", "custom"),
            TextProviderCatalog.all.map { it.id },
        )
        assertEquals(TextProtocol.OpenAiResponses, TextProviderCatalog.openai.protocol)
        assertEquals(TextProtocol.GeminiNative, TextProviderCatalog.gemini.protocol)
        assertEquals("https://api.example.com/v1/models", modelsUrl("https://api.example.com/v1/responses"))
        assertEquals("https://api.example.com/v1/models", modelsUrl("https://api.example.com/v1/responses/"))

        assertTrue(
            TextEngineFactory.create(TextEngineConfig.of(TextProviderCatalog.openai, "gpt-4o", "sk-1")) is OpenAiResponsesEngine,
        )
        assertTrue(
            TextEngineFactory.create(
                TextEngineConfig(
                    provider = TextProviderCatalog.custom,
                    model = "gpt-5",
                    endpoint = "https://gateway.example.com/v1/responses/",
                    auth = AuthSpec.bearer(),
                    apiKey = "sk-custom",
                ),
            ) is OpenAiResponsesEngine,
        )
        assertTrue(
            TextEngineFactory.create(
                TextEngineConfig(
                    provider = TextProviderCatalog.custom,
                    model = "my-chat",
                    endpoint = "https://gateway.example.com/v1",
                    auth = AuthSpec.bearer(),
                    apiKey = "sk-custom",
                ),
            ) is OpenAiCompatibleEngine,
        )
        assertTrue(
            TextEngineFactory.create(TextEngineConfig.of(TextProviderCatalog.gemini, "gemini-2.5-flash", "AIza-1")) is GeminiNativeEngine,
        )
        for (provider in listOf(
            TextProviderCatalog.deepseek,
            TextProviderCatalog.qwen,
            TextProviderCatalog.kimi,
            TextProviderCatalog.glm,
        )) {
            assertTrue(
                "${provider.id} 应走 OpenAiCompatibleEngine",
                TextEngineFactory.create(TextEngineConfig.of(provider, "m", "sk-1")) is OpenAiCompatibleEngine,
            )
        }

        // TurnAnalyzerFactory 也统一经由 TextEngineFactory 路由。
        assertTrue(
            TurnAnalyzerFactory.of(analysisOf(provider = "openai", apiKey = "sk-1", model = "gpt-4o")) is OpenAiResponsesEngine,
        )
        assertTrue(
            TurnAnalyzerFactory.of(analysisOf(provider = "gemini", apiKey = "AIza-1", model = "gemini-2.5-flash")) is GeminiNativeEngine,
        )
        assertTrue(
            TurnAnalyzerFactory.of(analysisOf(provider = "deepseek", apiKey = "sk-1", model = "deepseek-chat")) is OpenAiCompatibleEngine,
        )
    }

    @Test
    fun `ModelsJson 解析 Gemini 原生 models 列表并过滤非 generateContent 模型，Fetcher 遇 503 重试`() = runBlocking {
        val raw = """{
            "models": [
                {
                    "name": "models/gemini-2.5-flash",
                    "inputTokenLimit": 1048576,
                    "outputTokenLimit": 65536,
                    "thinking": true,
                    "supportedGenerationMethods": ["generateContent", "countTokens"]
                },
                {
                    "name": "models/text-embedding-004",
                    "inputTokenLimit": 2048,
                    "outputTokenLimit": 1,
                    "supportedGenerationMethods": ["embedContent"]
                },
                {
                    "name": "models/imagen-3.0-generate-002",
                    "inputTokenLimit": 480,
                    "outputTokenLimit": 4,
                    "supportedGenerationMethods": ["predict"]
                }
            ]
        }"""

        val parsed = ModelsJson.parse(raw)
        assertEquals(1, parsed.size)
        val flash = parsed.single()
        assertEquals("gemini-2.5-flash", flash.id)
        assertEquals(1_048_576, flash.context)
        assertEquals(65_536, flash.maxOutput)
        assertTrue(flash.thinking)

        val attempts = AtomicInteger(0)
        val fetcherClient = mockClient { req ->
            assertEquals("https://generativelanguage.googleapis.com/v1beta/models", req.url.toString())
            assertEquals("AIza-gem-1", req.header("x-goog-api-key"))
            if (attempts.incrementAndGet() == 1) {
                jsonOrSseResponse(req, 503, """{"error":{"message":"unavailable"}}""")
            } else {
                jsonOrSseResponse(req, 200, raw)
            }
        }
        val fetched = ModelCatalogFetcher(fetcherClient).models(
            TextEngineConfig.of(TextProviderCatalog.gemini, "", "AIza-gem-1"),
        )
        assertEquals(2, attempts.get())
        assertEquals(listOf("gemini-2.5-flash"), fetched?.map { it.id })
    }

    @Test
    fun `SettingsStore 无缝迁移旧 Gemini OpenAI 兼容端点与已移除的 Anthropic 选中态`() {
        val prefs: SharedPreferences =
            RuntimeEnvironment.getApplication().getSharedPreferences("native_text_migration_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        // 1. 旧版 Gemini v1beta/openai（带尾斜杠）自动迁到原生端点与 x-goog-api-key。
        val legacyGemini = AnalysisSettings(
            provider = TextProviderCatalog.GeminiId,
            saved = mapOf(
                TextProviderCatalog.GeminiId to AnalysisCredentials(
                    apiKey = "AIza-existing",
                    model = "gemini-2.5-flash",
                    endpoint = "https://generativelanguage.googleapis.com/v1beta/openai/",
                    authKind = AuthKind.Bearer,
                    authName = "Authorization",
                    authPrefix = "Bearer ",
                ),
            ),
        )
        prefs.edit().putAnalysis(legacyGemini).commit()

        val migratedGemini = readAnalysis(prefs)
        val gemCreds = migratedGemini.of(TextProviderCatalog.GeminiId)
        assertEquals("AIza-existing", gemCreds.apiKey)
        assertEquals("gemini-2.5-flash", gemCreds.model)
        assertEquals("https://generativelanguage.googleapis.com/v1beta", gemCreds.endpoint)
        assertEquals(AuthKind.Header, gemCreds.authKind)
        assertEquals("x-goog-api-key", gemCreds.authName)
        assertEquals("", gemCreds.authPrefix)

        // 2. 旧版激活 anthropic 且存在另一家有效供应商时，自动回落到有效供应商。
        prefs.edit().clear().commit()
        val withBackup = AnalysisSettings(
            provider = "anthropic",
            saved = mapOf(
                "anthropic" to AnalysisCredentials(apiKey = "sk-ant", model = "claude-sonnet-4-5"),
                "openai" to AnalysisCredentials(apiKey = "sk-openai", model = "gpt-4o"),
            ),
        )
        prefs.edit().putAnalysis(withBackup).commit()

        val fallbackToValid = readAnalysis(prefs)
        assertEquals("openai", fallbackToValid.provider)
        assertFalse(fallbackToValid.saved.containsKey("anthropic"))
        assertEquals("sk-openai", fallbackToValid.of("openai").apiKey)

        // 3. 旧版只配了 anthropic 时，优雅回落到默认 gemini 不崩溃。
        prefs.edit().clear().commit()
        val onlyAnthropic = AnalysisSettings(
            provider = "anthropic",
            saved = mapOf("anthropic" to AnalysisCredentials(apiKey = "sk-ant", model = "claude-sonnet-4-5")),
        )
        prefs.edit().putAnalysis(onlyAnthropic).commit()

        val fallbackToGemini = readAnalysis(prefs)
        assertEquals(TextProviderCatalog.GeminiId, fallbackToGemini.provider)
        assertFalse(fallbackToGemini.saved.containsKey("anthropic"))

        prefs.edit().clear().commit()
    }

    @Test
    fun `OpenAiCompatibleEngine 非流式请求遇到 503 自动重试一次并成功`() = runBlocking {
        val attempts = AtomicInteger(0)
        val client = mockClient { req ->
            if (attempts.incrementAndGet() == 1) {
                jsonOrSseResponse(req, 503, """{"error":{"message":"overloaded"}}""")
            } else {
                jsonOrSseResponse(req, 200, """{"choices":[{"message":{"content":"你好"}}]}""")
            }
        }
        val config = TextEngineConfig.of(TextProviderCatalog.deepseek, "deepseek-chat", "sk-deep")
        val translated = OpenAiCompatibleEngine(config, client).translate("Hello")

        assertEquals(2, attempts.get())
        assertEquals("你好", translated)
    }

    private fun mockClient(handler: (Request) -> Response): OkHttpClient =
        VocaNet.client(extraInterceptors = listOf(Interceptor { chain -> handler(chain.request()) }))

    private fun jsonOrSseResponse(
        request: Request,
        code: Int,
        body: String,
        mediaType: String = "application/json; charset=utf-8",
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "Error")
        .header("Content-Type", mediaType)
        .body(body.toResponseBody(mediaType.toMediaType()))
        .build()

    private fun bodyJson(request: Request): JsonObject {
        val buffer = Buffer()
        request.body?.writeTo(buffer)
        return json.parseToJsonElement(buffer.readUtf8()).jsonObject
    }
}
