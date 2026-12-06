package com.voca.speaker.data.analysis

import com.voca.speaker.data.ProviderFault
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * 文本引擎协议工厂：按供应商协议（及自定义 /responses 地址）路由到对应原生实现，
 * 上层界面与状态机始终只消费 [TurnAnalyzer]。
 */
object TextEngineFactory {

    fun create(
        config: TextEngineConfig,
        client: OkHttpClient = defaultEngineClient,
        onResponse: ((Response) -> Unit)? = null,
        onSseComment: ((String) -> Unit)? = null,
    ): TurnAnalyzer {
        val resolvedProtocol = when {
            config.provider.custom && config.endpoint.trim().trimEnd('/').endsWith("/responses") ->
                TextProtocol.OpenAiResponses
            else -> config.provider.protocol
        }
        return when (resolvedProtocol) {
            TextProtocol.OpenAiResponses -> OpenAiResponsesEngine(config, client)
            TextProtocol.GeminiNative -> GeminiNativeEngine(config, client)
            TextProtocol.OpenAiChat -> OpenAiCompatibleEngine(config, client, onResponse, onSseComment)
        }
    }
}

/** 网关 502/503/504 属于瞬态抖动，抛此异常交由 [com.voca.speaker.data.net.VocaNet.withRetry] 退避重试一次。 */
internal class TransientHttpException(
    val code: Int,
    val responseBody: String,
) : Exception("HTTP $code")

internal fun isTransientHttpStatus(code: Int): Boolean = code == 502 || code == 503 || code == 504

internal fun classifyTextFault(code: Int, body: String): String =
    ProviderFault.classifyHttp(code, body) ?: ProviderFault.SERVICE_FAILED
