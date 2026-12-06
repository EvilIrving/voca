package com.voca.speaker.data.analysis

import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.arrayField
import com.voca.speaker.data.net.boolField
import com.voca.speaker.data.net.forEachLineCancellable
import com.voca.speaker.data.net.objField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.stringField
import com.voca.speaker.data.net.useCancellable
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Gemini 原生 GenerateContent API 文本引擎。
 * 直连 :streamGenerateContent?alt=sse 与 :generateContent，避免 OpenAI 兼容层丢弃 thinkingConfig 等原生参数。
 */
class GeminiNativeEngine(
    private val config: TextEngineConfig,
    private val client: OkHttpClient = defaultEngineClient,
) : TurnAnalyzer {

    override suspend fun streamReply(
        systemPrompt: String,
        history: List<DialogueMessage>,
        onDelta: suspend (String) -> Unit,
    ): DialogueOutcome = withContext(Dispatchers.IO) {
        if (!config.ready) return@withContext DialogueOutcome.Failed("请先在设置中配置对话与分析模型")
        if (history.isEmpty()) return@withContext DialogueOutcome.Failed("对话内容为空")
        val targetUrl = config.geminiUrl(stream = true)
        if (targetUrl.toHttpUrlOrNull() != null && !VocaNet.isSafeEndpointUrl(targetUrl)) {
            return@withContext DialogueOutcome.Failed(ProviderFault.UNSAFE_ENDPOINT)
        }
        val request = config.geminiDialogueRequest(systemPrompt, history)
            ?: return@withContext DialogueOutcome.Failed(ProviderFault.Config)
        try {
            client.newCall(request).useCancellable { response ->
                if (!response.isSuccessful) {
                    val body = response.body.string()
                    DiagLog.log(TAG, "${config.provider.id} stream ${response.code}: ${body.take(240)}")
                    return@useCancellable DialogueOutcome.Failed("对话模型：${classifyTextFault(response.code, body)}")
                }
                val contentType = response.header("Content-Type").orEmpty()
                if (!contentType.contains("event-stream", ignoreCase = true) &&
                    contentType.contains("application/json", ignoreCase = true)
                ) {
                    val full = geminiReplyText(response.body.string())?.trim().orEmpty()
                    if (full.isEmpty()) return@useCancellable DialogueOutcome.Failed(ProviderFault.CHAT_EMPTY)
                    onDelta(full)
                    return@useCancellable DialogueOutcome.Done(full)
                }
                val full = StringBuilder()
                var streamError: String? = null
                response.body.source().forEachLineCancellable { line ->
                    when (val parsed = parseGeminiSseLine(line)) {
                        is SseLine.Delta -> {
                            full.append(parsed.text)
                            onDelta(parsed.text)
                        }
                        is SseLine.Error -> {
                            DiagLog.log(TAG, "${config.provider.id} sse error: ${parsed.raw.take(240)}")
                            streamError = "对话模型：${classifyTextFault(0, parsed.raw)}"
                            return@forEachLineCancellable false
                        }
                        SseLine.Done -> return@forEachLineCancellable false
                        SseLine.Skip -> Unit
                    }
                    true
                }
                val err = streamError
                if (err != null) return@useCancellable DialogueOutcome.Failed(err)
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

    override suspend fun analyzeOutcome(text: String, turnId: String, context: String?): AnalysisOutcome =
        withContext(Dispatchers.IO) {
            if (!config.ready || text.isBlank()) return@withContext AnalysisOutcome.Failed("")
            val targetUrl = config.geminiUrl(stream = false)
            if (targetUrl.toHttpUrlOrNull() != null && !VocaNet.isSafeEndpointUrl(targetUrl)) {
                return@withContext AnalysisOutcome.Failed(ProviderFault.UNSAFE_ENDPOINT)
            }
            val request = config.geminiRequest(analysisPrompt(text, context), TextTask.Analysis)
                ?: return@withContext AnalysisOutcome.Failed(ProviderFault.Config)
            val body = when (val res = postResult(request)) {
                is PostResult.Ok -> res.body
                is PostResult.Err -> return@withContext AnalysisOutcome.Failed(res.notice)
            }
            val content = geminiReplyText(body)
                ?: return@withContext AnalysisOutcome.Failed("返回格式异常，请稍后重试")
            val parsed = parseAnalysisReport(content, text, turnId)
                ?: return@withContext AnalysisOutcome.Failed("返回格式异常，请稍后重试")
            AnalysisOutcome.Done(parsed)
        }

    override suspend fun translate(text: String): String? = withContext(Dispatchers.IO) {
        if (!config.ready || text.isBlank()) return@withContext null
        val request = config.geminiRequest(translatePrompt(text), TextTask.Plain) ?: return@withContext null
        post(request)?.let(::geminiReplyText)?.trim()?.takeIf { it.isNotEmpty() }
    }

    override suspend fun name(transcript: String): String? = withContext(Dispatchers.IO) {
        if (!config.ready || transcript.isBlank()) return@withContext null
        val request = config.geminiRequest(sessionNamePrompt(transcript), TextTask.Plain) ?: return@withContext null
        post(request)
            ?.let(::geminiReplyText)
            ?.trim()
            ?.trim('"', '「', '」', '。', '\n')
            ?.takeIf { it.isNotEmpty() }
            ?.take(TextMaxNameChars)
    }

    override suspend fun memorize(memory: String, material: String): String? = withContext(Dispatchers.IO) {
        if (!config.ready || material.isBlank()) return@withContext null
        val request = config.geminiRequest(memoryPrompt(memory, material), TextTask.Plain) ?: return@withContext null
        post(request)
            ?.let(::geminiReplyText)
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

    private companion object {
        const val TAG = "GeminiNativeEngine"
    }
}

/** 拼出 Gemini 原生接口路径，摘除多余 models/ 前缀防止双层路径。 */
internal fun TextEngineConfig.geminiUrl(stream: Boolean): String {
    val base = endpoint.trimEnd('/')
    val normalizedModel = model.trim().removePrefix("models/")
    val action = if (stream) "streamGenerateContent?alt=sse" else "generateContent"
    return "$base/models/$normalizedModel:$action"
}

/** 构造 Gemini 原生非流式请求：未开启思考时显式将 thinkingBudget 置零压低延迟。 */
internal fun TextEngineConfig.geminiRequest(prompt: String, task: TextTask): Request? {
    val url = signed(geminiUrl(stream = false)) ?: return null
    val enableThinking = task.allowsThinking && thinking && modelMeta?.thinking != false
    val cap = modelMeta?.maxOutput?.takeIf { it > 0 }?.coerceAtMost(AnalysisMaxOutput) ?: AnalysisMaxOutput
    val body = buildJsonObject {
        if (task.systemPrompt.isNotBlank()) {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", task.systemPrompt) })
                }
            }
        }
        putJsonArray("contents") {
            add(buildJsonObject {
                put("role", "user")
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", promptWithinContext(prompt)) })
                }
            })
        }
        putJsonObject("generationConfig") {
            put("temperature", 0.3)
            put("maxOutputTokens", cap)
            if (task.jsonMode && provider.jsonMode) {
                put("responseMimeType", "application/json")
            }
            if (!enableThinking) {
                putJsonObject("thinkingConfig") {
                    put("thinkingBudget", 0)
                }
            }
        }
    }
    return builder(url).post(body.toString().toRequestBody(VocaNet.JSON_MEDIA_TYPE)).build()
}

/** 构造 Gemini 原生流式对话请求：将 assistant 映射为 model，且对话全程关闭思考以稳住首字延迟。 */
internal fun TextEngineConfig.geminiDialogueRequest(
    systemPrompt: String,
    history: List<DialogueMessage>,
): Request? {
    val url = signed(geminiUrl(stream = true)) ?: return null
    val kept = historyWithinContext(systemPrompt, history)
    val cap = modelMeta?.maxOutput?.takeIf { it > 0 }?.coerceAtMost(DialogueMaxOutput) ?: DialogueMaxOutput
    val body = buildJsonObject {
        if (systemPrompt.isNotBlank()) {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(buildJsonObject { put("text", systemPrompt) })
                }
            }
        }
        putJsonArray("contents") {
            kept.forEach { message ->
                add(buildJsonObject {
                    put("role", if (message.role == "user") "user" else "model")
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", message.content) })
                    }
                })
            }
        }
        putJsonObject("generationConfig") {
            put("temperature", 0.7)
            put("maxOutputTokens", cap)
            putJsonObject("thinkingConfig") {
                put("thinkingBudget", 0)
            }
        }
    }
    return builder(url)
        .header("Accept", "text/event-stream")
        .post(body.toString().toRequestBody(VocaNet.JSON_MEDIA_TYPE))
        .build()
}

/** 解析单行 Gemini SSE 帧：自动跳过 thought=true 思考分段，只向外透传正文增量。 */
internal fun parseGeminiSseLine(rawLine: String): SseLine {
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
    val delta = extractGeminiPartsText(root)
    return if (delta.isNullOrEmpty()) SseLine.Skip else SseLine.Delta(delta)
}

/** 提取 Gemini 非流式返回正文：跳过 thought=true 分段并按顺序拼接其余 text 分段。 */
internal fun geminiReplyText(raw: String): String? {
    val root = parseJsonObject(raw) ?: return null
    return extractGeminiPartsText(root)?.takeIf { it.isNotBlank() }
}

private fun extractGeminiPartsText(root: JsonObject): String? {
    val candidate = root.arrayField("candidates")?.firstOrNull() as? JsonObject ?: return null
    val parts = candidate.objField("content")?.arrayField("parts") ?: return null
    val joined = buildString {
        for (element in parts) {
            val part = element as? JsonObject ?: continue
            if (part.boolField("thought") == true) continue
            part.stringField("text")?.let(::append)
        }
    }
    return joined.takeIf { it.isNotEmpty() }
}
