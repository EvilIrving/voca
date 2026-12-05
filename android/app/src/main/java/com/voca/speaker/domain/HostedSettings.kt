package com.voca.speaker.domain

/**
 * 托管额度模式配置：可选替代自带密钥，登录态令牌与 Credits 均只留在本机安全存储。
 */
data class HostedSettings(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val sessionToken: String = "",
    val email: String = "",
    val voice: String = HostedVoiceCatalog.DefaultId,
    val credits: Long = 0L,
) {
    val normalizedBaseUrl: String
        get() = baseUrl.trim().trimEnd('/')

    val signedIn: Boolean
        get() = normalizedBaseUrl.isNotBlank() && sessionToken.isNotBlank()

    val ready: Boolean
        get() = enabled && signedIn

    val estimatedTurns: Long
        get() = estimateTurns(credits)

    val estimatedMinutes: Long
        get() = estimateMinutes(credits)

    val resolvedVoice: String
        get() = voice.takeIf(HostedVoiceCatalog::isKnown) ?: HostedVoiceCatalog.DefaultId

    companion object {
        const val CreditsPerTurn = 10L

        fun estimateTurns(credits: Long): Long = (credits / CreditsPerTurn).coerceAtLeast(0L)

        fun estimateMinutes(credits: Long): Long = (credits * 9L / 100L).coerceAtLeast(0L)
    }
}

/** 托管语音合成音色目录：与千问实时双语音色保持一致。 */
object HostedVoiceCatalog {
    const val DefaultId = "Cherry"
    private const val Group = "实时多语种"

    val voices: List<VoiceOption> = listOf(
        VoiceOption("Cherry", "女声 · 中英双语，明亮自然", default = true, group = Group),
        VoiceOption("Serena", "女声 · 中英双语，温柔平稳", group = Group),
        VoiceOption("Ethan", "男声 · 中英双语，阳光沉稳", group = Group),
        VoiceOption("Chelsie", "女声 · 中英双语，轻快活泼", group = Group),
    )

    fun isKnown(id: String): Boolean = voices.any { it.id == id }

    fun displayName(id: String): String = voices.firstOrNull { it.id == id }?.name ?: id
}
