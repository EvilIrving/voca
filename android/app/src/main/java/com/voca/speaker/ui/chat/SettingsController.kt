package com.voca.speaker.ui.chat

import android.content.Context
import com.voca.speaker.AppContainer
import com.voca.speaker.BuildConfig
import com.voca.speaker.data.ClientReporter
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.FallbackSpeechSynthesizer
import com.voca.speaker.data.FallbackSpeechTranscriber
import com.voca.speaker.data.FallbackTurnAnalyzer
import com.voca.speaker.data.FeedbackResult
import com.voca.speaker.data.MemoryRecord
import com.voca.speaker.data.ProbeResult
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.ProviderProbe
import com.voca.speaker.data.RemoteConfig
import com.voca.speaker.data.RemoteConfigStore
import com.voca.speaker.data.SeedContent
import com.voca.speaker.data.SessionStore
import com.voca.speaker.data.Telemetry
import com.voca.speaker.data.UpdateCheckResult
import com.voca.speaker.data.analysis.ModelCatalog
import com.voca.speaker.data.analysis.ModelCatalogStore
import com.voca.speaker.data.analysis.TextEngineConfig
import com.voca.speaker.data.analysis.TextEngineFactory
import com.voca.speaker.data.analysis.TextModel
import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.data.analysis.TextProviderCatalog
import com.voca.speaker.data.analysis.TurnAnalyzer
import com.voca.speaker.data.analysis.authSpec
import com.voca.speaker.data.assessor.SpeechAssessor
import com.voca.speaker.data.assessor.assessorOf
import com.voca.speaker.data.hosted.HostedSpeechAssessor
import com.voca.speaker.data.hosted.HostedSpeechSynthesizer
import com.voca.speaker.data.hosted.HostedSpeechTranscriber
import com.voca.speaker.data.hosted.hostedTurnAnalyzer
import com.voca.speaker.data.settings.SettingsProjection
import com.voca.speaker.data.settings.SettingsStore
import com.voca.speaker.data.speech.SpeechSynthesizer
import com.voca.speaker.data.speech.SpeechSynthesizerFactory
import com.voca.speaker.data.speech.SpeechTranscriber
import com.voca.speaker.data.speech.SpeechTranscriberFactory
import com.voca.speaker.data.startOfLocalDay
import com.voca.speaker.domain.AnalysisCredentials
import com.voca.speaker.domain.AnalysisSettings
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.AsrVendor
import com.voca.speaker.domain.AssessorProvider
import com.voca.speaker.domain.CoreLexicon
import com.voca.speaker.domain.ProviderGroup
import com.voca.speaker.domain.ProviderLine
import com.voca.speaker.domain.TtsVendor
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.dailyMemoryMaterial
import com.voca.speaker.domain.lexiconProfileSummary
import com.voca.speaker.domain.transcriptLine
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置与记忆控制器：承接四组供应商配置变更、设置页投影、模型清单同步、
 * 全局记忆读写与每日一次跨天刷新，以及按当前配置装配四路服务实现。
 */
