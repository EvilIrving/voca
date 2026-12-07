package com.voca.speaker.data.analysis

import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.arrayField
import com.voca.speaker.data.net.forEachLineCancellable
import com.voca.speaker.data.net.objField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.stringField
import com.voca.speaker.data.net.useCancellable
import com.voca.speaker.domain.AnalysisCredentials
import com.voca.speaker.domain.AnalysisSettings
import com.voca.speaker.domain.AuthKind
import com.voca.speaker.domain.MemoryMaxChars
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** 估算窗口时一个 token 折两字符，中英混说偏保守，宁可少裁不裁过头。 */
internal const val CharsPerToken = 2

/** 一份分析报告加三条词卡不到一千 token，译文与取名更短，四千已绰绰有余。 */
internal const val AnalysisMaxOutput = 4_096

/** 口语回复固定两到四句话，上限 512 token 足够覆盖完整回应又防止长篇大论。 */
internal const val DialogueMaxOutput = 512

/** 会话短语上限：截在十二字内避免侧边栏标题折行。 */
internal const val TextMaxNameChars = 12

/** 多轮对话最多保留最近 24 条消息（12 个来回），超出窗口时按字符预算继续裁。 */
private const val DialogueMaxMessages = 24
private const val DialogueFallbackChars = 12_000

/**
 * 文本引擎的两类任务：结构化分析允许按用户开关开启思考并要求 JSON；
 * 译文、会话命名与记忆合并属于纯文本轻任务，强制关闭思考且不使用 JSON 系统提示。
 */
internal enum class TextTask(
    val systemPrompt: String,
    val jsonMode: Boolean,
    val allowsThinking: Boolean,
) {
    Analysis(
        systemPrompt = "你是英语口语教练，只输出调用方要求的 JSON，不输出解释、代码块标记或多余字段。",
        jsonMode = true,
        allowsThinking = true,
    ),
    Plain(
        systemPrompt = "你是英语口语助手，只输出要求的正文本身，不要 JSON、引号、代码块或多余解释。",
        jsonMode = false,
        allowsThinking = false,
    ),
}

internal val defaultEngineClient: OkHttpClient by lazy {
    VocaNet.client(connectSec = 8, readSec = 45, writeSec = 30)
}

/**
 * 一次文本请求需要的全部参数。供应商差异只落在端点、鉴权与请求体的可选段上，
 * 管道里没有按供应商名字分叉的代码。modelMeta 是清单缓存里这一条模型的元数据，
 * 没带就按未知处理：思考参数退成开关式，输出上限与输入窗口都不裁。
 */
data class TextEngineConfig(
    val provider: TextProvider,
    val model: String,
    val endpoint: String,
    val auth: AuthSpec,
    val apiKey: String,
    val thinking: Boolean = false,
    val headers: Map<String, String> = provider.headers,
    val modelMeta: TextModel? = null,
) {
    val chatUrl: String get() = appendPath(endpoint, "chat/completions")
    val responsesUrl: String get() = appendPath(endpoint, "responses")

    /** 模型名空着不是一条能发的请求，边界只在这里判一次。 */
    val ready: Boolean get() = apiKey.isNotBlank() && endpoint.isNotBlank() && model.isNotBlank()

    companion object {
        fun of(
            provider: TextProvider,
            model: String,
            apiKey: String,
            thinking: Boolean = false,
            meta: TextModel? = null,
        ): TextEngineConfig = TextEngineConfig(
            provider = provider,
            model = model.ifBlank { meta?.id.orEmpty() },
            endpoint = provider.endpoint,
            auth = provider.auth,
            apiKey = apiKey,
            thinking = thinking,
            modelMeta = meta,
        )

        /** 设置页的设置是唯一来源：供应商、端点、鉴权、思考参数都从这里进管道。 */
        fun of(settings: AnalysisSettings, models: List<TextModel> = emptyList()): TextEngineConfig {
            val provider = TextProviderCatalog.of(settings.provider) ?: TextProviderCatalog.gemini
            val model = settings.model.ifBlank { models.firstOrNull()?.id.orEmpty() }
            return TextEngineConfig(
                provider = provider,
                model = model,
                endpoint = settings.endpoint.ifBlank { provider.endpoint },
                auth = settings.authSpec(provider),
                apiKey = settings.apiKey,
                thinking = settings.thinking,
                modelMeta = models.firstOrNull { it.id == model },
            )
        }
    }
}

