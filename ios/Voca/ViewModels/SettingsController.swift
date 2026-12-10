import Combine
import Foundation

/// 设置页、四组供应商配置、模型目录、全局记忆与托管运行时治理的统一控制器。
@MainActor
public final class SettingsController: ObservableObject {
    private static let tag = "SettingsController"

    @Published public private(set) var settings: AppSettings
    @Published public private(set) var providers: [ProviderLine]
    @Published public private(set) var textProviders: [TextProvider] = TextProviderCatalog.all
    @Published public private(set) var modelsByProvider: [String: [TextModel]] = [:] {
        didSet {
            rebuildTextProviders()
        }
    }
    @Published public private(set) var loadingModelsProvider: String?
    @Published public private(set) var probingGroup: ProviderGroup?
    @Published public private(set) var memoryText: String = ""
    @Published public private(set) var memoryUpdatedAt: Int64 = 0
    @Published public private(set) var remoteConfig: RemoteConfig

    public let settingsStore: SettingsStore
    public let modelCatalogStore: ModelCatalogStore
    public let modelCatalogFetcher: ModelCatalogFetching
    public let memoryLedger: MemoryLedger
    public let remoteConfigStore: RemoteConfigStore
    public let clientReporter: ClientReporter

    public var onHostedCredits: (@Sendable (Int64) -> Void)?
    public var onHostedAutoRenewed: (@Sendable (Int64) -> Void)?

    private let onNotice: @MainActor (String) -> Void
    private var cancellables = Set<AnyCancellable>()
    private var modelTasks: [String: Task<[TextModel], Never>] = [:]
    private var probeTask: Task<ProbeResult, Never>?

    public init(
        settingsStore: SettingsStore,
        modelCatalogStore: ModelCatalogStore,
        modelCatalogFetcher: ModelCatalogFetching = ModelCatalogFetcher(),
        memoryLedger: MemoryLedger,
        remoteConfigStore: RemoteConfigStore,
        clientReporter: ClientReporter,
        onNotice: @escaping @MainActor (String) -> Void = { _ in }
    ) {
        self.settingsStore = settingsStore
        self.modelCatalogStore = modelCatalogStore
        self.modelCatalogFetcher = modelCatalogFetcher
        self.memoryLedger = memoryLedger
        self.remoteConfigStore = remoteConfigStore
        self.clientReporter = clientReporter
        self.onNotice = onNotice

        let initial = settingsStore.settings
        self.settings = initial
        self.providers = SettingsProjection.providerLines(initial)
        self.remoteConfig = remoteConfigStore.config

        settingsStore.$settings
            .receive(on: RunLoop.main)
            .sink { [weak self] next in
                guard let self else { return }
                self.settings = next
                self.providers = SettingsProjection.providerLines(next)
            }
            .store(in: &cancellables)

        remoteConfigStore.$config
            .receive(on: RunLoop.main)
            .sink { [weak self] cfg in
                self?.remoteConfig = cfg
            }
            .store(in: &cancellables)
    }

    deinit {
        modelTasks.values.forEach { $0.cancel() }
        probeTask?.cancel()
    }

    // MARK: - Lifecycle & Hosted Governance

    /// 启动初始化：载入本地记忆与各家已缓存模型目录，托管显式开启时才同步治理配置与崩溃日志。
    public func loadInitial() async {
        let mem = await memoryLedger.load()
        memoryText = mem.text
        memoryUpdatedAt = mem.updatedAt

        var cached: [String: [TextModel]] = [:]
        for provider in TextProviderCatalog.all {
            let list = await modelCatalogStore.models(providerId: provider.id)
            if !list.isEmpty {
                cached[provider.id] = list
            }
        }
        modelsByProvider = cached

        if settings.hosted.enabled {
            await syncHostedRuntime()
        }
    }

    /// 托管模式显式开启时才允许访问 `voca-server` 治理接口（崩溃上报、远端配置与匿名遥测）。
    public func syncHostedRuntime() async {
        let hosted = settings.hosted
        guard hosted.enabled else { return }
        let baseUrl = hosted.normalizedBaseUrl
        guard !baseUrl.isBlank else { return }

        _ = await clientReporter.uploadPendingCrash(baseUrl: baseUrl)
        _ = await remoteConfigStore.refresh(baseUrl: baseUrl)
        await maybeFlushTelemetry()
    }

