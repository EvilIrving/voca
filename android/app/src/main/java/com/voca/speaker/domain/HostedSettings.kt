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
        VoiceOption("multi_female_lisa_v3_uranus_bigtts", "美式女声 · 陪聊口语，自然地道", name = "Lisa", default = true, group = Group),
        VoiceOption("multi_male_tim_v3_uranus_bigtts", "美式男声 · 陪聊口语，自然地道", name = "Tim", group = Group),
        VoiceOption("multi_female_stokie_v3_uranus_bigtts", "英式女声 · 陪聊口语，清晰纯正", name = "Stokie", group = Group),
        VoiceOption("multi_female_xiaohe_taiwan_v3_uranus_bigtts", "女声 · 中英双语，温柔陪伴", name = "小何", group = Group),
        VoiceOption("multi_male_m191_v3_uranus_bigtts", "男声 · 中英双语，沉稳清晰", name = "云舟", group = Group),
    )

    fun isKnown(id: String): Boolean = voices.any { it.id == id }

    fun displayName(id: String): String = voices.firstOrNull { it.id == id }?.name ?: id
}

@Immutable
data class SubscriptionPlanOption(
    val id: String,
    val name: String,
    val creditsPerCycle: Long,
    val unitAmountCents: Long,
    val priceYuan: String,
    val tag: String? = null,
    val estimatedMinutes: Long = HostedSettings.estimateMinutes(creditsPerCycle),
)

@Immutable
data class ActiveSubscription(
    val subscriptionId: String,
    val planId: String,
    val planName: String,
    val priceYuan: String,
    val status: String,
    val periodCredits: Long,
    val remainingCredits: Long,
    val currentPeriodStartSec: Long,
    val currentPeriodEndSec: Long,
    val cancelAtPeriodEnd: Boolean,
    val pendingPlanId: String = "",
    val pendingPlanName: String = "",
) {
    val isLive: Boolean
        get() = status == "ACTIVE" || status == "PAST_DUE"
}

@Immutable
data class AutoRenewalPackOption(
    val id: String,
    val name: String,
    val credits: Long,
    val amountCents: Long,
    val priceYuan: String,
    val tag: String? = null,
    val estimatedMinutes: Long = HostedSettings.estimateMinutes(credits),
)

@Immutable
data class ActiveAutoRenewal(
    val status: String,
    val packId: String,
    val packName: String,
    val triggerCredits: Long,
    val grantCredits: Long,
    val priceYuan: String,
    val alipayLogonId: String = "",
    val preNoticeReady: Boolean = false,
    val lastChargedAtSec: Long = 0L,
    val totalCharges: Int = 0,
) {
    val isActive: Boolean
        get() = status == "NORMAL"
}

@Immutable
data class HostedBillingState(
    val subscriptionEnabled: Boolean = false,
    val autoRenewalEnabled: Boolean = false,
    val environment: String = "off",
    val autoRenewalMode: String = "off",
    val subscriptionCredits: Long = 0L,
    val permanentCredits: Long = 0L,
    val subscription: ActiveSubscription? = null,
    val subscriptionPlans: List<SubscriptionPlanOption> = DefaultSubscriptionPlans,
    val autoRenewal: ActiveAutoRenewal? = null,
    val autoRenewalPacks: List<AutoRenewalPackOption> = DefaultAutoRenewalPacks,
    val autoRenewalThresholds: List<Long> = DefaultAutoRenewalThresholds,
) {
    companion object {
        val DefaultSubscriptionPlans: List<SubscriptionPlanOption> = listOf(
            SubscriptionPlanOption("sub_lite", "轻练月卡", 1_200L, 990L, "9.90", tag = "推荐"),
            SubscriptionPlanOption("sub_pro", "高频月卡", 3_200L, 2_490L, "24.90", tag = "78 折"),
            SubscriptionPlanOption("sub_max", "畅练月卡", 10_000L, 7_500L, "75.00", tag = "75 折"),
        )

        val DefaultAutoRenewalPacks: List<AutoRenewalPackOption> = listOf(
            AutoRenewalPackOption("ar_1000", "基础自动续", 1_000L, 900L, "9.00", tag = "9 折"),
            AutoRenewalPackOption("ar_3000", "进阶自动续", 3_000L, 2_600L, "26.00", tag = "87 折"),
            AutoRenewalPackOption("ar_10000", "畅学自动续", 10_000L, 8_500L, "85.00", tag = "85 折"),
        )

        val DefaultAutoRenewalThresholds: List<Long> = listOf(50L, 100L, 300L, 500L)
    }
}