/** 自定义端点手填的鉴权压过供应商默认值，没填的那一段继续用目录里的。 */
internal fun AnalysisSettings.authSpec(provider: TextProvider): AuthSpec = active.authSpec(provider)

/** 同一套判定按供应商名下的那一格来一次，拉清单时不必先把设置切成那一家。 */
internal fun AnalysisCredentials.authSpec(provider: TextProvider): AuthSpec = when (authKind) {
    null -> provider.auth
    AuthKind.Bearer -> AuthSpec.bearer()
    AuthKind.Header -> AuthSpec.header(
        name = authName.ifBlank { provider.auth.name },
        prefix = authPrefix,
    )
    AuthKind.Query -> AuthSpec.query(authName.ifBlank { "key" })
}

/**
 * 请求体：系统提示、JSON 输出、思考段、输出上限与输入窗口由 [TextTask] 与模型元数据共同决定。
 * 轻任务（译文、取名、记忆）走 [TextTask.Plain]，绝不带 JSON 指令也不消耗思考额度。
 */
internal fun TextEngineConfig.request(prompt: String, task: TextTask): Request? {
    val url = signed(chatUrl) ?: return null
    val body = buildJsonObject {
        put("model", model)
        putJsonArray("messages") {
            add(buildJsonObject {
                put("role", "system")
                put("content", task.systemPrompt)
            })
            add(buildJsonObject {
                put("role", "user")
                put("content", promptWithinContext(prompt))
            })
        }
        put("temperature", 0.3)
        put("stream", false)
        if (maxOutputTokens > 0) put("max_tokens", maxOutputTokens)
        if (task.jsonMode && provider.jsonMode) {
            putJsonObject("response_format") { put("type", "json_object") }
        }
        if (task.allowsThinking && thinking && modelMeta?.thinking != false) {
            when (provider.thinkingOff) {
                ThinkingOffMode.EnableThinkingFalse -> put("enable_thinking", true)
                ThinkingOffMode.ThinkingDisabled, ThinkingOffMode.None -> {
                    putJsonObject("thinking") { put("type", "enabled") }
                    modelMeta?.effort?.let { put("reasoning_effort", it) }
                }
            }
        } else {
            putThinkingOff(provider.thinkingOff)
        }
    }
    return builder(url).post(body.toString().toRequestBody(VocaNet.JSON_MEDIA_TYPE)).build()
}

private fun JsonObjectBuilder.putThinkingOff(mode: ThinkingOffMode) {
    when (mode) {
        ThinkingOffMode.None -> Unit
        ThinkingOffMode.ThinkingDisabled -> putJsonObject("thinking") { put("type", "disabled") }
        ThinkingOffMode.EnableThinkingFalse -> put("enable_thinking", false)
    }
}

/** 输出上限只认清单里的 maxOutput，没同步到就不带，交给服务端默认值。 */
internal val TextEngineConfig.maxOutputTokens: Int
    get() = modelMeta?.maxOutput?.takeIf { it > 0 }?.coerceAtMost(AnalysisMaxOutput) ?: 0

/**
 * 输入按窗口裁剪：窗口先扣掉输出预留，再按两字符一 token 保守折算成字符数。
 * 窗口未知就不裁；分析与译文的提示只有几百字符，会撞上限的只有整段对话取名的材料。
 */
internal fun TextEngineConfig.promptWithinContext(prompt: String): String {
    val context = modelMeta?.context?.takeIf { it > 0 } ?: return prompt
    val budget = (context - maxOutputTokens).coerceAtLeast(context / 2) * CharsPerToken
    return if (prompt.length <= budget) prompt else prompt.take(budget)
}

/**
 * 口语对话流式请求：纯文本自然交流，强制关闭思考与 JSON 模式，stream = true。
 * 历史消息按上下文预算从最新往前裁剪，保证长会话响应稳定且不超窗口。
 */