    public func maybeFlushTelemetry() async {
        let hosted = settings.hosted
        guard hosted.enabled else { return }
        let baseUrl = hosted.normalizedBaseUrl
        guard !baseUrl.isBlank else { return }
        let transport = clientReporter.telemetryTransport(baseUrl: baseUrl)
        _ = await Telemetry.shared.flush(transport: transport)
    }

    public func checkForUpdates() async -> UpdateCheckResult {
        let baseUrl = settings.hosted.normalizedBaseUrl
        guard !baseUrl.isBlank else {
            return .failed(ProviderFault.hostedUnavailable)
        }
        return await remoteConfigStore.checkUpdate(baseUrl: baseUrl)
    }

    public func submitFeedback(
        message: String,
        contact: String = "",
        attachDiagLog: Bool = true
    ) async -> FeedbackResult {
        let baseUrl = settings.hosted.normalizedBaseUrl
        let token = settings.hosted.signedIn ? settings.hosted.sessionToken : nil
        return await clientReporter.submitFeedback(
            baseUrl: baseUrl,
            message: message,
            contact: contact,
            attachDiagLog: attachDiagLog,
            sessionToken: token
        )
    }

    @discardableResult
    public func uploadDiagLog(reason: String = "manual") async -> Bool {
        let baseUrl = settings.hosted.normalizedBaseUrl
        let token = settings.hosted.signedIn ? settings.hosted.sessionToken : nil
        let ok = await clientReporter.uploadDiagLog(baseUrl: baseUrl, reason: reason, sessionToken: token)
        onNotice(ok ? "诊断日志已上传" : "诊断日志上传失败，请稍后重试")
        return ok
    }

    // MARK: - General Settings & Memory

    public func updateSettings(_ transform: (AppSettings) -> AppSettings) {
        settingsStore.update(transform)
    }

    public func completeOnboarding() {
        updateSettings { current in
            var copy = current
            copy.onboardingCompleted = true
            return copy
        }
    }

    public func savePrompt(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        updateSettings { current in
            var copy = current
            copy.prompt = trimmed.isEmpty ? settingsStore.defaultPrompt : trimmed
            return copy
        }
    }

    public func resetPrompt() {
        savePrompt(settingsStore.defaultPrompt)
    }

    public func updateMemory(_ text: String) {
        Task { [weak self] in
            guard let self else { return }
            let record = await self.memoryLedger.replace(text: text)
            self.memoryText = record.text
            self.memoryUpdatedAt = record.updatedAt
        }
    }

    public func resetMemory() {
        updateMemory("")
    }

    public func refreshDailyMemory(lexiconProfile: LexiconProfile? = nil) {
        Task { [weak self] in
            guard let self else { return }
            let activeAnalyzer = await self.analyzer()
            let summary = lexiconProfile.flatMap(lexiconProfileSummary)
            if let updated = await self.memoryLedger.refreshDaily(analyzer: activeAnalyzer, lexiconSummary: summary) {
                self.memoryText = updated.text
                self.memoryUpdatedAt = updated.updatedAt
            }
        }
    }

    private func rebuildTextProviders() {
        textProviders = TextProviderCatalog.all.map { base in
            guard let models = modelsByProvider[base.id], !models.isEmpty else { return base }
            return TextProvider(
                id: base.id,
                label: base.label,
                endpoint: base.endpoint,
                auth: base.auth,
                models: models,
                headers: base.headers,
                jsonMode: base.jsonMode,
                custom: base.custom,
                thinkingOff: base.thinkingOff,
                protocol: base.protocol
            )
        }
    }

    // MARK: - 4 Provider Groups (ASR / Text / TTS / Assessor)

    public func saveAsr(_ vendor: AsrVendor, values: [String: String]) {
        updateSettings { current in
            var copy = current
            copy.asr = current.asr.apply(vendor, values: values)
            return copy
        }
    }

    public func selectAsr(_ vendor: AsrVendor) {
        updateSettings { current in
            var copy = current
            copy.asr = current.asr.selectIfReady(vendor)
            return copy
        }
    }

