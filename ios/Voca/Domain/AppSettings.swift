import Foundation

// MARK: - 语音表单字段与音色选项

public struct SpeechCredentialField: Identifiable, Hashable, Sendable {
    public let key: String
    public let label: String
    public let secret: Bool

    public var id: String { key }

    public init(key: String, label: String, secret: Bool = false) {
        self.key = key
        self.label = label
        self.secret = secret
    }

    public static let apiKey = SpeechCredentialField(key: "key", label: "API Key", secret: true)
    public static let azureKey = SpeechCredentialField(key: "key", label: "密钥", secret: true)
    public static let azureRegion = SpeechCredentialField(key: "region", label: "区域", secret: false)
    public static let appId = SpeechCredentialField(key: "appId", label: "AppID", secret: false)
    public static let secretId = SpeechCredentialField(key: "secretId", label: "SecretID", secret: false)
    public static let secretKey = SpeechCredentialField(key: "secretKey", label: "SecretKey", secret: true)
}

public struct VoiceOption: Identifiable, Codable, Hashable, Sendable {
    public let id: String
    public let style: String
    public let name: String
    public let isDefault: Bool
    public let group: String

    public init(
        id: String,
        style: String,
        name: String? = nil,
        isDefault: Bool = false,
        group: String = ""
    ) {
        self.id = id
        self.style = style
        self.name = name ?? id
        self.isDefault = isDefault
        self.group = group
    }
}

// MARK: - 语音识别（ASR）

public enum AsrVendor: String, CaseIterable, Codable, Hashable, Sendable {
    case qwen = "Qwen"
    case doubao = "Doubao"
    case tencent = "Tencent"
    case gemini = "Gemini"
    case openAi = "OpenAi"

    public var key: String { rawValue.lowercased() }

    public var label: String {
        switch self {
        case .qwen: return "千问语音识别"
        case .doubao: return "豆包语音识别"
        case .tencent: return "腾讯云语音识别"
        case .gemini: return "Gemini 语音识别"
        case .openAi: return "OpenAI 语音识别"
        }
    }

    public var defaultModel: String {
        switch self {
        case .qwen: return "qwen-audio-3.1-asr-flash"
        case .doubao: return "volc.seedasr.auc"
        case .tencent: return "Hy-ASR-3.0-preview"
        case .gemini: return "gemini-3.5-transcribe"
        case .openAi: return "gpt-transcribe"
        }
    }

    public var fields: [SpeechCredentialField] {
        switch self {
        case .tencent:
            return [.appId, .secretId, .secretKey]
        case .qwen, .doubao, .gemini, .openAi:
            return [.apiKey]
        }
    }

    public func readFields(_ settings: AsrSettings) -> [String: String] {
        switch self {
        case .tencent:
            return [
                "appId": settings.tencentAppId,
                "secretId": settings.tencentSecretId,
                "secretKey": settings.tencentSecretKey,
            ]
        case .qwen, .doubao, .gemini, .openAi:
            return ["key": settings.keyOf(self)]
        }
    }
}

public struct AsrSettings: Hashable, Sendable {
    public var provider: AsrVendor?
    public var qwenApiKey: String
    public var doubaoApiKey: String
    public var tencentAppId: String
    public var tencentSecretId: String
    public var tencentSecretKey: String
    public var geminiKey: String
    public var openAiKey: String

    public init(
        provider: AsrVendor? = nil,
        qwenApiKey: String = "",
        doubaoApiKey: String = "",
        tencentAppId: String = "",
        tencentSecretId: String = "",
        tencentSecretKey: String = "",
        geminiKey: String = "",
        openAiKey: String = ""
    ) {
        self.provider = provider
        self.qwenApiKey = qwenApiKey
        self.doubaoApiKey = doubaoApiKey
        self.tencentAppId = tencentAppId
        self.tencentSecretId = tencentSecretId
        self.tencentSecretKey = tencentSecretKey
        self.geminiKey = geminiKey
        self.openAiKey = openAiKey
    }

    public func keyOf(_ vendor: AsrVendor) -> String {
        switch vendor {
        case .qwen: return qwenApiKey
        case .doubao: return doubaoApiKey
        case .tencent: return tencentSecretKey
        case .gemini: return geminiKey
        case .openAi: return openAiKey
        }
    }