internal fun TextEngineConfig.dialogueRequest(
    systemPrompt: String,
    history: List<DialogueMessage>,
): Request? {
    val url = signed(chatUrl) ?: return null
    val kept = historyWithinContext(systemPrompt, history)
    val body = buildJsonObject {
        put("model", model)
        putJsonArray("messages") {
            if (systemPrompt.isNotBlank()) {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
            }
            kept.forEach { message ->
                add(buildJsonObject {
                    put("role", message.role)
                    put("content", message.content)
                })
            }
        }
        put("temperature", 0.7)
        put("stream", true)
        putThinkingOff(provider.thinkingOff)
        val cap = modelMeta?.maxOutput?.takeIf { it > 0 }?.coerceAtMost(DialogueMaxOutput) ?: DialogueMaxOutput
        put("max_tokens", cap)
    }
    return builder(url)
        .header("Accept", "text/event-stream")
        .post(body.toString().toRequestBody(VocaNet.JSON_MEDIA_TYPE))
        .build()
}

internal fun TextEngineConfig.historyWithinContext(
    systemPrompt: String,
    history: List<DialogueMessage>,
): List<DialogueMessage> {
    val valid = history.filter { it.content.isNotBlank() }.takeLast(DialogueMaxMessages)
    if (valid.isEmpty()) return emptyList()
    val totalCharsBudget = modelMeta?.context?.takeIf { it > 0 }?.let { context ->
        (context - DialogueMaxOutput).coerceAtLeast(context / 2) * CharsPerToken
    } ?: DialogueFallbackChars
    var remaining = (totalCharsBudget - systemPrompt.length).coerceAtLeast(1_024)
    val kept = mutableListOf<DialogueMessage>()
    for (message in valid.asReversed()) {
        if (kept.isNotEmpty() && message.content.length > remaining) break
        kept.add(0, message)
        remaining -= message.content.length
    }
    return kept
}

internal sealed interface SseLine {
    data class Delta(val text: String) : SseLine
    data class Error(val raw: String) : SseLine
    data object Done : SseLine
    data object Skip : SseLine
}

/** 解析单行 OpenAI 兼容 SSE 帧：安全向下转型规避 JsonNull 崩流，并识别流内 error 帧。 */
internal fun parseSseLine(rawLine: String): SseLine {
    val line = rawLine.trim()
    if (!line.startsWith("data:")) return SseLine.Skip
    val payload = line.removePrefix("data:").trim()
    if (payload.isEmpty()) return SseLine.Skip
    if (payload == "[DONE]") return SseLine.Done
    val root = parseJsonObject(payload) ?: return SseLine.Skip
    val error = root["error"]
    if (error != null && error !is JsonNull) {
        return SseLine.Error(payload)
    }
    val choice = root.arrayField("choices")?.firstOrNull() as? JsonObject ?: return SseLine.Skip
    val deltaObj = choice.objField("delta") ?: return SseLine.Skip
    val delta = deltaObj.stringField("content")
    return if (delta.isNullOrEmpty()) SseLine.Skip else SseLine.Delta(delta)
}

/** 清单请求：带该供应商自己的密钥取 GET /models，没有密钥时拼不出签过名的地址。 */
internal fun TextEngineConfig.modelsRequest(): Request? {
    val url = signed(modelsUrl(endpoint)) ?: return null
    return builder(url).get().build()
}

internal fun TextEngineConfig.builder(url: HttpUrl): Request.Builder {
    val builder = Request.Builder().url(url)
    headers.forEach { (name, value) -> builder.header(name, value) }
    authHeader()?.let { (name, value) -> builder.header(name, value) }
    return builder
}

/** Query 鉴权把密钥拼在地址上，其余两种走头部；同时拦截非 HTTPS 自定义地址。 */
internal fun TextEngineConfig.signed(raw: String): HttpUrl? {
    if (!VocaNet.isSafeEndpointUrl(raw)) return null
    val url = raw.toHttpUrlOrNull() ?: return null
    if (auth.kind != AuthKind.Query) return url
    return url.newBuilder().addQueryParameter(auth.name.ifBlank { "key" }, apiKey).build()
}

internal fun TextEngineConfig.authHeader(): Pair<String, String>? = when (auth.kind) {
    AuthKind.Bearer -> (auth.name.ifBlank { "Authorization" }) to (auth.prefix.ifBlank { "Bearer " } + apiKey)
    AuthKind.Header -> (auth.name.ifBlank { "x-api-key" }) to (auth.prefix + apiKey)
    AuthKind.Query -> null
}