    public func clearAsr(_ vendor: AsrVendor) {
        updateSettings { current in
            var copy = current
            copy.asr = current.asr.cleared(vendor)
            return copy
        }
    }

    public func saveAnalysis(
        providerId: String,
        apiKey: String,
        model: String,
        endpoint: String = "",
        authKind: AuthKind? = nil,
        authName: String = "",
        authPrefix: String = ""
    ) {
        let cleanKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanModel = model.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanEndpoint = endpoint.trimmingCharacters(in: .whitespacesAndNewlines)
        updateSettings { current in
            var copy = current
            var nextAnalysis = current.analysis.amend(providerId) { existing in
                AnalysisCredentials(
                    apiKey: cleanKey,
                    model: cleanModel.isEmpty ? existing.model : cleanModel,
                    endpoint: cleanEndpoint,
                    authKind: authKind ?? existing.authKind,
                    authName: authName.trimmingCharacters(in: .whitespacesAndNewlines),
                    authPrefix: authPrefix
                )
            }
            nextAnalysis = nextAnalysis.selectIfReady(providerId)
            copy.analysis = nextAnalysis
            return copy
        }
        if !cleanKey.isBlank {
            Task { [weak self] in
                _ = await self?.refreshModels(providerId: providerId)
            }
        }
    }

    public func selectAnalysis(_ providerId: String) {
        updateSettings { current in
            var copy = current
            copy.analysis = current.analysis.selectIfReady(providerId)
            return copy
        }
    }

    public func selectAnalysisModel(_ providerId: String, modelId: String) {
        let trimmed = modelId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        updateSettings { current in
            var copy = current
            copy.analysis = current.analysis.amend(providerId) { existing in
                var updated = existing
                updated.model = trimmed
                return updated
            }
            return copy
        }
    }

    public func setAnalysisThinking(_ enabled: Bool) {
        updateSettings { current in
            var copy = current
            copy.analysis.thinking = enabled
            return copy
        }
    }

    public func clearAnalysis(_ providerId: String) {
        updateSettings { current in
            var copy = current
            copy.analysis = current.analysis.cleared(providerId)
            return copy
        }
        modelsByProvider.removeValue(forKey: providerId)
        Task { [weak self] in
            await self?.modelCatalogStore.clear(providerId: providerId)
        }
    }

    public func saveTts(_ vendor: TtsVendor, values: [String: String], voice: String? = nil) {
        updateSettings { current in
            var copy = current
            copy.tts = current.tts.apply(vendor, values: values, voice: voice)
            return copy
        }
    }

    public func selectTts(_ vendor: TtsVendor) {
        updateSettings { current in
            var copy = current
            copy.tts = current.tts.selectIfReady(vendor)
            return copy
        }
    }

    public func selectTtsVoice(_ vendor: TtsVendor, voiceId: String) {
        updateSettings { current in
            var copy = current
            copy.tts = current.tts.withVoice(vendor, voiceId)
            return copy
        }
    }

    public func clearTts(_ vendor: TtsVendor) {
        updateSettings { current in
            var copy = current
            copy.tts = current.tts.cleared(vendor)
            return copy
        }
    }

    public func saveAssessor(_ provider: AssessorProvider, values: [String: String]) {
        updateSettings { current in
            var copy = current
            copy.assessor = current.assessor.apply(provider, values: values)
            return copy
        }
    }

    public func selectAssessor(_ provider: AssessorProvider) {
        updateSettings { current in
            var copy = current
            copy.assessor = current.assessor.select(provider)
            return copy
        }
    }

    public func clearAssessor(_ provider: AssessorProvider) {
        updateSettings { current in
            var copy = current
            copy.assessor = current.assessor.cleared(provider)
            return copy
        }
    }

    // MARK: - Model Catalog

    /// 优先返回本地缓存，若缓存为空且已有有效凭据则自动拉取线上清单。
    @discardableResult
    public func loadModels(providerId: String) async -> [TextModel] {
        let cached = await modelCatalogStore.models(providerId: providerId)
        if !cached.isEmpty {
            modelsByProvider[providerId] = cached
            autoSelectModelIfBlank(providerId: providerId, models: cached)
            return cached
        }
        return await refreshModels(providerId: providerId)
    }

