import Foundation

/// 托管额度模式配置：可选替代自带密钥，登录态令牌与 Credits 均只留在本机 Keychain 与存储。
public struct HostedSettings: Hashable, Sendable {
    public static let creditsPerTurn: Int64 = 10

    public var enabled: Bool
    public var baseUrl: String
    public var sessionToken: String
    public var accountId: String
    public var appleAccountToken: String
    public var email: String
    public var voice: String
    public var credits: Int64
    public var expiresAt: Int64?

    public init(
        enabled: Bool = false,
        baseUrl: String = "",
        sessionToken: String = "",
        accountId: String = "",
        appleAccountToken: String = "",
        email: String = "",
        voice: String = HostedVoiceCatalog.defaultId,
        credits: Int64 = 0,
        expiresAt: Int64? = nil
    ) {
        self.enabled = enabled
        self.baseUrl = baseUrl
        self.sessionToken = sessionToken
        self.accountId = accountId
        self.appleAccountToken = appleAccountToken
        self.email = email
        self.voice = voice
        self.credits = credits
        self.expiresAt = expiresAt
    }

    public var normalizedBaseUrl: String {
        var trimmed = baseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        while trimmed.hasSuffix("/") {
            trimmed.removeLast()
        }
        return trimmed
    }

    public var signedIn: Bool {
        !normalizedBaseUrl.isBlank && !sessionToken.isBlank
    }

    public var ready: Bool {
        enabled && signedIn
    }

    public var estimatedTurns: Int64 {
        Self.estimateTurns(credits)
    }

    public var estimatedMinutes: Int64 {
        Self.estimateMinutes(credits)
    }

    public var resolvedVoice: String {
        HostedVoiceCatalog.isKnown(voice) ? voice : HostedVoiceCatalog.defaultId
    }

    /// 仅当令牌带正值过期时间戳且当前时刻已越过该时刻时判定过期。
    public func isExpired(nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> Bool {
        guard let exp = expiresAt, exp > 0 else { return false }
        return nowMs >= exp
    }

    public static func estimateTurns(_ credits: Int64) -> Int64 {
        max(0, credits / creditsPerTurn)
    }

    public static func estimateMinutes(_ credits: Int64) -> Int64 {
        max(0, (credits * 90) / 1_000)
    }
}

/// 托管语音合成音色目录：与默认豆包 Seed-TTS 3.0 音色保持一致。
public enum HostedVoiceCatalog {
    public static let defaultId = "multi_female_lisa_v3_uranus_bigtts"
    private static let group = "Seed-TTS 3.0"

    public static let voices: [VoiceOption] = [
        VoiceOption(id: "multi_female_lisa_v3_uranus_bigtts", style: "美式女声 · 自然口语", name: "Lisa", isDefault: true, group: group),
        VoiceOption(id: "multi_male_tim_v3_uranus_bigtts", style: "美式男声 · 自然口语", name: "Tim", group: group),
        VoiceOption(id: "multi_female_stokie_v3_uranus_bigtts", style: "英式女声 · 清晰纯正", name: "Stokie", group: group),
        VoiceOption(id: "multi_female_yingyujiaoxue_v3_uranus_bigtts", style: "美式女声 · 英语教学", name: "Tina", group: group),
        VoiceOption(id: "multi_female_xiaohe_taiwan_v3_uranus_bigtts", style: "女声 · 中英双语，温柔", name: "小何", group: group),
        VoiceOption(id: "multi_male_m191_v3_uranus_bigtts", style: "男声 · 中英双语，沉稳", name: "云舟", group: group),
    ]

    public static func isKnown(_ id: String) -> Bool {
        voices.contains { $0.id == id }
    }

    public static func displayName(_ id: String) -> String {
        voices.first { $0.id == id }?.name ?? id
    }
}

/// Apple StoreKit 2 订阅商品标识与后端月卡方案的双向映射表（iOS 仅保留连续订阅）。
public enum AppleIAPProductIDs {
    public static let subscriptionGroupId = "voca_pro"

    // 按月自动续期订阅（已计入 App Store 服务费）
    public static let subLite = "cain.com.voca.sub.lite"
    public static let subPro = "cain.com.voca.sub.pro"
    public static let subMax = "cain.com.voca.sub.max"

    public static let allSubscriptions: [String] = [subLite, subPro, subMax]
    public static let allProducts: [String] = allSubscriptions

