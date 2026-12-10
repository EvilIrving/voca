import Combine
import Foundation

/// 凭据与模型选择的本机存储：敏感密钥与托管令牌走 Apple Keychain，非敏感选择与提示词走 UserDefaults。
@MainActor
public final class SettingsStore: ObservableObject {
    public let defaultPrompt: String = SeedContent.defaultPrompt

    @Published public private(set) var settings: AppSettings

    private let defaults: UserDefaults
    private let secrets: SecretStorage
    private let defaultHostedUrl: String

    public init(
        defaults: UserDefaults = .standard,
        secrets: SecretStorage = KeychainStore(),
        defaultHostedUrl: String? = nil
    ) {
        self.defaults = defaults
        self.secrets = secrets
        let infoUrl = (Bundle.main.object(forInfoDictionaryKey: "VOCA_HOSTED_URL") as? String)?
            .trimmingCharacters(in: .whitespacesAndNewlines)
        self.defaultHostedUrl = defaultHostedUrl ?? (infoUrl?.isEmpty == false ? infoUrl! : "https://voca-api.onecat.work")
        self.settings = Self.read(
            defaults: defaults,
            secrets: secrets,
            defaultPrompt: SeedContent.defaultPrompt,
            defaultHostedUrl: self.defaultHostedUrl
        )
    }

    public func update(_ transform: (AppSettings) -> AppSettings) {
        let next = transform(settings)
        Self.write(next, defaults: defaults, secrets: secrets)
        settings = next
    }

    // MARK: - Keys

    private enum PrefKey {
        static let seeded = "voca.seeded"
        static let onboardingCompleted = "voca.onboarding_completed"
        static let prompt = "voca.prompt"

        static let asrProvider = "voca.asr_provider"
        static let asrTencentAppId = "voca.asr_tencent_app_id"
        static let asrTencentSecretId = "voca.asr_tencent_secret_id"

        static let ttsProvider = "voca.tts_provider"
        static let ttsTencentAppId = "voca.tts_tencent_app_id"
        static let ttsTencentSecretId = "voca.tts_tencent_secret_id"
        static let ttsAzureRegion = "voca.tts_azure_region"
        static func ttsVoice(_ vendor: TtsVendor) -> String { "voca.tts.\(vendor.key).voice" }

        static let analysisSaved = "voca.analysis_saved"
        static let analysisProvider = "voca.analysis_provider"
        static let analysisThinking = "voca.analysis_thinking"
        static func analysisSlot(_ id: String, _ field: String) -> String { "voca.analysis.\(id).\(field)" }

        static let assessorProvider = "voca.assessor_provider"
        static let assessorAzureRegion = "voca.assessor_azure_region"
        static let assessorTencentAppId = "voca.assessor_tencent_app_id"
        static let assessorXfyunAppId = "voca.assessor_xfyun_app_id"

        static let hostedEnabled = "voca.hosted_enabled"
        static let hostedBaseUrl = "voca.hosted_base_url"
        static let hostedAccountId = "voca.hosted_account_id"
        static let hostedAppleAccountToken = "voca.hosted_apple_account_token"
        static let hostedEmail = "voca.hosted_email"
        static let hostedVoice = "voca.hosted_voice"
        static let hostedCredits = "voca.hosted_credits"
        static let hostedExpiresAt = "voca.hosted_expires_at"
    }

    private enum SecretKey {
        static let asrQwen = "asr.qwen.key"
        static let asrDoubao = "asr.doubao.key"
        static let asrTencentSecret = "asr.tencent.secret_key"
        static let asrGemini = "asr.gemini.key"
        static let asrOpenAi = "asr.openai.key"

        static let ttsQwen = "tts.qwen.key"
        static let ttsDoubao = "tts.doubao.key"
        static let ttsTencentSecret = "tts.tencent.secret_key"
        static let ttsGemini = "tts.gemini.key"
        static let ttsOpenAi = "tts.openai.key"
        static let ttsAzureKey = "tts.azure.key"