    @discardableResult
    public func refreshModels(
        providerId: String,
        apiKey: String? = nil,
        endpoint: String? = nil,
        auth: AuthSpec? = nil
    ) async -> [TextModel] {
        guard let provider = TextProviderCatalog.of(providerId) else { return [] }
        let creds = settings.analysis.of(providerId)
        let resolvedKey = (apiKey ?? creds.apiKey).trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedEndpoint = (endpoint ?? (creds.endpoint.isBlank ? provider.endpoint : creds.endpoint))
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let resolvedAuth = auth ?? creds.resolvedAuthSpec(for: provider)

        if resolvedKey.isBlank || resolvedEndpoint.isBlank {
            modelsByProvider[providerId] = []
            return []
        }

        modelTasks[providerId]?.cancel()
        loadingModelsProvider = providerId

        let task = Task<[TextModel], Never> { [modelCatalogStore, modelCatalogFetcher] in
            await modelCatalogStore.refresh(
                provider: provider,
                apiKey: resolvedKey,
                endpoint: resolvedEndpoint,
                auth: resolvedAuth,
                fetcher: modelCatalogFetcher
            )
        }
        modelTasks[providerId] = task
        let result = await task.value
        if loadingModelsProvider == providerId {
            loadingModelsProvider = nil
        }
        if !Task.isCancelled {
            modelsByProvider[providerId] = result
            autoSelectModelIfBlank(providerId: providerId, models: result)
        }
        return result
    }

    // MARK: - Connectivity Probe

    @discardableResult
    public func probeProvider(_ group: ProviderGroup) async -> ProbeResult {
        probeTask?.cancel()
        probingGroup = group
        defer {
            if probingGroup == group { probingGroup = nil }
        }

        let result: ProbeResult
        switch group {
        case .asr:
            let instance = activeOnlyTranscriber()
            result = await ProviderProbe.probeAsr(instance)
        case .text:
            let instance = await activeOnlyAnalyzer()
            result = await ProviderProbe.probeText(instance)
        case .tts:
            let instance = activeOnlySynthesizer()
            result = await ProviderProbe.probeTts(instance)
        case .assessor:
            let instance = assessor()
            result = await ProviderProbe.probeAssessor(instance)
        }

        switch result {
        case .ok(let latencyMs):
            onNotice("连通正常 · \(latencyMs) ms")
        case .failed(let notice):
            onNotice(notice)
        }
        return result
    }

    // MARK: - Runtime Provider Factories (with Fallback Chains)

    public func transcriber(turnId: String? = nil) -> SpeechTranscriber? {
        if settings.hosted.ready {
            return HostedSpeechTranscriber(
                baseUrl: settings.hosted.normalizedBaseUrl,
                token: settings.hosted.sessionToken,
                turnId: turnId,
                onAutoRenewed: onHostedAutoRenewed ?? { _ in },
                onCredits: onHostedCredits ?? { _ in }
            )
        }
        var ordered: [AsrVendor] = []
        if let active = settings.asr.resolvedProvider {
            ordered.append(active)
        }
        for vendor in AsrVendor.allCases where vendor != settings.asr.resolvedProvider && settings.asr.ready(vendor) {
            ordered.append(vendor)
        }
        let candidates: [(String, SpeechTranscriber)] = ordered.compactMap { vendor in
            let cfg = settings.asr.select(vendor)
            guard let instance = SpeechTranscriberFactory.create(cfg) else { return nil }
            return (vendor.key, instance)
        }
        if candidates.isEmpty { return nil }
        if candidates.count == 1 { return candidates[0].1 }
        return FallbackSpeechTranscriber(candidates: candidates)
    }

