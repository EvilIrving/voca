package com.voca.speaker.data.analysis

import com.voca.speaker.domain.AuthKind
import com.voca.speaker.domain.analysisOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 请求装配的断言：预设、端点、三种鉴权、探针判定与思考参数。
 * 模型元数据一律由用例自己给，目录不再带种子。全程不发请求，只看拼出来的 Request。
 */
class TextEngineRequestTest {

    private val reasoning = TextModel(
        id = "deepseek-reasoner",
        thinking = true,
        defaultEffort = "high",
        effortLevels = listOf("low", "medium", "high"),
    )

    private val plain = TextModel(id = "deepseek-chat")

    @Test
    fun `目录只带端点与鉴权，不带模型种子`() {
        val provider = TextProviderCatalog.deepseek

        assertEquals("https://api.deepseek.com/v1", provider.endpoint)
        assertEquals("Bearer ", provider.auth.prefix)
        assertTrue("模型清单只从缓存来", TextProviderCatalog.all.all { it.models.isEmpty() })
    }

    @Test
    fun `选了哪家就走哪家，与模型 id 属于谁的清单无关`() {
        val settings = analysisOf(
            apiKey = "sk-deep",
            model = "gemini-flash-latest",
            provider = TextProviderCatalog.deepseek.id,
        )
        val config = TextEngineConfig.of(settings)

        assertEquals("deepseek", config.provider.id)
        assertEquals("https://api.deepseek.com/v1/chat/completions", config.chatUrl)
        assertEquals("Bearer sk-deep", config.authHeader()?.second)
    }

    @Test
    fun `清单里的元数据按模型 id 挂到请求配置上`() {
        val settings = analysisOf(
            apiKey = "sk-deep",
            model = "deepseek-reasoner",
            provider = TextProviderCatalog.deepseek.id,
            thinking = true,
        )
        val config = TextEngineConfig.of(settings, listOf(reasoning, plain))

        assertEquals(reasoning, config.modelMeta)
        val body = Json.parseToJsonElement(bodyOf(config.request("hi", TextTask.Analysis)!!)).jsonObject
        assertEquals("high", body["reasoning_effort"]!!.jsonPrimitive.content)
    }

    @Test
    fun `会话名的请求也走配置里的端点与鉴权`() {
        val settings = analysisOf(
            apiKey = "sk-kimi",
            model = "kimi-k2",
            provider = TextProviderCatalog.kimi.id,
        )
        val config = TextEngineConfig.of(settings)
        val request = config.request(sessionNamePrompt("学生：hi\n助教：hello"), TextTask.Plain)!!

        assertEquals("https://api.moonshot.cn/v1/chat/completions", request.url.toString())
        assertEquals("Bearer sk-kimi", request.header("Authorization"))
        val body = Json.parseToJsonElement(bodyOf(request)).jsonObject
        assertEquals("kimi-k2", body["model"]!!.jsonPrimitive.content)
        assertNull("取名只需要一段自由文本，不开 JSON 模式", body["response_format"])
    }

    @Test
    fun `三种鉴权各落各处`() {
        val bearer = TextEngineConfig.of(TextProviderCatalog.deepseek, "deepseek-chat", "sk-1")
        val header = TextEngineConfig.of(TextProviderCatalog.gemini, "gemini-2.5-flash", "sk-2")
        val custom = TextEngineConfig(
            provider = TextProviderCatalog.custom,
            model = "local",
            endpoint = "https://llm.example.com/v1",
            auth = AuthSpec.query("api_key"),
            apiKey = "sk-3",
        )

        assertEquals("Bearer sk-1", bearer.authHeader()?.second)
        assertEquals("x-goog-api-key", header.authHeader()?.first)
        assertEquals("sk-2", header.authHeader()?.second)
        assertNull(custom.authHeader())
        assertEquals("sk-3", custom.signed(custom.chatUrl)?.queryParameter("api_key"))
        assertNull(bearer.signed(bearer.chatUrl)?.queryParameter("api_key"))
    }

    @Test
    fun `自定义附加头随请求带上且禁用 jsonMode 时不发 response_format`() {
        val customNoJson = TextProviderCatalog.custom.copy(
            endpoint = "https://llm.example.com/v1",
            auth = AuthSpec.header("x-api-key"),
            headers = mapOf("x-api-version" to "2026-01"),
            jsonMode = false,
        )
        val config = TextEngineConfig.of(customNoJson, "custom-chat", "sk-2")
        val request = config.request("hi", TextTask.Analysis)!!

        assertEquals("2026-01", request.header("x-api-version"))
        assertEquals("sk-2", request.header("x-api-key"))
        assertFalse("禁了 jsonMode 就不发 response_format", bodyOf(request).contains("response_format"))
    }