    public func fieldsOf(_ vendor: AsrVendor) -> [String: String] {
        vendor.readFields(self)
    }

    public func ready(_ vendor: AsrVendor) -> Bool {
        switch vendor {
        case .tencent:
            return !tencentAppId.isBlank && !tencentSecretId.isBlank && !tencentSecretKey.isBlank
        case .qwen, .doubao, .gemini, .openAi:
            return !keyOf(vendor).isBlank
        }
    }

    public var ready: Bool {
        provider.map(ready) ?? false
    }

    public var resolvedProvider: AsrVendor? {
        guard let p = provider, ready(p) else { return nil }
        return p
    }

    public var activeKey: String {
        provider.map(keyOf) ?? ""
    }

    public func withKey(_ vendor: AsrVendor, _ key: String) -> AsrSettings {
        var copy = self
        let trimmed = key.trimmingCharacters(in: .whitespacesAndNewlines)
        switch vendor {
        case .qwen: copy.qwenApiKey = trimmed
        case .doubao: copy.doubaoApiKey = trimmed
        case .tencent: copy.tencentSecretKey = trimmed
        case .gemini: copy.geminiKey = trimmed
        case .openAi: copy.openAiKey = trimmed
        }
        return copy
    }

    public func withTencent(appId: String, secretId: String, secretKey: String) -> AsrSettings {
        var copy = self
        copy.tencentAppId = appId.trimmingCharacters(in: .whitespacesAndNewlines)
        copy.tencentSecretId = secretId.trimmingCharacters(in: .whitespacesAndNewlines)
        copy.tencentSecretKey = secretKey.trimmingCharacters(in: .whitespacesAndNewlines)
        return copy
    }

    public func saved(_ vendor: AsrVendor, key: String) -> AsrSettings {
        withKey(vendor, key).selectIfReady(vendor)
    }

    public func apply(_ vendor: AsrVendor, values: [String: String]) -> AsrSettings {
        let updated: AsrSettings
        switch vendor {
        case .tencent:
            updated = withTencent(
                appId: values["appId"] ?? "",
                secretId: values["secretId"] ?? "",
                secretKey: values["secretKey"] ?? ""
            )
        case .qwen, .doubao, .gemini, .openAi:
            updated = withKey(vendor, values["key"] ?? "")
        }
        return updated.selectIfReady(vendor)
    }

    public func select(_ vendor: AsrVendor) -> AsrSettings {
        var copy = self
        copy.provider = vendor
        return copy
    }

    public func selectIfReady(_ vendor: AsrVendor) -> AsrSettings {
        ready(vendor) ? select(vendor) : self
    }

    public func cleared(_ vendor: AsrVendor) -> AsrSettings {
        var rest: AsrSettings
        switch vendor {
        case .tencent:
            rest = self
            rest.tencentAppId = ""
            rest.tencentSecretId = ""
            rest.tencentSecretKey = ""
        case .qwen, .doubao, .gemini, .openAi:
            rest = withKey(vendor, "")
        }
        if provider != vendor { return rest }
        rest.provider = AsrVendor.allCases.first { $0 != vendor && rest.ready($0) }
        return rest
    }
}

// MARK: - 语音合成（TTS）

public enum TtsVendor: String, CaseIterable, Codable, Hashable, Sendable {
    case qwen = "Qwen"
    case doubao = "Doubao"
    case tencent = "Tencent"
    case gemini = "Gemini"
    case openAi = "OpenAi"
    case azure = "Azure"

    public var key: String { rawValue.lowercased() }

    public var label: String {
        switch self {
        case .qwen: return "千问语音合成"
        case .doubao: return "豆包语音合成"
        case .tencent: return "腾讯云语音合成"
        case .gemini: return "Gemini 语音合成"
        case .openAi: return "OpenAI 语音合成"
        case .azure: return "微软 Azure 语音合成"
        }
    }