/**
 * 一套 OpenAI 兼容的文本管道，六家预置供应商与自定义端点共用。
 * 分析、译文与会话名都从这里出，供应商差异只存在配置里。
 */
class OpenAiCompatibleEngine(
    private val config: TextEngineConfig,
    private val client: OkHttpClient = defaultEngineClient,
    private val onResponse: ((Response) -> Unit)? = null,
    private val onSseComment: ((String) -> Unit)? = null,
) : TurnAnalyzer {

    override suspend fun streamReply(
        systemPrompt: String,
        history: List<DialogueMessage>,
        onDelta: suspend (String) -> Unit,
    ): DialogueOutcome = withContext(Dispatchers.IO) {
        if (!config.ready) return@withContext DialogueOutcome.Failed("请先在设置中配置对话与分析模型")
        if (history.isEmpty()) return@withContext DialogueOutcome.Failed("对话内容为空")
        val chatUrl = config.chatUrl
        if (chatUrl.toHttpUrlOrNull() != null && !VocaNet.isSafeEndpointUrl(chatUrl)) {
            return@withContext DialogueOutcome.Failed(ProviderFault.UNSAFE_ENDPOINT)
        }
        val request = config.dialogueRequest(systemPrompt, history)
            ?: return@withContext DialogueOutcome.Failed(ProviderFault.Config)
        try {
            client.newCall(request).useCancellable { response ->
                onResponse?.invoke(response)
                if (!response.isSuccessful) {
                    val body = response.body.string()
                    DiagLog.log(TAG, "${config.provider.id} stream ${response.code}: ${body.take(240)}")
                    return@useCancellable DialogueOutcome.Failed("对话模型：${textFault(response.code, body)}")
                }
                val contentType = response.header("Content-Type").orEmpty()
                if (!contentType.contains("event-stream", ignoreCase = true) &&
                    contentType.contains("application/json", ignoreCase = true)
                ) {
                    val full = replyText(response.body.string())?.trim().orEmpty()
                    if (full.isEmpty()) return@useCancellable DialogueOutcome.Failed(ProviderFault.CHAT_EMPTY)
                    onDelta(full)
                    return@useCancellable DialogueOutcome.Done(full)
                }
                val full = StringBuilder()
                var doneSeen = false
                var streamError: String? = null
                response.body.source().forEachLineCancellable { line ->
                    val trimmed = line.trim()
                    if (trimmed.startsWith(":")) {
                        onSseComment?.invoke(trimmed.removePrefix(":").trim())
                        return@forEachLineCancellable true
                    }
                    if (doneSeen) return@forEachLineCancellable true
                    when (val parsed = parseSseLine(line)) {
                        is SseLine.Delta -> {
                            full.append(parsed.text)
                            onDelta(parsed.text)
                        }
                        is SseLine.Error -> {
                            DiagLog.log(TAG, "${config.provider.id} sse error: ${parsed.raw.take(240)}")
                            streamError = "对话模型：${textFault(0, parsed.raw)}"
                            return@forEachLineCancellable false
                        }
                        SseLine.Done -> {
                            // 托管流在 [DONE] 后附带 : voca-credits=... 注释行，需读到流尾以同步最新额度。
                            if (onSseComment == null) return@forEachLineCancellable false
                            doneSeen = true
                        }
                        SseLine.Skip -> Unit
                    }
                    true
                }
                val err = streamError
                if (err != null) {
                    return@useCancellable DialogueOutcome.Failed(err)
                }
                val text = full.toString().trim()
                if (text.isEmpty()) {
                    DialogueOutcome.Failed(ProviderFault.CHAT_EMPTY)
                } else {
                    DialogueOutcome.Done(text)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagLog.log(TAG, "${config.provider.id} stream failed: ${e.message}")
            DialogueOutcome.Failed(ProviderFault.classifyException(e, ProviderFault.NETWORK_FAILED, ProviderFault.CHAT_FAILED))
        }
    }

    override suspend fun analyze(text: String, turnId: String, context: String?): TurnAnalysis? =
        (analyzeOutcome(text, turnId, context) as? AnalysisOutcome.Done)?.analysis

    override suspend fun analyzeOutcome(text: String, turnId: String, context: String?): AnalysisOutcome = withContext(Dispatchers.IO) {
        if (!config.ready || text.isBlank()) return@withContext AnalysisOutcome.Failed("")
        val chatUrl = config.chatUrl
        if (chatUrl.toHttpUrlOrNull() != null && !VocaNet.isSafeEndpointUrl(chatUrl)) {
            return@withContext AnalysisOutcome.Failed(ProviderFault.UNSAFE_ENDPOINT)
        }
        val request = config.request(analysisPrompt(text, context), TextTask.Analysis)
            ?: return@withContext AnalysisOutcome.Failed(ProviderFault.Config)
        val body = when (val res = postResult(request)) {
            is PostResult.Ok -> res.body
            is PostResult.Err -> return@withContext AnalysisOutcome.Failed(res.notice)
        }
        val content = replyText(body)
            ?: return@withContext AnalysisOutcome.Failed("返回格式异常，请稍后重试")
        val parsed = parseAnalysisReport(content, text, turnId)
            ?: return@withContext AnalysisOutcome.Failed("返回格式异常，请稍后重试")
        AnalysisOutcome.Done(parsed)
    }

    override suspend fun translate(text: String): String? = withContext(Dispatchers.IO) {
        if (!config.ready || text.isBlank()) return@withContext null
        val request = config.request(translatePrompt(text), TextTask.Plain) ?: return@withContext null
        post(request)?.let { replyText(it) }?.trim()?.takeIf { it.isNotEmpty() }
    }

    override suspend fun name(transcript: String): String? = withContext(Dispatchers.IO) {
        if (!config.ready || transcript.isBlank()) return@withContext null
        val request = config.request(sessionNamePrompt(transcript), TextTask.Plain) ?: return@withContext null
        post(request)
            ?.let { replyText(it) }
            ?.trim()
            ?.trim('"', '「', '」', '。', '\n')
            ?.takeIf { it.isNotEmpty() }
            ?.take(TextMaxNameChars)
    }

    override suspend fun memorize(memory: String, material: String): String? = withContext(Dispatchers.IO) {
        if (!config.ready || material.isBlank()) return@withContext null
        val request = config.request(memoryPrompt(memory, material), TextTask.Plain) ?: return@withContext null
        // 收不收由 admitMemory 一处定，这里只把包装、围栏与引号拆掉，不自己判长短。
        post(request)
            ?.let { replyText(it) }
            ?.let(::parseMemory)
            ?.trim('"', '「', '」', '\n', '`')
            ?.takeIf { it.isNotEmpty() }
    }

    private suspend fun post(request: Request): String? = (postResult(request) as? PostResult.Ok)?.body

    private suspend fun postResult(request: Request): PostResult = try {
        VocaNet.withRetry(
            maxAttempts = 2,
            shouldRetry = { it is IOException || it is TransientHttpException },
        ) {
            client.newCall(request).useCancellable { response ->
                onResponse?.invoke(response)
                val body = response.body.string()
                when {
                    response.isSuccessful -> PostResult.Ok(body)
                    isTransientHttpStatus(response.code) -> {
                        DiagLog.log(TAG, "${config.provider.id} transient ${response.code}: ${body.take(200)}")
                        throw TransientHttpException(response.code, body)
                    }
                    else -> {
                        DiagLog.log(TAG, "${config.provider.id} ${response.code}: ${body.take(200)}")
                        PostResult.Err(classifyTextFault(response.code, body))
                    }
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: TransientHttpException) {
        PostResult.Err(classifyTextFault(e.code, e.responseBody))
    } catch (e: Exception) {
        DiagLog.log(TAG, "${config.provider.id} request failed: ${e.message}")
        PostResult.Err(ProviderFault.classifyException(e))
    }

    private sealed interface PostResult {
        data class Ok(val body: String) : PostResult
        data class Err(val notice: String) : PostResult
    }

    private fun textFault(code: Int, body: String): String = classifyTextFault(code, body)

    private companion object {
        const val TAG = "OpenAiCompatibleEngine"
    }
}

/**
 * 组装入口：设置页的文本分析设置加该模型在清单缓存里的元数据换成一台引擎。
 * 清单可以不给，那样请求只按设置的开关发思考参数，不带上限与档位。
 */
object TurnAnalyzerFactory {
    fun of(settings: AnalysisSettings, models: List<TextModel> = emptyList()): TurnAnalyzer =
        TextEngineFactory.create(TextEngineConfig.of(settings, models))
}

/**
 * 分析提示词。附带上一句助教提问供语境对齐；vocab 只收值得积累的新表达，极简寒暄允许空数组。
 * highlight 必须能在 example 里原样找到，否则词卡上的陶土高亮标不出来。
 */
internal fun analysisPrompt(text: String, context: String? = null): String {
    val prior = context?.trim()?.takeIf { it.isNotEmpty() }
    val dialogue = if (prior == null) "学生原句：$text" else "助教上一句：$prior\n学生原句：$text"
    return """
    学生说了一句话，可能中英混说。结合语境只输出一个 JSON 对象。

    硬性要求：
    1. vocab 最多三条，优先收录本轮值得主动积累的高频、现代、可跨场景迁移的英文语块（整块搭配或可替换表达框架）及学生用中文表达对应的自然英文语块；不收录生僻俚语、过时习语或极低频难词；若整句只是极简寒暄且没有值得收录的新表达，vocab 返回空数组 []。
    2. 学生用中文说的部分，把最自然的英文语块收进 vocab。
    3. 每条 highlight 必须是同一条 example 的子串，逐字一致；register 填 口语、中性 或 正式 之一。
    4. phonetic 写在两个斜杠之间，meaning 用中文，只写释义本身，不加括号注释，不写语体、场景与用法说明。
    5. idiomatic 给母语者日常最自然的口语说法；advanced 给更精准凝练的自然母语表达，严禁为了显得高级而堆砌生僻词或不自然的书面语。
    6. note 用通俗中文把本轮的语法与表达问题讲清楚，不限制字数：结合具体生活画面与搭配直觉指出哪里不准确或不地道、为什么改成改写句更自然以及背后的用法规律，不用枯燥术语堆砌；如果原句本身已经准确自然，直接肯定其表达即可，不必强行纠错。

    {"score": 0 到 100 的整数,
     "note": "通俗清晰的中文语法与表达讲解，讲透画面感、搭配习惯与改法原因，不限制字数",
     "idiomatic": {"text": "母语者日常会这么说的英文", "gloss": "对应中文"},
     "advanced": {"text": "更精准凝练的自然英文说法", "gloss": "对应中文"},
     "vocab": [{"word": "高频可迁移语块或核心词", "phonetic": "/音标/", "meaning": "中文释义",
                "example": "含该语块的英文例句", "highlight": "example 里要突出的片段",
                "register": "口语/中性/正式"}]}

    $dialogue
""".trimIndent()
}

internal fun translatePrompt(text: String): String = """
    把下面这句话译成自然的中文，只输出译文，不要引号，不要解释：
    $text
""".trimIndent()

/** 取名只要一个短语，材料是整段对话，不走结构化解析。 */
internal fun sessionNamePrompt(transcript: String): String = """
    给下面这段英语口语练习取一个能指认内容的中文短语，不超过十个字，只输出短语本身，不要引号，不要解释：
    $transcript
""".trimIndent()

/**
 * 记忆维护的提示词。这一段是产品机制的一部分，不跟角色提示词走、不进设置页：
 * 记忆怎么合并、什么该留、留多长都由这里定；设置页能改的是角色提示词与记忆正文本身。
 */
internal fun memoryPrompt(memory: String, material: String): String = """
    你在维护一场英语口语练习的记忆。下面是现在的记忆与刚刚发生的一轮对话。
    把这一轮的新内容并进记忆，只输出改写后的记忆正文。

    硬性要求：
    1. 输出的是整段记忆，不是追加的片段；不写标题、编号、条目、时间戳，也不写修改说明。
    2. 被新内容推翻的说法直接改写或删掉，前后矛盾时以最近一次为准。
    3. 只留后面还用得上的事：身份、当前口语水平、想练的方向、提过的人与地点、正在准备的事，以及评测暴露出的高频语法弱项、高频音素偏误、容易混淆的时态或搭配和卡住过的语块；如果对方后续已经稳定用对之前出错的语法点、音素或语块，就把旧毛病删掉或更新为已掌握。
    4. 用连贯的中文叙述，不分行，不超过 $MemoryMaxChars 个字符。
    5. 只给正文本身，不要 JSON、不要字段名、不要引号，也不要代码块围栏。

    现在的记忆：
    $memory

    刚刚这一轮：
    $material
""".trimIndent()