        static func analysisApiKey(_ id: String) -> String { "analysis.\(id).key" }

        static let assessorAzureKey = "assessor.azure.key"
        static let assessorTencentSecretId = "assessor.tencent.secret_id"
        static let assessorTencentSecretKey = "assessor.tencent.secret_key"
        static let assessorXfyunApiKey = "assessor.xfyun.api_key"
        static let assessorXfyunApiSecret = "assessor.xfyun.api_secret"

        static let hostedToken = "hosted.session_token"
    }

    // MARK: - Persistence

    private static func read(
        defaults: UserDefaults,
        secrets: SecretStorage,
        defaultPrompt: String,
        defaultHostedUrl: String
    ) -> AppSettings {
        if !defaults.bool(forKey: PrefKey.seeded) {
            let initial = AppSettings(
                prompt: defaultPrompt,
                hosted: HostedSettings(baseUrl: defaultHostedUrl),
                onboardingCompleted: false
            )
            write(initial, defaults: defaults, secrets: secrets)
            defaults.set(true, forKey: PrefKey.seeded)
            return initial
        }

        let asr = AsrSettings(
            provider: defaults.string(forKey: PrefKey.asrProvider).flatMap(AsrVendor.init(rawValue:)),
            qwenApiKey: secrets.get(SecretKey.asrQwen),
            doubaoApiKey: secrets.get(SecretKey.asrDoubao),
            tencentAppId: defaults.string(forKey: PrefKey.asrTencentAppId) ?? "",
            tencentSecretId: defaults.string(forKey: PrefKey.asrTencentSecretId) ?? "",
            tencentSecretKey: secrets.get(SecretKey.asrTencentSecret),
            geminiKey: secrets.get(SecretKey.asrGemini),
            openAiKey: secrets.get(SecretKey.asrOpenAi)
        )

        var ttsVoices: [TtsVendor: String] = [:]
        for vendor in TtsVendor.allCases {
            if let v = defaults.string(forKey: PrefKey.ttsVoice(vendor)), !v.isBlank {
                ttsVoices[vendor] = v
            }
        }
        let tts = TtsSettings(
            provider: defaults.string(forKey: PrefKey.ttsProvider).flatMap(TtsVendor.init(rawValue:)),
            qwenApiKey: secrets.get(SecretKey.ttsQwen),
            doubaoApiKey: secrets.get(SecretKey.ttsDoubao),
            tencentAppId: defaults.string(forKey: PrefKey.ttsTencentAppId) ?? "",
            tencentSecretId: defaults.string(forKey: PrefKey.ttsTencentSecretId) ?? "",
            tencentSecretKey: secrets.get(SecretKey.ttsTencentSecret),
            geminiKey: secrets.get(SecretKey.ttsGemini),
            openAiKey: secrets.get(SecretKey.ttsOpenAi),
            azureKey: secrets.get(SecretKey.ttsAzureKey),
            azureRegion: defaults.string(forKey: PrefKey.ttsAzureRegion) ?? "",
            voices: ttsVoices
        )

        let savedIds = defaults.stringArray(forKey: PrefKey.analysisSaved) ?? []
        var savedMap: [String: AnalysisCredentials] = [:]
        for id in savedIds {
            let creds = AnalysisCredentials(
                apiKey: secrets.get(SecretKey.analysisApiKey(id)),
                model: defaults.string(forKey: PrefKey.analysisSlot(id, "model")) ?? "",
                endpoint: defaults.string(forKey: PrefKey.analysisSlot(id, "endpoint")) ?? "",
                authKind: defaults.string(forKey: PrefKey.analysisSlot(id, "auth")).flatMap(AuthKind.init(rawValue:)),
                authName: defaults.string(forKey: PrefKey.analysisSlot(id, "auth_name")) ?? "",
                authPrefix: defaults.string(forKey: PrefKey.analysisSlot(id, "auth_prefix")) ?? ""
            )
            if creds != AnalysisCredentials() {
                savedMap[id] = creds
            }
        }
        let analysis = AnalysisSettings(
            provider: defaults.string(forKey: PrefKey.analysisProvider) ?? "",
            saved: savedMap,
            thinking: defaults.bool(forKey: PrefKey.analysisThinking)
        )

        let rawAssessor = AssessorSettings(
            provider: defaults.string(forKey: PrefKey.assessorProvider).flatMap(AssessorProvider.init(rawValue:)) ?? .none,
            azureKey: secrets.get(SecretKey.assessorAzureKey),
            azureRegion: defaults.string(forKey: PrefKey.assessorAzureRegion) ?? "",
            tencentAppId: defaults.string(forKey: PrefKey.assessorTencentAppId) ?? "",
            tencentSecretId: secrets.get(SecretKey.assessorTencentSecretId),
            tencentSecretKey: secrets.get(SecretKey.assessorTencentSecretKey),
            xfyunAppId: defaults.string(forKey: PrefKey.assessorXfyunAppId) ?? "",
            xfyunApiKey: secrets.get(SecretKey.assessorXfyunApiKey),
            xfyunApiSecret: secrets.get(SecretKey.assessorXfyunApiSecret)
        )
        var assessor = rawAssessor
        assessor.provider = rawAssessor.resolvedProvider

        let storedPrompt = defaults.string(forKey: PrefKey.prompt)
        let prompt = (storedPrompt == nil || storedPrompt!.isBlank) ? defaultPrompt : storedPrompt!

        let storedUrl = (defaults.string(forKey: PrefKey.hostedBaseUrl) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let rawVoice = defaults.string(forKey: PrefKey.hostedVoice) ?? ""
        let resolvedVoice = HostedVoiceCatalog.isKnown(rawVoice) ? rawVoice : HostedVoiceCatalog.defaultId
        let credits = max(0, Int64(defaults.integer(forKey: PrefKey.hostedCredits)))
        let rawExp = defaults.object(forKey: PrefKey.hostedExpiresAt) as? NSNumber
        let expiresAt = rawExp.flatMap { $0.int64Value > 0 ? $0.int64Value : nil }

        let hosted = HostedSettings(
            enabled: defaults.bool(forKey: PrefKey.hostedEnabled),
            baseUrl: defaultHostedUrl.isBlank ? storedUrl : defaultHostedUrl,
            sessionToken: secrets.get(SecretKey.hostedToken),
            accountId: defaults.string(forKey: PrefKey.hostedAccountId) ?? "",
            appleAccountToken: defaults.string(forKey: PrefKey.hostedAppleAccountToken) ?? "",
            email: defaults.string(forKey: PrefKey.hostedEmail) ?? "",
            voice: resolvedVoice,
            credits: credits,
            expiresAt: expiresAt
        )

        let onboarding = defaults.object(forKey: PrefKey.onboardingCompleted) != nil
            ? defaults.bool(forKey: PrefKey.onboardingCompleted)
            : (hosted.signedIn || asr.ready || analysis.active.ready)

        return AppSettings(
            asr: asr,
            tts: tts,
            analysis: analysis,
            assessor: assessor,
            prompt: prompt,
            hosted: hosted,
            onboardingCompleted: onboarding
        )
    }

    private static func write(_ settings: AppSettings, defaults: UserDefaults, secrets: SecretStorage) {
        // ASR
        defaults.set(settings.asr.provider?.rawValue, forKey: PrefKey.asrProvider)
        defaults.set(settings.asr.tencentAppId, forKey: PrefKey.asrTencentAppId)
        defaults.set(settings.asr.tencentSecretId, forKey: PrefKey.asrTencentSecretId)
        secrets.set(SecretKey.asrQwen, value: settings.asr.qwenApiKey)
        secrets.set(SecretKey.asrDoubao, value: settings.asr.doubaoApiKey)
        secrets.set(SecretKey.asrTencentSecret, value: settings.asr.tencentSecretKey)
        secrets.set(SecretKey.asrGemini, value: settings.asr.geminiKey)
        secrets.set(SecretKey.asrOpenAi, value: settings.asr.openAiKey)

        // TTS
        defaults.set(settings.tts.provider?.rawValue, forKey: PrefKey.ttsProvider)
        defaults.set(settings.tts.tencentAppId, forKey: PrefKey.ttsTencentAppId)
        defaults.set(settings.tts.tencentSecretId, forKey: PrefKey.ttsTencentSecretId)
        defaults.set(settings.tts.azureRegion, forKey: PrefKey.ttsAzureRegion)
        secrets.set(SecretKey.ttsQwen, value: settings.tts.qwenApiKey)
        secrets.set(SecretKey.ttsDoubao, value: settings.tts.doubaoApiKey)
        secrets.set(SecretKey.ttsTencentSecret, value: settings.tts.tencentSecretKey)
        secrets.set(SecretKey.ttsGemini, value: settings.tts.geminiKey)
        secrets.set(SecretKey.ttsOpenAi, value: settings.tts.openAiKey)
        secrets.set(SecretKey.ttsAzureKey, value: settings.tts.azureKey)
        for vendor in TtsVendor.allCases {
            defaults.set(settings.tts.voiceOf(vendor), forKey: PrefKey.ttsVoice(vendor))
        }

        // Analysis
        let previousSavedIds = Set(defaults.stringArray(forKey: PrefKey.analysisSaved) ?? [])
        let nonEmptySaved = settings.analysis.saved.filter { $0.value != AnalysisCredentials() }
        let currentIds = Set(nonEmptySaved.keys)
        for removed in previousSavedIds.subtracting(currentIds) {
            secrets.remove(SecretKey.analysisApiKey(removed))
            defaults.removeObject(forKey: PrefKey.analysisSlot(removed, "model"))
            defaults.removeObject(forKey: PrefKey.analysisSlot(removed, "endpoint"))
            defaults.removeObject(forKey: PrefKey.analysisSlot(removed, "auth"))
            defaults.removeObject(forKey: PrefKey.analysisSlot(removed, "auth_name"))
            defaults.removeObject(forKey: PrefKey.analysisSlot(removed, "auth_prefix"))
        }
        defaults.set(Array(currentIds).sorted(), forKey: PrefKey.analysisSaved)
        for (id, creds) in nonEmptySaved {
            secrets.set(SecretKey.analysisApiKey(id), value: creds.apiKey)
            defaults.set(creds.model, forKey: PrefKey.analysisSlot(id, "model"))
            defaults.set(creds.endpoint, forKey: PrefKey.analysisSlot(id, "endpoint"))
            defaults.set(creds.authKind?.rawValue, forKey: PrefKey.analysisSlot(id, "auth"))
            defaults.set(creds.authName, forKey: PrefKey.analysisSlot(id, "auth_name"))
            defaults.set(creds.authPrefix, forKey: PrefKey.analysisSlot(id, "auth_prefix"))
        }
        defaults.set(settings.analysis.provider, forKey: PrefKey.analysisProvider)
        defaults.set(settings.analysis.thinking, forKey: PrefKey.analysisThinking)

        // Assessor
        defaults.set(settings.assessor.resolvedProvider.rawValue, forKey: PrefKey.assessorProvider)
        defaults.set(settings.assessor.azureRegion, forKey: PrefKey.assessorAzureRegion)
        defaults.set(settings.assessor.tencentAppId, forKey: PrefKey.assessorTencentAppId)
        defaults.set(settings.assessor.xfyunAppId, forKey: PrefKey.assessorXfyunAppId)
        secrets.set(SecretKey.assessorAzureKey, value: settings.assessor.azureKey)
        secrets.set(SecretKey.assessorTencentSecretId, value: settings.assessor.tencentSecretId)
        secrets.set(SecretKey.assessorTencentSecretKey, value: settings.assessor.tencentSecretKey)
        secrets.set(SecretKey.assessorXfyunApiKey, value: settings.assessor.xfyunApiKey)
        secrets.set(SecretKey.assessorXfyunApiSecret, value: settings.assessor.xfyunApiSecret)

        // Prompt & Onboarding
        defaults.set(settings.prompt, forKey: PrefKey.prompt)
        defaults.set(settings.onboardingCompleted, forKey: PrefKey.onboardingCompleted)

        // Hosted
        defaults.set(settings.hosted.enabled, forKey: PrefKey.hostedEnabled)
        defaults.set(settings.hosted.normalizedBaseUrl, forKey: PrefKey.hostedBaseUrl)
        secrets.set(SecretKey.hostedToken, value: settings.hosted.sessionToken.trimmingCharacters(in: .whitespacesAndNewlines))
        defaults.set(settings.hosted.accountId.trimmingCharacters(in: .whitespacesAndNewlines), forKey: PrefKey.hostedAccountId)
        defaults.set(settings.hosted.appleAccountToken.trimmingCharacters(in: .whitespacesAndNewlines), forKey: PrefKey.hostedAppleAccountToken)
        defaults.set(settings.hosted.email.trimmingCharacters(in: .whitespacesAndNewlines), forKey: PrefKey.hostedEmail)
        defaults.set(settings.hosted.resolvedVoice, forKey: PrefKey.hostedVoice)
        defaults.set(Int(max(0, settings.hosted.credits)), forKey: PrefKey.hostedCredits)
        if let exp = settings.hosted.expiresAt, exp > 0 {
            defaults.set(NSNumber(value: exp), forKey: PrefKey.hostedExpiresAt)
        } else {
            defaults.removeObject(forKey: PrefKey.hostedExpiresAt)
        }
    }
}

/// 设置页四组供应商投影：界面只消费 `ProviderLine`，不写供应商分支。
public enum SettingsProjection {
    public static func providerLines(_ settings: AppSettings) -> [ProviderLine] {
        let asrLines = AsrVendor.allCases.map { vendor in
            ProviderLine(
                group: .asr,
                key: vendor.key,
                name: vendor.label,
                detail: vendor.defaultModel,
                configured: settings.asr.ready(vendor),
                active: settings.asr.provider == vendor
            )
        }

        let textLines = TextProviderCatalog.all.map { provider in
            let own = settings.analysis.of(provider.id)
            return ProviderLine(
                group: .text,
                key: provider.id,
                name: provider.label,
                detail: own.model.isBlank ? hostOf(provider) : own.model,
                configured: own.ready,
                active: settings.analysis.provider == provider.id
            )
        }

        let ttsLines = TtsVendor.allCases.map { vendor in
            let voiceLabel = TtsVoiceCatalog.displayName(vendor, settings.tts.voiceOf(vendor))
            return ProviderLine(
                group: .tts,
                key: vendor.key,
                name: vendor.label,
                detail: "\(voiceLabel) · \(vendor.defaultModel)",
                configured: settings.tts.ready(vendor),
                active: settings.tts.provider == vendor
            )
        }

        let assessorLines = AssessorProvider.allCases.filter { $0 != .none }.map { vendor in
            ProviderLine(
                group: .assessor,
                key: vendor.key,
                name: vendor.label,
                detail: vendor.detail(settings.assessor),
                configured: settings.assessor.ready(vendor),
                active: settings.assessor.resolvedProvider == vendor
            )
        }

        return asrLines + textLines + ttsLines + assessorLines
    }

    private static func hostOf(_ provider: TextProvider) -> String {
        guard let range = provider.endpoint.range(of: "://") else {
            return provider.endpoint.isBlank ? "未填写" : provider.endpoint
        }
        let after = provider.endpoint[range.upperBound...]
        let host = after.split(separator: "/").first.map(String.init) ?? ""
        return host.isBlank ? "未填写" : host
    }
}