    public var defaultModel: String {
        switch self {
        case .qwen: return "qwen-audio-3.1-tts-flash"
        case .doubao: return "doubao-seed-tts-3.0"
        case .tencent: return "stream_wsv2"
        case .gemini: return "gemini-3.8-flash-tts"
        case .openAi: return "gpt-realtime-2.1-mini"
        case .azure: return "en-US-Ava:DragonHDLatestNeural"
        }
    }

    public var fields: [SpeechCredentialField] {
        switch self {
        case .tencent:
            return [.appId, .secretId, .secretKey]
        case .azure:
            return [.azureKey, .azureRegion]
        case .qwen, .doubao, .gemini, .openAi:
            return [.apiKey]
        }
    }

    public func readFields(_ settings: TtsSettings) -> [String: String] {
        switch self {
        case .tencent:
            return [
                "appId": settings.tencentAppId,
                "secretId": settings.tencentSecretId,
                "secretKey": settings.tencentSecretKey,
            ]
        case .azure:
            return [
                "key": settings.azureKey,
                "region": settings.azureRegion,
            ]
        case .qwen, .doubao, .gemini, .openAi:
            return ["key": settings.keyOf(self)]
        }
    }
}

public struct TtsSettings: Hashable, Sendable {
    public var provider: TtsVendor?
    public var qwenApiKey: String
    public var doubaoApiKey: String
    public var tencentAppId: String
    public var tencentSecretId: String
    public var tencentSecretKey: String
    public var geminiKey: String
    public var openAiKey: String
    public var azureKey: String
    public var azureRegion: String
    public var voices: [TtsVendor: String]

    public init(
        provider: TtsVendor? = nil,
        qwenApiKey: String = "",
        doubaoApiKey: String = "",
        tencentAppId: String = "",
        tencentSecretId: String = "",
        tencentSecretKey: String = "",
        geminiKey: String = "",
        openAiKey: String = "",
        azureKey: String = "",
        azureRegion: String = "",
        voices: [TtsVendor: String] = [:]
    ) {
        self.provider = provider
        self.qwenApiKey = qwenApiKey
        self.doubaoApiKey = doubaoApiKey
        self.tencentAppId = tencentAppId
        self.tencentSecretId = tencentSecretId
        self.tencentSecretKey = tencentSecretKey
        self.geminiKey = geminiKey
        self.openAiKey = openAiKey
        self.azureKey = azureKey
        self.azureRegion = azureRegion
        self.voices = voices
    }

    public func keyOf(_ vendor: TtsVendor) -> String {
        switch vendor {
        case .qwen: return qwenApiKey
        case .doubao: return doubaoApiKey
        case .tencent: return tencentSecretKey
        case .gemini: return geminiKey
        case .openAi: return openAiKey
        case .azure: return azureKey
        }
    }

    public func fieldsOf(_ vendor: TtsVendor) -> [String: String] {
        vendor.readFields(self)
    }

    public func ready(_ vendor: TtsVendor) -> Bool {
        switch vendor {
        case .tencent:
            return !tencentAppId.isBlank && !tencentSecretId.isBlank && !tencentSecretKey.isBlank
        case .azure:
            return !azureKey.isBlank && !azureRegion.isBlank
        case .qwen, .doubao, .gemini, .openAi:
            return !keyOf(vendor).isBlank
        }
    }

    public var ready: Bool {
        provider.map(ready) ?? false
    }

    public var resolvedProvider: TtsVendor? {
        guard let p = provider, ready(p) else { return nil }
        return p
    }

    public func voiceOf(_ vendor: TtsVendor) -> String {
        TtsVoiceCatalog.resolve(vendor, voices[vendor])
    }

    public var voice: String {
        provider.map(voiceOf) ?? ""
    }

    public func withKey(_ vendor: TtsVendor, _ key: String) -> TtsSettings {
        var copy = self
        let trimmed = key.trimmingCharacters(in: .whitespacesAndNewlines)
        switch vendor {
        case .qwen: copy.qwenApiKey = trimmed
        case .doubao: copy.doubaoApiKey = trimmed
        case .tencent: copy.tencentSecretKey = trimmed
        case .gemini: copy.geminiKey = trimmed
        case .openAi: copy.openAiKey = trimmed
        case .azure: copy.azureKey = trimmed
        }
        return copy
    }

