package com.voca.speaker.data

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

    private val Rules: List<Pair<String, List<String>>> = listOf(
        // 额度排在限流前面：配额用尽与限流都可能回 429，只有原文能区分。
        Quota to listOf(
            "spending cap", "quota", "resource_exhausted", "resource pack", "exhausted",
            "allowance", "insufficient", "billing", "credit", "balance", "payment",
            "额度", "余额", "欠费", "耗尽",
        ),
        Busy to listOf("rate limit", "ratelimit", "too many requests", "concurrency", "429", "并发", "限流"),
        Key to listOf(
            "api key", "api_key", "apikey", "unauthenticated", "unauthorized", "forbidden",
            "permission", "401", "403", "密钥", "鉴权",
        ),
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
}