class SettingsController(
    private val scope: CoroutineScope,
    private val settingsStore: SettingsStore,
    private val catalogs: ModelCatalogStore,
    private val store: SessionStore,
    private val showNotice: (String) -> Unit,
    private val onHostedCredits: (Long) -> Unit = {},
    private val onHostedAutoRenewed: (Long) -> Unit = {},
    private val remoteConfigStore: RemoteConfigStore? = null,
    private val clientReporter: ClientReporter? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val memoryRewrite: (suspend (current: String, material: String) -> String?)? = null,
    private val probeRunner: (suspend (ProviderGroup, AppSettings) -> ProbeResult)? = null,
    private val lexiconProvider: () -> CoreLexicon = { CoreLexicon.Empty },
) {
    constructor(
        scope: CoroutineScope,
        container: AppContainer,
        showNotice: (String) -> Unit,
        onHostedCredits: (Long) -> Unit = {},
        onHostedAutoRenewed: (Long) -> Unit = {},
    ) : this(
        scope = scope,
        settingsStore = container.settingsStore,
        catalogs = container.modelCatalogStore,
        store = container.sessionStore,
        showNotice = showNotice,
        onHostedCredits = onHostedCredits,
        onHostedAutoRenewed = onHostedAutoRenewed,
        remoteConfigStore = container.remoteConfigStore,
        clientReporter = container.clientReporter,
        ioDispatcher = container.dispatchers.io,
        lexiconProvider = { container.coreLexicon },
    )

    private val memory = MemoryLedger(persist = { store.saveMemory(it) })
    private val telemetryThrottleLock = Any()
    private var lastTelemetryFlushAttemptMs: Long? = null
    private val metaSyncLock = Any()
    private val attemptedMetaSyncKeys = mutableSetOf<String>()

    val settings: StateFlow<AppSettings> = settingsStore.settings
    val defaultPrompt: String get() = settingsStore.defaultPrompt
    val defaultMemory: String get() = SeedContent.DefaultMemory
    val memoryText: StateFlow<String> = memory.text
    private val _memoryUpdatedAt = MutableStateFlow(0L)
    val memoryUpdatedAt: StateFlow<Long> = _memoryUpdatedAt.asStateFlow()
    val remoteConfig: StateFlow<RemoteConfig> =
        remoteConfigStore?.config ?: MutableStateFlow(RemoteConfig()).asStateFlow()

    private val _providers = MutableStateFlow(SettingsProjection.providerLines(settingsStore.settings.value))
    val providers: StateFlow<List<ProviderLine>> = _providers.asStateFlow()

    private val _textProviders = MutableStateFlow(TextProviderCatalog.all)
    val textProviders: StateFlow<List<TextProvider>> = _textProviders.asStateFlow()

    private val _probingGroup = MutableStateFlow<ProviderGroup?>(null)
    val probingGroup: StateFlow<ProviderGroup?> = _probingGroup.asStateFlow()

    /** 冷启动载入供应商投影、缓存模型清单与全局记忆，并异步触发跨天每日记忆刷新。 */
    suspend fun loadInitial() {
        refreshProviders()
        publishCachedModels()
        val record = runSettingsCatching { store.globalMemoryRecord() }.getOrNull()
        memory.seedWith(record?.text ?: SeedContent.DefaultMemory)
        _memoryUpdatedAt.value = record?.updatedAt ?: 0L
        if (record != null) {
            scope.launch { refreshDailyMemory(record) }
        }
    }

    /** 仅在托管模式显式开启时执行后台同步，未开启托管不产生自动外联。 */
    fun syncHostedRuntime(appContext: Context) {
        val baseUrl = activeHostedBaseUrl() ?: return
        val reporter = clientReporter
        val configStore = remoteConfigStore
        if (reporter == null && configStore == null) return
        val ctx = appContext.applicationContext ?: appContext
        scope.launch(ioDispatcher) {
            if (reporter != null) {
                runSettingsCatching { reporter.uploadPendingCrash(ctx, baseUrl) }
                runSettingsCatching { Telemetry.flush(reporter.telemetryTransport(baseUrl)) }
            }
            if (configStore != null) {
                runSettingsCatching { configStore.refresh(baseUrl) }
            }
        }
    }

    /** 仅在托管开启且距上次尝试不少于 60 秒时批量上报本地遥测，避免每轮高频建连。 */
    fun maybeFlushTelemetry() {
        val reporter = clientReporter ?: return
        val baseUrl = activeHostedBaseUrl() ?: return
        if (Telemetry.snapshot(1).isEmpty()) return
        val now = nowMs()
        val shouldFlush = synchronized(telemetryThrottleLock) {
            val last = lastTelemetryFlushAttemptMs
            if (last != null && now >= last && now - last < TELEMETRY_FLUSH_INTERVAL_MS) {
                false
            } else {
                lastTelemetryFlushAttemptMs = now
                true
            }
        }
        if (!shouldFlush) return
        scope.launch(ioDispatcher) {
            runSettingsCatching { Telemetry.flush(reporter.telemetryTransport(baseUrl)) }
        }
    }

    fun refreshRemoteConfig() {
        val target = remoteConfigStore ?: return
        val baseUrl = activeHostedBaseUrl() ?: return
        scope.launch(ioDispatcher) { runSettingsCatching { target.refresh(baseUrl) } }
    }

    /** 用户手动检查更新属于显式外联，未登录托管账号也可向默认托管地址查询。 */
    suspend fun checkForUpdates(): UpdateCheckResult = withContext(ioDispatcher) {
        val target = remoteConfigStore ?: return@withContext UpdateCheckResult.Failed(ProviderFault.HOSTED_UNAVAILABLE)
        target.checkUpdate(explicitHostedBaseUrl())
    }

    suspend fun submitFeedback(
        appContext: Context,
        message: String,
        contact: String,
        includeLog: Boolean,
    ): FeedbackResult = withContext(ioDispatcher) {
        val reporter = clientReporter ?: return@withContext FeedbackResult.Failed(ProviderFault.HOSTED_UNAVAILABLE)
        val ctx = appContext.applicationContext ?: appContext
        val baseUrl = explicitHostedBaseUrl()
        val token = settingsStore.settings.value.hosted.sessionToken.trim().ifBlank { null }
        val snapshot: File? = if (includeLog) DiagLog.exportSnapshot(ctx.cacheDir) else null
        try {
            val fallbackLog = if (includeLog && snapshot == null) DiagLog.readRecent() else null
            reporter.submitFeedback(
                baseUrl = baseUrl,
                message = message,
                contact = contact,
                diagLogFile = snapshot,
                fallbackLogText = fallbackLog,
                sessionToken = token,
            )
        } finally {
            snapshot?.let { file -> runCatching { file.delete() } }
        }
    }

    suspend fun uploadDiagLog(appContext: Context): Boolean = withContext(ioDispatcher) {
        val reporter = clientReporter ?: return@withContext false
        val ctx = appContext.applicationContext ?: appContext
        val baseUrl = explicitHostedBaseUrl()
        val token = settingsStore.settings.value.hosted.sessionToken.trim().ifBlank { null }
        val snapshot = DiagLog.exportSnapshot(ctx.cacheDir) ?: return@withContext false
        try {
            reporter.uploadDiagLog(
                baseUrl = baseUrl,
                diagLogFile = snapshot,
                reason = DIAG_LOG_UPLOAD_REASON,
                sessionToken = token,
            )
        } finally {
            runCatching { snapshot.delete() }
        }
    }

    /** 跨天每日一次记忆刷新：与上次更新时间比较当地零点，当天重复调用自动跳过。 */
    suspend fun refreshDailyMemory(record: MemoryRecord? = null): Boolean {
        val target = record ?: runSettingsCatching { store.globalMemoryRecord() }.getOrNull() ?: return false
        val now = nowMs()
        return runSettingsCatching {
            memory.refreshDaily(
                lastUpdatedAt = target.updatedAt,
                todayStart = startOfLocalDay(now),
                materialProvider = {
                    val turns = store.turnsSince(target.updatedAt + 1, now)
                    val lexicon = withContext(ioDispatcher) { lexiconProvider() }
                    val summary = if (lexicon.isEmpty) {
                        null
                    } else {
                        val userTexts = runSettingsCatching { store.loadUserTexts() }.getOrDefault(emptyList())
                        lexiconProfileSummary(lexicon.diagnose(userTexts))
                    }
                    dailyMemoryMaterial(turns, lexiconSummary = summary)
                },
                rewrite = { current, material ->
                    val custom = memoryRewrite
                    if (custom != null) custom(current, material) else analyzer().memorize(current, material)
                },
            )
        }.getOrDefault(false)
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val before = settingsStore.settings.value
        settingsStore.update(transform)
        val after = settingsStore.settings.value
        refreshProviders()
        if (before.analysis != after.analysis) {
            scope.launch { syncCatalog(before.analysis, after.analysis) }
        }
    }

    fun saveAsr(vendor: AsrVendor, values: Map<String, String>) =
        updateSettings { it.copy(asr = it.asr.apply(vendor, values)) }

    fun selectAsr(vendor: AsrVendor) =
        updateSettings { it.copy(asr = it.asr.selectIfReady(vendor)) }

    fun clearAsr(vendor: AsrVendor) =
        updateSettings { it.copy(asr = it.asr.cleared(vendor)) }

    fun saveAnalysis(providerId: String, credentials: AnalysisCredentials) =
        updateSettings {
            it.copy(
                analysis = it.analysis
                    .amend(providerId) { credentials }
                    .selectIfReady(providerId),
            )
        }

    fun selectAnalysis(providerId: String) =
        updateSettings { it.copy(analysis = it.analysis.selectIfReady(providerId)) }

    fun clearAnalysis(providerId: String) =
        updateSettings { it.copy(analysis = it.analysis.cleared(providerId)) }

    fun saveTts(vendor: TtsVendor, values: Map<String, String>, voice: String? = null) =
        updateSettings {
            it.copy(tts = it.tts.apply(vendor, values, voice ?: it.tts.voiceOf(vendor)))
        }

    fun selectTts(vendor: TtsVendor) =
        updateSettings { it.copy(tts = it.tts.selectIfReady(vendor)) }

    fun selectTtsVoice(vendor: TtsVendor, voice: String) =
        updateSettings { it.copy(tts = it.tts.withVoice(vendor, voice)) }

    fun clearTts(vendor: TtsVendor) =
        updateSettings { it.copy(tts = it.tts.cleared(vendor)) }

    fun saveAssessor(vendor: AssessorProvider, values: Map<String, String>) =
        updateSettings { it.copy(assessor = it.assessor.apply(vendor, values)) }

    fun selectAssessor(vendor: AssessorProvider) =
        updateSettings { it.copy(assessor = it.assessor.select(vendor)) }

    fun clearAssessor(vendor: AssessorProvider) =
        updateSettings { it.copy(assessor = it.assessor.cleared(vendor)) }

    fun savePrompt(prompt: String) =
        updateSettings { it.copy(prompt = prompt) }

    fun resetPrompt() =
        updateSettings { it.copy(prompt = defaultPrompt) }

    fun updateMemory(text: String) {
        scope.launch {
            memory.replace(text)
            _memoryUpdatedAt.value = nowMs()
            showNotice(NOTICE_MEMORY_UPDATED)
        }
    }

    fun resetMemory() = updateMemory(defaultMemory)

    suspend fun nameSession(turns: List<Turn>): String? {
        if (!canNameSession()) return null
        val transcript = turns
            .filter { it.text.isNotBlank() }
            .joinToString("\n", transform = ::transcriptLine)
            .takeIf { it.isNotBlank() }
            ?: return null
        return analyzer().name(transcript)
    }

    fun loadModels(providerId: String) {
        scope.launch {
            publishModels(providerId)
            refreshModels(providerId)
        }
    }

    suspend fun publishCachedModels() {
        TextProviderCatalog.all.forEach { publishModels(it.id) }
    }

    suspend fun publishModels(providerId: String) {
        val models = runSettingsCatching { catalogs.models(providerId) }.getOrDefault(emptyList())
        _textProviders.update { injectModels(it, providerId, models) }
        adoptModel(providerId, models)
    }

    suspend fun refreshModels(providerId: String) {
        val provider = TextProviderCatalog.of(providerId) ?: return
        val credentials = settingsStore.settings.value.analysis.of(providerId)
        val models = runSettingsCatching {
            catalogs.refresh(
                provider = provider,
                apiKey = credentials.apiKey,
                endpoint = credentials.endpoint.ifBlank { provider.endpoint },
                auth = credentials.authSpec(provider),
            )
        }.getOrDefault(emptyList())
        _textProviders.update { injectModels(it, provider.id, models) }
        adoptModel(provider.id, models)
    }

    fun refreshProviders() {
        _providers.value = SettingsProjection.providerLines(settingsStore.settings.value)
    }

    fun canTranscribe(): Boolean {
        val current = settingsStore.settings.value
        return current.hosted.ready || current.asr.ready
    }

    fun canReply(): Boolean {
        val current = settingsStore.settings.value
        return current.hosted.ready || current.analysis.active.ready
    }

    fun canNameSession(): Boolean {
        val current = settingsStore.settings.value
        return current.hosted.ready || current.analysis.apiKey.isNotBlank()
    }

    fun asrVendorLabel(): String {
        val current = settingsStore.settings.value
        return if (current.hosted.ready) "hosted" else current.asr.provider?.key ?: "none"
    }

    fun llmVendorLabel(): String {
        val current = settingsStore.settings.value
        return if (current.hosted.ready) "hosted" else "${current.analysis.provider}/${current.analysis.model}"
    }

    fun ttsVendorLabel(): String = ttsVendorLabelOf(settingsStore.settings.value)

    fun ttsVoiceLabel(): String = ttsVoiceLabelOf(settingsStore.settings.value)

    fun assessorVendorLabel(): String {
        val current = settingsStore.settings.value
        return when {
            current.hosted.ready -> "hosted"
            current.assessor.resolvedProvider != AssessorProvider.None ->
                current.assessor.resolvedProvider.name.lowercase()
            else -> current.analysis.provider.ifBlank { "none" }
        }
    }

    /** 仅探测该组当前生效的供应商（托管开启时走托管网关），拒绝并发重叠探测。 */
    fun probeGroup(group: ProviderGroup) {
        if (!scope.isActive || !_probingGroup.compareAndSet(null, group)) return
        val current = settingsStore.settings.value
        val job = scope.launch(ioDispatcher) {
            try {
                val result = probeRunner?.invoke(group, current) ?: defaultProbe(group, current)
                when (result) {
                    is ProbeResult.Ok -> showNotice("连接正常 · ${result.latencyMs}ms")
                    is ProbeResult.Failed -> showNotice(result.notice)
                }
            } finally {
                _probingGroup.compareAndSet(group, null)
            }
        }
        // scope 在 launch 前一刻被取消时协程体不会运行，补挂完成回调保证探测态必复位。
        job.invokeOnCompletion { _probingGroup.compareAndSet(group, null) }
    }

    fun transcriber(
        current: AppSettings = settingsStore.settings.value,
        turnId: String? = null,
    ): SpeechTranscriber? {
        if (current.hosted.ready) return activeTranscriber(current, turnId)
        val asr = current.asr
        val ordered = buildList {
            asr.resolvedProvider?.let(::add)
            AsrVendor.entries.forEach { vendor ->
                if (vendor !in this && asr.ready(vendor)) add(vendor)
            }
        }
        val candidates = ordered.mapNotNull { vendor ->
            SpeechTranscriberFactory.create(asr.select(vendor))?.let { vendor.key to it }
        }
        return when (candidates.size) {
            0 -> null
            1 -> candidates[0].second
            else -> FallbackSpeechTranscriber(candidates)
        }
    }

    fun synthesizer(
        current: AppSettings = settingsStore.settings.value,
        turnId: String? = null,
    ): SpeechSynthesizer? {
        if (current.hosted.ready) return activeSynthesizer(current, turnId)
        val tts = current.tts
        val ordered = buildList {
            tts.resolvedProvider?.let(::add)
            TtsVendor.entries.forEach { vendor ->
                if (vendor !in this && tts.ready(vendor)) add(vendor)
            }
        }
        val candidates = ordered.mapNotNull { vendor ->
            SpeechSynthesizerFactory.create(tts.select(vendor))?.let { vendor.key to it }
        }
        return when (candidates.size) {
            0 -> null
            1 -> candidates[0].second
            else -> FallbackSpeechSynthesizer(candidates)
        }
    }

    fun assessor(
        current: AppSettings = settingsStore.settings.value,
        turnId: String? = null,
    ): SpeechAssessor? =
        if (current.hosted.ready) {
            HostedSpeechAssessor(
                baseUrl = current.hosted.normalizedBaseUrl,
                token = current.hosted.sessionToken,
                turnId = turnId,
                onCredits = onHostedCredits,
                onAutoRenewed = onHostedAutoRenewed,
            )
        } else {
            assessorOf(current.assessor)
        }

    suspend fun analyzer(
        current: AppSettings = settingsStore.settings.value,
        turnId: String? = null,
    ): TurnAnalyzer {
        if (current.hosted.ready) {
            return hostedTurnAnalyzer(
                current.hosted,
                turnId = turnId,
                onCredits = onHostedCredits,
                onAutoRenewed = onHostedAutoRenewed,
            )
        }
        val analysis = current.analysis
        val orderedIds = buildList {
            if (analysis.provider.isNotBlank() && analysis.of(analysis.provider).ready) {
                add(analysis.provider)
            }
            TextProviderCatalog.all.forEach { provider ->
                if (provider.id !in this && analysis.of(provider.id).ready) add(provider.id)
            }
            analysis.saved.forEach { (id, creds) ->
                if (id !in this && creds.ready) add(id)
            }
        }
        val candidates = orderedIds.mapNotNull { id ->
            val config = textEngineConfigOf(analysis, id)
            if (!config.ready) return@mapNotNull null
            "${config.provider.id}/${config.model}" to TextEngineFactory.create(config)
        }
        return when (candidates.size) {
            0 -> TextEngineFactory.create(textEngineConfigOf(analysis, analysis.provider))
            1 -> candidates[0].second
            else -> FallbackTurnAnalyzer(candidates)
        }
    }

    private suspend fun defaultProbe(group: ProviderGroup, current: AppSettings): ProbeResult = when (group) {
        ProviderGroup.Asr -> ProviderProbe.probeAsr(activeTranscriber(current))
        ProviderGroup.Text -> ProviderProbe.probeText(activeAnalyzer(current))
        ProviderGroup.Tts -> ProviderProbe.probeTts(activeSynthesizer(current))
        ProviderGroup.Assessor -> ProviderProbe.probeAssessor(assessor(current))
    }

    private fun activeTranscriber(current: AppSettings, turnId: String? = null): SpeechTranscriber? =
        if (current.hosted.ready) {
            HostedSpeechTranscriber(
                baseUrl = current.hosted.normalizedBaseUrl,
                token = current.hosted.sessionToken,
                turnId = turnId,
                onCredits = onHostedCredits,
                onAutoRenewed = onHostedAutoRenewed,
            )
        } else {
            SpeechTranscriberFactory.create(current.asr)
        }

    private fun activeSynthesizer(current: AppSettings, turnId: String? = null): SpeechSynthesizer? =
        if (current.hosted.ready) {
            HostedSpeechSynthesizer(
                baseUrl = current.hosted.normalizedBaseUrl,
                token = current.hosted.sessionToken,
                voice = current.hosted.resolvedVoice,
                turnId = turnId,
                onAutoRenewed = onHostedAutoRenewed,
                onCredits = onHostedCredits,
            )
        } else {
            SpeechSynthesizerFactory.create(current.tts)
        }

    private suspend fun activeAnalyzer(current: AppSettings): TurnAnalyzer? {
        if (current.hosted.ready) {
            return hostedTurnAnalyzer(
                current.hosted,
                onCredits = onHostedCredits,
                onAutoRenewed = onHostedAutoRenewed,
            )
        }
        val analysis = current.analysis
        if (analysis.provider.isBlank() || !analysis.active.ready) return null
        val config = textEngineConfigOf(analysis, analysis.provider)
        if (!config.ready) return null
        return TextEngineFactory.create(config)
    }

    private suspend fun textEngineConfigOf(analysis: AnalysisSettings, providerId: String): TextEngineConfig {
        val selected = analysis.select(providerId)
        val credentials = analysis.of(providerId)
        return TextEngineConfig.of(selected, metaOf(providerId, selected.model, credentials))
    }

    private suspend fun metaOf(
        providerId: String,
        modelId: String,
        credentials: AnalysisCredentials,
    ): List<TextModel> {
        if (providerId.isBlank()) return emptyList()
        if (modelId.isNotBlank()) {
            val hit = runSettingsCatching { catalogs.model(providerId, modelId) }.getOrNull()
            if (hit != null) {
                if (hit.context <= 0) syncMissingModelMeta(providerId, credentials)
                return listOf(hit)
            }
            syncMissingModelMeta(providerId, credentials)
            return emptyList()
        }
        val list = runSettingsCatching { catalogs.models(providerId) }.getOrDefault(emptyList())
        if (list.isEmpty()) syncMissingModelMeta(providerId, credentials)
        return list
    }

    /**
     * 对话触发时若当前模型尚未缓存真实上下文窗口，在后台静默补拉一次清单落库，
     * 不阻塞当前首字响应，也不覆盖用户已选模型名；每组凭据最多触发一次。
     */
    private fun syncMissingModelMeta(providerId: String, credentials: AnalysisCredentials) {
        if (!credentials.ready) return
        val provider = TextProviderCatalog.of(providerId) ?: return
        val endpoint = credentials.endpoint.ifBlank { provider.endpoint }
        if (endpoint.isBlank()) return
        val syncKey = "$providerId:${credentials.apiKey.hashCode()}:$endpoint"
        val shouldLaunch = synchronized(metaSyncLock) { attemptedMetaSyncKeys.add(syncKey) }
        if (!shouldLaunch) return
        scope.launch(ioDispatcher) {
            val models = runSettingsCatching {
                catalogs.refresh(
                    provider = provider,
                    apiKey = credentials.apiKey,
                    endpoint = endpoint,
                    auth = credentials.authSpec(provider),
                )
            }.getOrDefault(emptyList())
            if (models.isNotEmpty()) {
                _textProviders.update { injectModels(it, provider.id, models) }
            }
        }
    }

    private fun adoptModel(providerId: String, models: List<TextModel>) {
        // 刷新期间用户可能已清空该供应商密钥，此时不得写回只有 model 的幽灵配置。
        val current = settingsStore.settings.value.analysis
        if (!current.of(providerId).ready) return
        if (pickedAnalysis(current, providerId, models) == null) return
        settingsStore.update { latest ->
            if (!latest.analysis.of(providerId).ready) {
                latest
            } else {
                val updated = pickedAnalysis(latest.analysis, providerId, models)
                if (updated != null) latest.copy(analysis = updated) else latest
            }
        }
        refreshProviders()
    }

    private suspend fun syncCatalog(before: AnalysisSettings, after: AnalysisSettings) {
        val ids = (before.saved.keys + after.saved.keys).ifEmpty { setOf(after.provider) }
        // 仅在密钥、端点或鉴权变更时重新拉取目录；单纯切换模型不重拉，防止异步回写覆盖刚选的模型。
        ids.forEach { id ->
            if (before.of(id).catalogConnectionChanged(after.of(id))) {
                synchronized(metaSyncLock) {
                    attemptedMetaSyncKeys.removeAll { it.startsWith("$id:") }
                }
                refreshModels(id)
            }
        }
    }

    private fun activeHostedBaseUrl(): String? {
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.enabled) return null
        return hosted.normalizedBaseUrl.takeIf { it.isNotBlank() }
    }

    private fun explicitHostedBaseUrl(): String =
        settingsStore.settings.value.hosted.normalizedBaseUrl
            .ifBlank { BuildConfig.VOCA_HOSTED_URL.trim().trimEnd('/') }

    companion object {
        private const val NOTICE_MEMORY_UPDATED = "记忆已更新"
        internal const val TELEMETRY_FLUSH_INTERVAL_MS = 60_000L
        private const val DIAG_LOG_UPLOAD_REASON = "settings"
    }
}