    public func withTencent(appId: String, secretId: String, secretKey: String) -> TtsSettings {
        var copy = self
        copy.tencentAppId = appId.trimmingCharacters(in: .whitespacesAndNewlines)
        copy.tencentSecretId = secretId.trimmingCharacters(in: .whitespacesAndNewlines)
        copy.tencentSecretKey = secretKey.trimmingCharacters(in: .whitespacesAndNewlines)
        return copy
    }

    public func withAzure(key: String, region: String) -> TtsSettings {
        var copy = self
        copy.azureKey = key.trimmingCharacters(in: .whitespacesAndNewlines)
        copy.azureRegion = region.trimmingCharacters(in: .whitespacesAndNewlines)
        return copy
    }

    public func withVoice(_ vendor: TtsVendor, _ voice: String) -> TtsSettings {
        var copy = self
        copy.voices[vendor] = voice
        return copy
    }

    public func apply(_ vendor: TtsVendor, values: [String: String], voice: String? = nil) -> TtsSettings {
        let targetVoice = voice ?? voiceOf(vendor)
        let updated: TtsSettings
        switch vendor {
        case .tencent:
            updated = withTencent(
                appId: values["appId"] ?? "",
                secretId: values["secretId"] ?? "",
                secretKey: values["secretKey"] ?? ""
            )
        case .azure:
            updated = withAzure(key: values["key"] ?? "", region: values["region"] ?? "")
        case .qwen, .doubao, .gemini, .openAi:
            updated = withKey(vendor, values["key"] ?? "")
        }
        return updated.withVoice(vendor, targetVoice).selectIfReady(vendor)
    }

    public func select(_ vendor: TtsVendor) -> TtsSettings {
        var copy = self
        copy.provider = vendor
        return copy
    }

    public func selectIfReady(_ vendor: TtsVendor) -> TtsSettings {
        ready(vendor) ? select(vendor) : self
    }

    public func cleared(_ vendor: TtsVendor) -> TtsSettings {
        var rest: TtsSettings
        switch vendor {
        case .tencent:
            rest = self
            rest.tencentAppId = ""
            rest.tencentSecretId = ""
            rest.tencentSecretKey = ""
        case .azure:
            rest = self
            rest.azureKey = ""
            rest.azureRegion = ""
        case .qwen, .doubao, .gemini, .openAi:
            rest = withKey(vendor, "")
        }
        if provider != vendor { return rest }
        rest.provider = TtsVendor.allCases.first { $0 != vendor && rest.ready($0) }
        return rest
    }
}

// MARK: - 对话与文本分析

public enum AuthKind: String, CaseIterable, Codable, Hashable, Sendable {
    case bearer = "Bearer"
    case header = "Header"
    case query = "Query"
}

public struct AnalysisCredentials: Codable, Hashable, Sendable {
    public var apiKey: String
    public var model: String
    public var endpoint: String
    public var authKind: AuthKind?
    public var authName: String
    public var authPrefix: String

    public init(
        apiKey: String = "",
        model: String = "",
        endpoint: String = "",
        authKind: AuthKind? = nil,
        authName: String = "",
        authPrefix: String = ""
    ) {
        self.apiKey = apiKey
        self.model = model
        self.endpoint = endpoint
        self.authKind = authKind
        self.authName = authName
        self.authPrefix = authPrefix
    }

    public var ready: Bool { !apiKey.isBlank }
}

public struct AnalysisSettings: Hashable, Sendable {
    public var provider: String
    public var saved: [String: AnalysisCredentials]
    public var thinking: Bool

    public init(
        provider: String = "",
        saved: [String: AnalysisCredentials] = [:],
        thinking: Bool = false
    ) {
        self.provider = provider
        self.saved = saved
        self.thinking = thinking
    }

    public func of(_ id: String) -> AnalysisCredentials {
        saved[id] ?? AnalysisCredentials()
    }

    public var active: AnalysisCredentials { of(provider) }

    public func amend(_ id: String, _ transform: (AnalysisCredentials) -> AnalysisCredentials) -> AnalysisSettings {
        var copy = self
        copy.saved[id] = transform(of(id))
        return copy
    }

    public func select(_ id: String) -> AnalysisSettings {
        var copy = self
        copy.provider = id
        return copy
    }

