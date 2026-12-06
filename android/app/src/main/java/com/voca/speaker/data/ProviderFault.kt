package com.voca.speaker.data

import java.io.IOException

/**
 * 供应商报错归类：原始英文协议话或 JSON 只进系统日志，界面只展示归类后的一句提示。
 * 认不出返回 null，由调用方给出对应服务的通用短句。
 */
internal object ProviderFault {

    const val Quota = "额度已用完，请充值"
    const val Busy = "请求太频繁，请稍后重试"
    const val Key = "apikey 无效，请在设置中检查"
    const val Region = "当前地区不可用，请检查网络"
    const val Config = "模型或音色不可用，请在设置中更换"

    const val NETWORK_FAILED = "未连通，请检查网络"
    const val SERVICE_FAILED = "服务异常，请稍后重试"
    const val UNSAFE_ENDPOINT = "接口地址必须使用 HTTPS"

    const val ASR_FAILED = "语音识别失败，请稍后重试"
    const val ASR_INVALID_RESPONSE = "语音识别返回异常，请重试"
    const val ASR_TIMEOUT = "语音识别超时，请稍后重试"
    const val ASR_INTERRUPTED = "语音识别连接中断，请重试"

    const val TTS_FAILED = "语音合成失败，请稍后重试"
    const val TTS_NETWORK_FAILED = "语音合成未连通，请检查网络"
    const val TTS_INVALID_RESPONSE = "语音合成返回异常，请重试"
    const val TTS_TIMEOUT = "语音合成超时，请稍后重试"
    const val TTS_INTERRUPTED = "语音合成连接中断，请重试"

    const val CHAT_FAILED = "对话服务异常，请稍后重试"
    const val CHAT_EMPTY = "对话模型返回为空，请重试"

    const val HOSTED_RELOGIN = "请重新登录托管账号"
    const val HOSTED_UNAVAILABLE = "托管服务暂不可用"
    const val HOSTED_ACCOUNT_UNAVAILABLE = "托管服务暂不可用，请稍后重试"
    const val HOSTED_NETWORK_FAILED = "托管服务未连通，请检查网络"
    const val HOSTED_FAILED = "托管服务异常，请稍后重试"
    const val HOSTED_INVALID_RESPONSE = "托管服务返回异常，请稍后重试"
    const val HOSTED_SESSION_EXPIRED = "登录状态已失效，请重新登录"

    private val Rules: List<Pair<String, List<String>>> = listOf(
        // 鉴权排在额度前面：Google 等供应商的 Insufficient Permission 属于密钥权限错误，不能被额度关键词截胡。
        Key to listOf(
            "api key", "api_key", "apikey", "unauthenticated", "unauthorized", "forbidden",
            "permission", "401", "403", "密钥", "鉴权",
        ),
        // 额度排在限流前面：配额用尽与限流都可能回 429，只有原文能区分；429 本身留在限流分支。
        Quota to listOf(
            "spending cap", "quota", "resource_exhausted", "resource pack", "exhausted",
            "allowance", "insufficient_quota", "insufficient balance", "insufficient_balance",
            "billing", "credit", "balance", "payment",
            "额度", "余额", "欠费", "耗尽",
        ),
        Busy to listOf("rate limit", "ratelimit", "too many requests", "concurrency", "429", "并发", "限流"),
        Region to listOf("location", "region", "country", "地区", "区域"),
        Config to listOf(
            "invalid_request", "invalid argument", "invalid voice", "invalid model",
            "model not found", "not found", "does not exist", "unsupported", "unknown name",
            "400", "模型", "音色",
        ),
    )

    fun notice(vararg hints: String?): String = message(*hints).orEmpty()

    fun message(vararg hints: String?): String? {
        val hay = hints.joinToString(" ") { it.orEmpty() }.lowercase()
        if (hay.isBlank()) return null
        return Rules.firstOrNull { (_, keys) -> keys.any { hay.contains(it) } }?.first
    }

    fun classifyHttp(code: Int, vararg hints: String?): String? {
        val codeHint = if (code > 0) code.toString() else null
        return message(codeHint, *hints) ?: when (code) {
            401, 403 -> Key
            402 -> Quota
            429 -> Busy
            400, 404 -> Config
            else -> null
        }
    }

    fun stageFault(stage: String, fallback: String, code: Int, vararg hints: String?): String {
        val mapped = classifyHttp(code, *hints)
        return if (mapped != null) "$stage：$mapped" else fallback
    }

    fun hostedStageFault(stage: String, fallback: String, code: Int, vararg hints: String?): String = when (code) {
        402 -> "$stage：$Quota"
        401 -> "$stage：$HOSTED_RELOGIN"
        429 -> "$stage：$Busy"
        else -> stageFault(stage, fallback, code, *hints)
    }

    fun classifyException(
        error: Throwable,
        networkNotice: String = NETWORK_FAILED,
        fallbackNotice: String = SERVICE_FAILED,
    ): String = when (error) {
        is IOException -> networkNotice
        else -> fallbackNotice
    }
}
