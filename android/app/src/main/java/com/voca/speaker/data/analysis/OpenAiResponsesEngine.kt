package com.voca.speaker.data.analysis

import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.arrayField
import com.voca.speaker.data.net.forEachLineCancellable
import com.voca.speaker.data.net.nonBlankStringField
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
 * OpenAI 原生 Responses API（POST /responses）文本引擎。
 * 强制关闭服务端持久化（store=false），保证口语对话与分析内容只留在用户本机。
 */
class OpenAiResponsesEngine(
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
        val targetUrl = config.responsesUrl
        if (targetUrl.toHttpUrlOrNull() != null && !VocaNet.isSafeEndpointUrl(targetUrl)) {
            return@withContext DialogueOutcome.Failed(ProviderFault.UNSAFE_ENDPOINT)
        }
        val request = config.responsesDialogueRequest(systemPrompt, history)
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
                    val full = responsesReplyText(response.body.string())?.trim().orEmpty()
                    if (full.isEmpty()) return@useCancellable DialogueOutcome.Failed(ProviderFault.CHAT_EMPTY)
                    onDelta(full)
                    return@useCancellable DialogueOutcome.Done(full)
                }
                val full = StringBuilder()
                var streamError: String? = null
                response.body.source().forEachLineCancellable { line ->
                    when (val parsed = parseResponsesSseLine(line)) {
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
            val targetUrl = config.responsesUrl
            if (targetUrl.toHttpUrlOrNull() != null && !VocaNet.isSafeEndpointUrl(targetUrl)) {
                return@withContext AnalysisOutcome.Failed(ProviderFault.UNSAFE_ENDPOINT)
            }
            val request = config.responsesRequest(analysisPrompt(text, context), TextTask.Analysis)
                ?: return@withContext AnalysisOutcome.Failed(ProviderFault.Config)
            val body = when (val res = postResult(request)) {
                is PostResult.Ok -> res.body
                is PostResult.Err -> return@withContext AnalysisOutcome.Failed(res.notice)
            }
            val content = responsesReplyText(body)
                ?: return@withContext AnalysisOutcome.Failed("返回格式异常，请稍后重试")
            val parsed = parseAnalysisReport(content, text, turnId)
                ?: return@withContext AnalysisOutcome.Failed("返回格式异常，请稍后重试")
            AnalysisOutcome.Done(parsed)
        }

    override suspend fun translate(text: String): String? = withContext(Dispatchers.IO) {
        if (!config.ready || text.isBlank()) return@withContext null
        val request = config.responsesRequest(translatePrompt(text), TextTask.Plain) ?: return@withContext null
        post(request)?.let(::responsesReplyText)?.trim()?.takeIf { it.isNotEmpty() }
    }

    override suspend fun name(transcript: String): String? = withContext(Dispatchers.IO) {
        if (!config.ready || transcript.isBlank()) return@withContext null
        val request = config.responsesRequest(sessionNamePrompt(transcript), TextTask.Plain) ?: return@withContext null
        post(request)
            ?.let(::responsesReplyText)
            ?.trim()
            ?.trim('"', '「', '」', '。', '\n')
            ?.takeIf { it.isNotEmpty() }
            ?.take(TextMaxNameChars)
    }

    override suspend fun memorize(memory: String, material: String): String? = withContext(Dispatchers.IO) {
        if (!config.ready || material.isBlank()) return@withContext null
        val request = config.responsesRequest(memoryPrompt(memory, material), TextTask.Plain) ?: return@withContext null
        post(request)
            ?.let(::responsesReplyText)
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
        const val TAG = "OpenAiResponsesEngine"
    }
}