    public func selectIfReady(_ id: String) -> AnalysisSettings {
        of(id).ready ? select(id) : self
    }

    public func cleared(_ id: String) -> AnalysisSettings {
        var rest = self
        rest.saved.removeValue(forKey: id)
        if provider != id { return rest }
        rest.provider = rest.saved.first(where: { $0.value.ready })?.key ?? ""
        return rest
    }

    public var apiKey: String { active.apiKey }
    public var model: String { active.model }
    public var endpoint: String { active.endpoint }
    public var authKind: AuthKind? { active.authKind }
    public var authName: String { active.authName }
    public var authPrefix: String { active.authPrefix }
}

// MARK: - 发音评测（Assessor）

public struct CredentialField: Identifiable, Sendable {
    public let key: String
    public let label: String
    public let secret: Bool
    public let read: @Sendable (AssessorSettings) -> String

    public var id: String { key }

    public init(
        key: String,
        label: String,
        secret: Bool = false,
        read: @escaping @Sendable (AssessorSettings) -> String
    ) {
        self.key = key
        self.label = label
        self.secret = secret
        self.read = read
    }
}

public enum AssessorProvider: String, CaseIterable, Codable, Hashable, Sendable {
    case none = "None"
    case azure = "Azure"
    case tencent = "Tencent"
    case xfyun = "Xfyun"

    public var key: String { rawValue.lowercased() }

    public var label: String {
        switch self {
        case .none: return "未选择"
        case .azure: return "微软 Azure 语音评测"
        case .tencent: return "腾讯智聆口语评测"
        case .xfyun: return "讯飞评测流式版"
        }
    }

    public var fields: [CredentialField] {
        switch self {
        case .none:
            return []
        case .azure:
            return [
                CredentialField(key: "key", label: "密钥", secret: true) { $0.azureKey },
                CredentialField(key: "region", label: "区域") { $0.azureRegion },
            ]
        case .tencent:
            return [
                CredentialField(key: "appId", label: "AppID") { $0.tencentAppId },
                CredentialField(key: "secretId", label: "SecretID", secret: true) { $0.tencentSecretId },
                CredentialField(key: "secretKey", label: "SecretKey", secret: true) { $0.tencentSecretKey },
            ]
        case .xfyun:
            return [
                CredentialField(key: "appId", label: "AppID") { $0.xfyunAppId },
                CredentialField(key: "apiKey", label: "APIKey", secret: true) { $0.xfyunApiKey },
                CredentialField(key: "apiSecret", label: "APISecret", secret: true) { $0.xfyunApiSecret },
            ]
        }
    }

    public func detail(_ assessor: AssessorSettings) -> String {
        switch self {
        case .none:
            return ""
        case .azure:
            let region = assessor.azureRegion.trimmingCharacters(in: .whitespacesAndNewlines)
            return region.isEmpty ? "密钥与区域" : region
        case .tencent, .xfyun:
            return fields.map(\.label).joined(separator: "、")
        }
    }
}

public struct AssessorSettings: Hashable, Sendable {
    public var provider: AssessorProvider
    public var azureKey: String
    public var azureRegion: String
    public var tencentAppId: String
    public var tencentSecretId: String
    public var tencentSecretKey: String
    public var xfyunAppId: String
    public var xfyunApiKey: String
    public var xfyunApiSecret: String

    public init(
        provider: AssessorProvider = .none,
        azureKey: String = "",
        azureRegion: String = "",
        tencentAppId: String = "",
        tencentSecretId: String = "",
        tencentSecretKey: String = "",
        xfyunAppId: String = "",
        xfyunApiKey: String = "",
        xfyunApiSecret: String = ""
    ) {
        self.provider = provider
        self.azureKey = azureKey
        self.azureRegion = azureRegion
        self.tencentAppId = tencentAppId
        self.tencentSecretId = tencentSecretId
        self.tencentSecretKey = tencentSecretKey
        self.xfyunAppId = xfyunAppId
        self.xfyunApiKey = xfyunApiKey
        self.xfyunApiSecret = xfyunApiSecret
    }