    public func analyzer(turnId: String? = nil) async -> TurnAnalyzer? {
        if settings.hosted.ready {
            return hostedTurnAnalyzer(
                hosted: settings.hosted,
                turnId: turnId,
                onAutoRenewed: onHostedAutoRenewed,
                onCredits: onHostedCredits
            )
        }

        var orderedIds: [String] = []
        let primaryId = settings.analysis.provider
        if !primaryId.isBlank && settings.analysis.of(primaryId).ready {
            orderedIds.append(primaryId)
        }
        for provider in TextProviderCatalog.all where provider.id != primaryId && settings.analysis.of(provider.id).ready {
            orderedIds.append(provider.id)
        }
        guard !orderedIds.isEmpty else { return nil }

        var candidates: [(String, TurnAnalyzer)] = []
        for id in orderedIds {
            let models: [TextModel]
            if let cached = modelsByProvider[id], !cached.isEmpty {
                models = cached
            } else {
                let loaded = await modelCatalogStore.models(providerId: id)
                if !loaded.isEmpty { modelsByProvider[id] = loaded }
                models = loaded
            }
            let scoped = settings.analysis.select(id)
            let config = TextEngineConfig.of(scoped, models: models)
            guard config.ready else { continue }
            candidates.append((id, TextEngineFactory.create(config: config)))
        }
        if candidates.isEmpty { return nil }
        if candidates.count == 1 { return candidates[0].1 }
        return FallbackTurnAnalyzer(candidates: candidates)
    }

    public func synthesizer(turnId: String? = nil) -> SpeechSynthesizer? {
        if settings.hosted.ready {
            return HostedSpeechSynthesizer(
                baseUrl: settings.hosted.normalizedBaseUrl,
                token: settings.hosted.sessionToken,
                voice: settings.hosted.resolvedVoice,
                turnId: turnId,
                onAutoRenewed: onHostedAutoRenewed ?? { _ in },
                onCredits: onHostedCredits ?? { _ in }
            )
        }
        var ordered: [TtsVendor] = []
        if let active = settings.tts.resolvedProvider {
            ordered.append(active)
        }
        for vendor in TtsVendor.allCases where vendor != settings.tts.resolvedProvider && settings.tts.ready(vendor) {
            ordered.append(vendor)
        }
        let candidates: [(String, SpeechSynthesizer)] = ordered.compactMap { vendor in
            let cfg = settings.tts.select(vendor)
            guard let instance = SpeechSynthesizerFactory.create(cfg) else { return nil }
            return (vendor.key, instance)
        }
        if candidates.isEmpty { return nil }
        if candidates.count == 1 { return candidates[0].1 }
        return FallbackSpeechSynthesizer(candidates: candidates)
    }

    public func assessor(turnId: String? = nil) -> SpeechAssessor? {
        if settings.hosted.ready {
            return HostedSpeechAssessor(
                baseUrl: settings.hosted.normalizedBaseUrl,
                token: settings.hosted.sessionToken,
                turnId: turnId,
                onAutoRenewed: onHostedAutoRenewed ?? { _ in },
                onCredits: onHostedCredits ?? { _ in }
            )
        }
        return AssessorFactory.create(settings.assessor)
    }

    // MARK: - Private Helpers

    private func autoSelectModelIfBlank(providerId: String, models: [TextModel]) {
        guard !models.isEmpty else { return }
        let current = settings.analysis.of(providerId).model
        if current.isBlank {
            let picked = ModelCatalog.pick(models, current: current)
            if !picked.isBlank {
                selectAnalysisModel(providerId, modelId: picked)
            }
        }
    }

    private func activeOnlyTranscriber() -> SpeechTranscriber? {
        if settings.hosted.ready { return transcriber() }
        return SpeechTranscriberFactory.create(settings.asr)
    }

    private func activeOnlySynthesizer() -> SpeechSynthesizer? {
        if settings.hosted.ready { return synthesizer() }
        return SpeechSynthesizerFactory.create(settings.tts)
    }

    private func activeOnlyAnalyzer() async -> TurnAnalyzer? {
        if settings.hosted.ready { return await analyzer() }
        let id = settings.analysis.provider
        guard !id.isBlank, settings.analysis.of(id).ready else { return nil }
        let models: [TextModel]
        if let cached = modelsByProvider[id], !cached.isEmpty {
            models = cached
        } else {
            models = await modelCatalogStore.models(providerId: id)
        }
        let config = TextEngineConfig.of(settings.analysis, models: models)
        guard config.ready else { return nil }
        return TextEngineFactory.create(config: config)
    }
}
