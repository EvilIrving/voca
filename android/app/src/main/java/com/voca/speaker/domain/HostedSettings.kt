package com.voca.speaker.domain

import androidx.compose.runtime.Immutable

/**
 * 托管额度模式配置：可选替代自带密钥，登录态令牌与 Credits 均只留在本机安全存储。
 */
@Immutable
data class HostedSettings(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val sessionToken: String = "",
    val email: String = "",
    val voice: String = HostedVoiceCatalog.DefaultId,
    val credits: Long = 0L,
    val expiresAt: Long? = null,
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

    /** 仅当令牌带正值过期时间戳且当前时刻已越过该时刻时判定过期，旧版无过期时间的令牌保持未过期。 */
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean =
        expiresAt != null && expiresAt > 0L && nowMs >= expiresAt

    companion object {
        const val CreditsPerTurn = 10L

        fun estimateTurns(credits: Long): Long = (credits / CreditsPerTurn).coerceAtLeast(0L)

        fun estimateMinutes(credits: Long): Long = (credits * 90L / 1_000L).coerceAtLeast(0L)
    }
}

/** 托管语音合成音色目录：与国内默认豆包 Seed-TTS 3.0 音色保持一致。 */
object HostedVoiceCatalog {
    const val DefaultId = "multi_female_lisa_v3_uranus_bigtts"
    private const val Group = "Seed-TTS 3.0"

    val voices: List<VoiceOption> = listOf(
        VoiceOption("multi_female_lisa_v3_uranus_bigtts", "美式女声 · 自然口语", name = "Lisa", default = true, group = Group),
        VoiceOption("multi_male_tim_v3_uranus_bigtts", "美式男声 · 自然口语", name = "Tim", group = Group),
        VoiceOption("multi_female_stokie_v3_uranus_bigtts", "英式女声 · 清晰纯正", name = "Stokie", group = Group),
        VoiceOption("multi_female_yingyujiaoxue_v3_uranus_bigtts", "美式女声 · 英语教学", name = "Tina", group = Group),
        VoiceOption("multi_female_xiaohe_taiwan_v3_uranus_bigtts", "女声 · 中英双语，温柔", name = "小何", group = Group),
        VoiceOption("multi_male_m191_v3_uranus_bigtts", "男声 · 中英双语，沉稳", name = "云舟", group = Group),
    )

    fun isKnown(id: String): Boolean = voices.any { it.id == id }

    fun displayName(id: String): String = voices.firstOrNull { it.id == id }?.name ?: id
}