    @Test
    fun `结构化输出按供应商能力加`() {
        val deepseek = TextEngineConfig.of(TextProviderCatalog.deepseek, "deepseek-chat", "sk-1")
        val body = Json.parseToJsonElement(bodyOf(deepseek.request("hi", TextTask.Analysis)!!)).jsonObject

        assertEquals("deepseek-chat", body["model"]!!.jsonPrimitive.content)
        assertEquals("json_object", body["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `思考参数只在模型支持且开关打开时启用，关闭时按供应商显式关思考`() {
        val on = TextEngineConfig.of(
            TextProviderCatalog.deepseek,
            "deepseek-reasoner",
            "sk-1",
            thinking = true,
            meta = reasoning,
        )
        val chat = TextEngineConfig.of(
            TextProviderCatalog.deepseek,
            "deepseek-chat",
            "sk-1",
            thinking = true,
            meta = plain,
        )
        val off = TextEngineConfig.of(
            TextProviderCatalog.deepseek,
            "deepseek-reasoner",
            "sk-1",
            thinking = false,
            meta = reasoning,
        )

        val onBody = Json.parseToJsonElement(bodyOf(on.request("hi", TextTask.Analysis)!!)).jsonObject
        val chatBody = Json.parseToJsonElement(bodyOf(chat.request("hi", TextTask.Analysis)!!)).jsonObject
        val offBody = Json.parseToJsonElement(bodyOf(off.request("hi", TextTask.Analysis)!!)).jsonObject

        assertEquals("enabled", onBody["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("disabled", chatBody["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("disabled", offBody["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `没有元数据时退回开关式思考，不带档位`() {
        val config = TextEngineConfig.of(TextProviderCatalog.deepseek, "deepseek-chat", "sk-1", thinking = true)
        val body = bodyOf(config.request("hi", TextTask.Analysis)!!)

        assertTrue(body.contains("thinking"))
        assertFalse("清单没到位就不猜档位", body.contains("reasoning_effort"))
    }

    @Test
    fun `自定义端点的完整地址不再拼二级路径`() {
        val config = TextEngineConfig(
            provider = TextProviderCatalog.custom,
            model = "local",
            endpoint = "https://llm.example.com/v1/chat/completions",
            auth = AuthSpec.bearer(),
            apiKey = "sk-3",
        )

        assertEquals("https://llm.example.com/v1/chat/completions", config.chatUrl)
        assertEquals("https://llm.example.com/v1/models", modelsUrl(config.endpoint))
        assertFalse(bodyOf(config.request("hi", TextTask.Analysis)!!).contains("max_tokens"))
    }

    @Test
    fun `设置里的自定义鉴权压过目录默认值`() {
        val settings = analysisOf(
            apiKey = "sk-9",
            model = "local",
            provider = TextProviderCatalog.CustomId,
            endpoint = "https://llm.example.com/v1",
            authKind = AuthKind.Header,
            authName = "X-Auth",
            authPrefix = "Token ",
        )
        val config = TextEngineConfig.of(settings)

        assertEquals("https://llm.example.com/v1/chat/completions", config.chatUrl)
        assertEquals("X-Auth" to "Token sk-9", config.authHeader())
    }

    @Test
    fun `没填自定义项时回落到目录默认`() {
        val settings = analysisOf(apiKey = "sk-gem", model = "gemini-flash-latest")
        val config = TextEngineConfig.of(settings)

        assertEquals("gemini", config.provider.id)
        assertEquals(TextProtocol.GeminiNative, config.provider.protocol)
        assertEquals("https://generativelanguage.googleapis.com/v1beta", config.endpoint)
        assertEquals("x-goog-api-key" to "sk-gem", config.authHeader())
    }

    @Test
    fun `轻任务强制关闭思考且不用 JSON 系统提示`() {
        val config = TextEngineConfig.of(
            TextProviderCatalog.deepseek,
            "deepseek-reasoner",
            "sk-1",
            thinking = true,
            meta = reasoning,
        )
        val plain = Json.parseToJsonElement(bodyOf(config.request("翻译这句话", TextTask.Plain)!!)).jsonObject
        val systemText = plain["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content

        assertEquals("disabled", plain["thinking"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertFalse("轻任务不能带 reasoning_effort", plain.containsKey("reasoning_effort"))
        assertFalse("轻任务不能开 json_object", plain.containsKey("response_format"))
        assertFalse("轻任务系统提示不能要求只输出 JSON", systemText.contains("只输出调用方要求的 JSON"))
    }

    @Test
    fun `分析提示词带上上一句助教语境、不限语法点评字数并允许简单句空生词`() {
        val prompt = analysisPrompt("Yes, I did.", context = "Did you finish the book?")

        assertTrue(prompt.contains("助教上一句：Did you finish the book?"))
        assertTrue(prompt.contains("学生原句：Yes, I did."))
        assertTrue(prompt.contains("不限制字数"))
        assertFalse(prompt.contains("不超过二十字"))
        assertTrue(prompt.contains("空数组"))
        assertTrue(prompt.contains("语块"))
        assertTrue(prompt.contains("register"))
        assertTrue(prompt.contains("严禁为了显得高级而堆砌生僻词"))
    }

    private fun bodyOf(request: Request): String {
        val buffer = Buffer()
        request.body?.writeTo(buffer)
        return buffer.readUtf8()
    }
}