internal const val FillAsrKey = "请先在设置中配置语音识别"
internal const val FillTextKey = "请先在设置中配置对话与分析模型"

internal fun injectModels(
    providers: List<TextProvider>,
    providerId: String,
    models: List<TextModel>,
): List<TextProvider> = providers.map { if (it.id == providerId) it.copy(models = models) else it }

internal fun AnalysisCredentials.catalogConnectionChanged(other: AnalysisCredentials): Boolean =
    apiKey != other.apiKey ||
        endpoint != other.endpoint ||
        authKind != other.authKind ||
        authName != other.authName ||
        authPrefix != other.authPrefix

internal fun ttsVendorLabelOf(settings: AppSettings): String =
    if (settings.hosted.ready) "hosted" else settings.tts.resolvedProvider?.key ?: "none"

internal fun ttsVoiceLabelOf(settings: AppSettings): String =
    if (settings.hosted.ready) {
        settings.hosted.resolvedVoice
    } else {
        settings.tts.resolvedProvider?.let { settings.tts.voiceOf(it) } ?: "none"
    }

internal fun pickedAnalysis(
    analysis: AnalysisSettings,
    providerId: String,
    models: List<TextModel>,
): AnalysisSettings? {
    val current = analysis.of(providerId).model
    val picked = ModelCatalog.pick(ModelCatalog.ordered(models), current)
    if (picked.isBlank() || picked == current) return null
    return analysis.amend(providerId) { it.copy(model = picked) }
}

private inline fun <T> runSettingsCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    Result.failure(t)
}