/** 构造 OpenAI Responses 非流式请求：仅在模型明确支持思考时下发 reasoning，避免非推理模型 400 拒收。 */
internal fun TextEngineConfig.responsesRequest(prompt: String, task: TextTask): Request? {
    val url = signed(responsesUrl) ?: return null
    val cap = modelMeta?.maxOutput?.takeIf { it > 0 }?.coerceAtMost(AnalysisMaxOutput) ?: AnalysisMaxOutput
    val body = buildJsonObject {
        put("model", model)
        if (task.systemPrompt.isNotBlank()) {
            put("instructions", task.systemPrompt)
        }
        putJsonArray("input") {
            add(buildJsonObject {
                put("role", "user")
                put("content", promptWithinContext(prompt))
            })
        }
        put("max_output_tokens", cap)
        put("store", false)
        put("stream", false)
        if (task.jsonMode && provider.jsonMode) {
            putJsonObject("text") {
                putJsonObject("format") {
                    put("type", "json_object")
                }
            }
        }
        val meta = modelMeta
        if (thinking && task.allowsThinking && meta?.thinking == true) {
            putJsonObject("reasoning") {
                put("effort", meta.effort ?: "medium")
            }
        }
    }
    return builder(url).post(body.toString().toRequestBody(VocaNet.JSON_MEDIA_TYPE)).build()
}

/** 构造 OpenAI Responses 流式对话请求：禁用持久化与 JSON 格式约束，逐字回吐口语回复。 */
internal fun TextEngineConfig.responsesDialogueRequest(
    systemPrompt: String,
    history: List<DialogueMessage>,
): Request? {
    val url = signed(responsesUrl) ?: return null
    val kept = historyWithinContext(systemPrompt, history)
    val cap = modelMeta?.maxOutput?.takeIf { it > 0 }?.coerceAtMost(DialogueMaxOutput) ?: DialogueMaxOutput
    val body = buildJsonObject {
        put("model", model)
        if (systemPrompt.isNotBlank()) {
            put("instructions", systemPrompt)
        }
        putJsonArray("input") {
            kept.forEach { message ->
                add(buildJsonObject {
                    put("role", if (message.role == "assistant") "assistant" else "user")
                    put("content", message.content)
                })
            }
        }
        put("max_output_tokens", cap)
        put("store", false)
        put("stream", true)
    }
    return builder(url)
        .header("Accept", "text/event-stream")
        .post(body.toString().toRequestBody(VocaNet.JSON_MEDIA_TYPE))
        .build()
}

/** 解析单行 Responses SSE 帧：只消费 output_text 增量并在 response.completed 正常收流。 */
internal fun parseResponsesSseLine(rawLine: String): SseLine {
    val line = rawLine.trim()
    if (!line.startsWith("data:")) return SseLine.Skip
    val payload = line.removePrefix("data:").trim()
    if (payload.isEmpty()) return SseLine.Skip
    if (payload == "[DONE]") return SseLine.Done
    val root = parseJsonObject(payload) ?: return SseLine.Skip
    return when (root.stringField("type")) {
        "response.output_text.delta" ->
            root.stringField("delta")?.takeIf { it.isNotEmpty() }?.let(SseLine::Delta) ?: SseLine.Skip
        "response.completed" -> SseLine.Done
        "error", "response.failed" -> SseLine.Error(payload)
        else -> {
            val error = root["error"]
            if (error != null && error !is JsonNull) SseLine.Error(payload) else SseLine.Skip
        }
    }
}

/** 提取 Responses 非流式正文：优先取顶层 output_text，缺失时汇总 output[].content[] 中的 output_text 文本。 */
internal fun responsesReplyText(raw: String): String? {
    val root = parseJsonObject(raw) ?: return null
    root.nonBlankStringField("output_text")?.let { return it }
    val output = root.arrayField("output") ?: return null
    val joined = buildString {
        for (item in output) {
            val itemObj = item as? JsonObject ?: continue
            val content = itemObj.arrayField("content") ?: continue
            for (part in content) {
                val partObj = part as? JsonObject ?: continue
                if (partObj.stringField("type") != "output_text") continue
                partObj.stringField("text")?.let(::append)
            }
        }
    }
    return joined.takeIf { it.isNotBlank() }
}