    public static func sortOrder(for productId: String) -> Int {
        allSubscriptions.firstIndex(of: productId) ?? allSubscriptions.count
    }

    public static func productId(forSubscriptionPlanId planId: String) -> String? {
        switch planId {
        case "sub_lite": return subLite
        case "sub_pro": return subPro
        case "sub_max": return subMax
        default: return nil
        }
    }

    public static func subscriptionPlanId(forProductId productId: String) -> String? {
        switch productId {
        case subLite: return "sub_lite"
        case subPro: return "sub_pro"
        case subMax: return "sub_max"
        default: return nil
        }
    }
}

public struct SubscriptionPlanOption: Identifiable, Codable, Hashable, Sendable {
    public let id: String
    public let name: String
    public let creditsPerCycle: Int64
    public let unitAmountCents: Int64
    public let priceYuan: String
    public let appleProductId: String
    public let defaultUsdPrice: String
    public let tag: String?
    public let estimatedMinutes: Int64

    public init(
        id: String,
        name: String,
        creditsPerCycle: Int64,
        unitAmountCents: Int64,
        priceYuan: String,
        appleProductId: String? = nil,
        defaultUsdPrice: String = "",
        tag: String? = nil,
        estimatedMinutes: Int64? = nil
    ) {
        self.id = id
        self.name = name
        self.creditsPerCycle = creditsPerCycle
        self.unitAmountCents = unitAmountCents
        self.priceYuan = priceYuan
        self.appleProductId = appleProductId ?? AppleIAPProductIDs.productId(forSubscriptionPlanId: id) ?? ""
        self.defaultUsdPrice = defaultUsdPrice
        self.tag = tag
        self.estimatedMinutes = estimatedMinutes ?? HostedSettings.estimateMinutes(creditsPerCycle)
    }
}

public struct ActiveSubscription: Codable, Hashable, Sendable {
    public let subscriptionId: String
    public let planId: String
    public let planName: String
    public let priceYuan: String
    public let status: String
    public let periodCredits: Int64
    public let remainingCredits: Int64
    public let currentPeriodStartSec: Int64
    public let currentPeriodEndSec: Int64
    public let cancelAtPeriodEnd: Bool
    public let pendingPlanId: String
    public let pendingPlanName: String

    public init(
        subscriptionId: String,
        planId: String,
        planName: String,
        priceYuan: String,
        status: String,
        periodCredits: Int64,
        remainingCredits: Int64,
        currentPeriodStartSec: Int64,
        currentPeriodEndSec: Int64,
        cancelAtPeriodEnd: Bool,
        pendingPlanId: String = "",
        pendingPlanName: String = ""
    ) {
        self.subscriptionId = subscriptionId
        self.planId = planId
        self.planName = planName
        self.priceYuan = priceYuan
        self.status = status
        self.periodCredits = periodCredits
        self.remainingCredits = remainingCredits
        self.currentPeriodStartSec = currentPeriodStartSec
        self.currentPeriodEndSec = currentPeriodEndSec
        self.cancelAtPeriodEnd = cancelAtPeriodEnd
        self.pendingPlanId = pendingPlanId
        self.pendingPlanName = pendingPlanName
    }

    public var isLive: Bool {
        status == "ACTIVE" || status == "PAST_DUE"
    }
}

public struct AutoRenewalPackOption: Identifiable, Codable, Hashable, Sendable {
    public let id: String
    public let name: String
    public let credits: Int64
    public let amountCents: Int64
    public let priceYuan: String
    public let tag: String?
    public let estimatedMinutes: Int64

    public init(
        id: String,
        name: String,
        credits: Int64,
        amountCents: Int64,
        priceYuan: String,
        tag: String? = nil,
        estimatedMinutes: Int64? = nil
    ) {
        self.id = id
        self.name = name
        self.credits = credits
        self.amountCents = amountCents
        self.priceYuan = priceYuan
        self.tag = tag
        self.estimatedMinutes = estimatedMinutes ?? HostedSettings.estimateMinutes(credits)
    }
}

public struct ActiveAutoRenewal: Codable, Hashable, Sendable {
    public let status: String
    public let packId: String
    public let packName: String
    public let triggerCredits: Int64
    public let grantCredits: Int64
    public let priceYuan: String
    public let alipayLogonId: String
    public let preNoticeReady: Bool
    public let lastChargedAtSec: Int64
    public let totalCharges: Int