    public func ready(_ vendor: AssessorProvider) -> Bool {
        switch vendor {
        case .azure:
            return !azureKey.isBlank && !azureRegion.isBlank
        case .tencent:
            return !tencentAppId.isBlank && !tencentSecretId.isBlank && !tencentSecretKey.isBlank
        case .xfyun:
            return !xfyunAppId.isBlank && !xfyunApiKey.isBlank && !xfyunApiSecret.isBlank
        case .none:
            return false
        }
    }

    public var resolvedProvider: AssessorProvider {
        ready(provider) ? provider : .none
    }

    public func select(_ vendor: AssessorProvider) -> AssessorSettings {
        guard ready(vendor) else { return self }
        var copy = self
        copy.provider = vendor
        return copy
    }

    public func withAzure(key: String, region: String) -> AssessorSettings {
        var copy = self
        copy.azureKey = key.trimmingCharacters(in: .whitespacesAndNewlines)
        copy.azureRegion = region.trimmingCharacters(in: .whitespacesAndNewlines)
        return copy.select(.azure)
    }

    public func withTencent(appId: String, secretId: String, secretKey: String) -> AssessorSettings {
        var copy = self
        copy.tencentAppId = appId.trimmingCharacters(in: .whitespacesAndNewlines)
        copy.tencentSecretId = secretId.trimmingCharacters(in: .whitespacesAndNewlines)
        copy.tencentSecretKey = secretKey.trimmingCharacters(in: .whitespacesAndNewlines)
        return copy.select(.tencent)
    }

    public func withXfyun(appId: String, apiKey: String, apiSecret: String) -> AssessorSettings {
        var copy = self
        copy.xfyunAppId = appId.trimmingCharacters(in: .whitespacesAndNewlines)
        copy.xfyunApiKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        copy.xfyunApiSecret = apiSecret.trimmingCharacters(in: .whitespacesAndNewlines)
        return copy.select(.xfyun)
    }

    public func apply(_ vendor: AssessorProvider, values: [String: String]) -> AssessorSettings {
        switch vendor {
        case .azure:
            return withAzure(key: values["key"] ?? "", region: values["region"] ?? "")
        case .tencent:
            return withTencent(
                appId: values["appId"] ?? "",
                secretId: values["secretId"] ?? "",
                secretKey: values["secretKey"] ?? ""
            )
        case .xfyun:
            return withXfyun(
                appId: values["appId"] ?? "",
                apiKey: values["apiKey"] ?? "",
                apiSecret: values["apiSecret"] ?? ""
            )
        case .none:
            return self
        }
    }

    public func cleared(_ vendor: AssessorProvider) -> AssessorSettings {
        var rest = self
        switch vendor {
        case .azure:
            rest.azureKey = ""
            rest.azureRegion = ""
        case .tencent:
            rest.tencentAppId = ""
            rest.tencentSecretId = ""
            rest.tencentSecretKey = ""
        case .xfyun:
            rest.xfyunAppId = ""
            rest.xfyunApiKey = ""
            rest.xfyunApiSecret = ""
        case .none:
            return self
        }
        if provider != vendor { return rest }
        rest.provider = AssessorProvider.allCases.first { $0 != vendor && rest.ready($0) } ?? .none
        return rest
    }
}

// MARK: - 顶层应用配置

public struct AppSettings: Hashable, Sendable {
    public var asr: AsrSettings
    public var tts: TtsSettings
    public var analysis: AnalysisSettings
    public var assessor: AssessorSettings
    public var prompt: String
    public var hosted: HostedSettings
    public var onboardingCompleted: Bool

    public init(
        asr: AsrSettings = AsrSettings(),
        tts: TtsSettings = TtsSettings(),
        analysis: AnalysisSettings = AnalysisSettings(),
        assessor: AssessorSettings = AssessorSettings(),
        prompt: String = "",
        hosted: HostedSettings = HostedSettings(),
        onboardingCompleted: Bool = false
    ) {
        self.asr = asr
        self.tts = tts
        self.analysis = analysis
        self.assessor = assessor
        self.prompt = prompt
        self.hosted = hosted
        self.onboardingCompleted = onboardingCompleted
    }
}

extension String {
    var isBlank: Bool {
        trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
}