    public init(
        status: String,
        packId: String,
        packName: String,
        triggerCredits: Int64,
        grantCredits: Int64,
        priceYuan: String,
        alipayLogonId: String = "",
        preNoticeReady: Bool = false,
        lastChargedAtSec: Int64 = 0,
        totalCharges: Int = 0
    ) {
        self.status = status
        self.packId = packId
        self.packName = packName
        self.triggerCredits = triggerCredits
        self.grantCredits = grantCredits
        self.priceYuan = priceYuan
        self.alipayLogonId = alipayLogonId
        self.preNoticeReady = preNoticeReady
        self.lastChargedAtSec = lastChargedAtSec
        self.totalCharges = totalCharges
    }

    public var isActive: Bool {
        status == "NORMAL"
    }
}

public struct HostedBillingState: Hashable, Sendable {
    public static let defaultSubscriptionPlans: [SubscriptionPlanOption] = [
        SubscriptionPlanOption(
            id: "sub_lite",
            name: "轻练月卡",
            creditsPerCycle: 1_200,
            unitAmountCents: 990,
            priceYuan: "9.90",
            appleProductId: AppleIAPProductIDs.subLite,
            defaultUsdPrice: "$2.99",
            tag: "推荐"
        ),
        SubscriptionPlanOption(
            id: "sub_pro",
            name: "高频月卡",
            creditsPerCycle: 3_200,
            unitAmountCents: 2_490,
            priceYuan: "24.90",
            appleProductId: AppleIAPProductIDs.subPro,
            defaultUsdPrice: "$6.99",
            tag: "省 12%"
        ),
        SubscriptionPlanOption(
            id: "sub_max",
            name: "畅练月卡",
            creditsPerCycle: 10_000,
            unitAmountCents: 7_500,
            priceYuan: "75.00",
            appleProductId: AppleIAPProductIDs.subMax,
            defaultUsdPrice: "$19.99",
            tag: "省 20%"
        ),
    ]

    public static let defaultAutoRenewalPacks: [AutoRenewalPackOption] = [
        AutoRenewalPackOption(id: "ar_1000", name: "基础自动续", credits: 1_000, amountCents: 900, priceYuan: "9.00", tag: "9 折"),
        AutoRenewalPackOption(id: "ar_3000", name: "进阶自动续", credits: 3_000, amountCents: 2_600, priceYuan: "26.00", tag: "87 折"),
        AutoRenewalPackOption(id: "ar_10000", name: "畅学自动续", credits: 10_000, amountCents: 8_500, priceYuan: "85.00", tag: "85 折"),
    ]

    public static let defaultAutoRenewalThresholds: [Int64] = [50, 100, 300, 500]

    public let subscriptionEnabled: Bool
    public let autoRenewalEnabled: Bool
    public let environment: String
    public let autoRenewalMode: String
    public let subscriptionCredits: Int64
    public let permanentCredits: Int64
    public let subscription: ActiveSubscription?
    public let subscriptionPlans: [SubscriptionPlanOption]
    public let autoRenewal: ActiveAutoRenewal?
    public let autoRenewalPacks: [AutoRenewalPackOption]
    public let autoRenewalThresholds: [Int64]

    public init(
        subscriptionEnabled: Bool = false,
        autoRenewalEnabled: Bool = false,
        environment: String = "off",
        autoRenewalMode: String = "off",
        subscriptionCredits: Int64 = 0,
        permanentCredits: Int64 = 0,
        subscription: ActiveSubscription? = nil,
        subscriptionPlans: [SubscriptionPlanOption] = defaultSubscriptionPlans,
        autoRenewal: ActiveAutoRenewal? = nil,
        autoRenewalPacks: [AutoRenewalPackOption] = defaultAutoRenewalPacks,
        autoRenewalThresholds: [Int64] = defaultAutoRenewalThresholds
    ) {
        self.subscriptionEnabled = subscriptionEnabled
        self.autoRenewalEnabled = autoRenewalEnabled
        self.environment = environment
        self.autoRenewalMode = autoRenewalMode
        self.subscriptionCredits = subscriptionCredits
        self.permanentCredits = permanentCredits
        self.subscription = subscription
        self.subscriptionPlans = subscriptionPlans
        self.autoRenewal = autoRenewal
        self.autoRenewalPacks = autoRenewalPacks
        self.autoRenewalThresholds = autoRenewalThresholds
    }
}
