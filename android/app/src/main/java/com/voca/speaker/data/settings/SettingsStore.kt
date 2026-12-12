package com.voca.speaker.data.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.voca.speaker.BuildConfig
import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.SeedContent
import com.voca.speaker.data.analysis.TextProviderCatalog
import com.voca.speaker.domain.AnalysisCredentials
import com.voca.speaker.domain.AnalysisSettings
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import com.voca.speaker.domain.AssessorProvider
import com.voca.speaker.domain.AssessorSettings
import com.voca.speaker.domain.AuthKind
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.HostedVoiceCatalog
import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVendor
import com.voca.speaker.domain.TtsVoiceCatalog
import java.security.KeyStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 凭证与模型选择的本地存储，密钥走 AES 加密，全部留在设备上。
 */
class SettingsStore internal constructor(
    private val prefs: SharedPreferences,
) {
    constructor(context: Context) : this(openEncryptedPrefs(context))

    // 出厂提示词要在 _settings 之前就位：read() 一上来就拿它当 fallback。
    val defaultPrompt: String = SeedContent.DefaultPrompt

    private val updateLock = Any()
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun defaults(): AppSettings {
        val asrBase = AsrSettings(
            qwenApiKey = BuildConfig.DEV_QWEN_API_KEY,
            doubaoApiKey = BuildConfig.DEV_DOUBAO_API_KEY,
            tencentAppId = BuildConfig.DEV_TENCENT_APP_ID,
            tencentSecretId = BuildConfig.DEV_TENCENT_SECRET_ID,
            tencentSecretKey = BuildConfig.DEV_TENCENT_SECRET_KEY,
            geminiKey = BuildConfig.DEV_GEMINI_API_KEY,
            openAiKey = BuildConfig.DEV_OPENAI_API_KEY,
        )
        val asrProvider = AsrDefaultOrder.firstOrNull { asrBase.ready(it) }

        val ttsBase = TtsSettings(
            qwenApiKey = BuildConfig.DEV_QWEN_API_KEY,
            doubaoApiKey = BuildConfig.DEV_DOUBAO_API_KEY,
            tencentAppId = BuildConfig.DEV_TENCENT_APP_ID,
            tencentSecretId = BuildConfig.DEV_TENCENT_SECRET_ID,
            tencentSecretKey = BuildConfig.DEV_TENCENT_SECRET_KEY,
            geminiKey = BuildConfig.DEV_GEMINI_API_KEY,
            openAiKey = BuildConfig.DEV_OPENAI_API_KEY,
            azureKey = BuildConfig.DEV_AZURE_SPEECH_KEY,
            azureRegion = BuildConfig.DEV_AZURE_SPEECH_REGION,
        )
        val ttsProvider = TtsDefaultOrder.firstOrNull { ttsBase.ready(it) }

        val analysisSaved = buildMap {
            if (BuildConfig.DEV_DEEPSEEK_API_KEY.isNotBlank()) {
                put(
                    TextProviderCatalog.deepseek.id,
                    AnalysisCredentials(
                        apiKey = BuildConfig.DEV_DEEPSEEK_API_KEY,
                        model = BuildConfig.DEV_DEEPSEEK_TEXT_MODEL,
                    ),
                )
            }
            if (BuildConfig.DEV_QWEN_API_KEY.isNotBlank()) {
                put(
                    TextProviderCatalog.qwen.id,
                    AnalysisCredentials(
                        apiKey = BuildConfig.DEV_QWEN_API_KEY,
                        model = BuildConfig.DEV_QWEN_TEXT_MODEL,
                    ),
                )
            }
            if (BuildConfig.DEV_GEMINI_API_KEY.isNotBlank()) {
                put(
                    TextProviderCatalog.GeminiId,
                    AnalysisCredentials(
                        apiKey = BuildConfig.DEV_GEMINI_API_KEY,
                        model = BuildConfig.DEV_GEMINI_TEXT_MODEL,
                    ),
                )
            }
        }
        val analysis = AnalysisSettings(saved = analysisSaved)
        val analysisProvider = TextDefaultOrder.firstOrNull { analysis.of(it).ready }
            ?: analysisSaved.keys.firstOrNull().orEmpty()

        val resolvedAsr = asrProvider?.let { asrBase.select(it) } ?: asrBase
        val resolvedTts = ttsProvider?.let { ttsBase.select(it) } ?: ttsBase
        val resolvedAnalysis = analysis.select(analysisProvider)
        val resolvedHosted = HostedSettings(baseUrl = BuildConfig.VOCA_HOSTED_URL.trim())
        // 首次安装仅在既未登录托管也未注入自带密钥时进入首启引导，避免拦住开发配置或既有用户。
        val onboardingCompleted = resolvedHosted.signedIn || resolvedAsr.ready || resolvedAnalysis.active.ready

        return AppSettings(
            asr = resolvedAsr,
            tts = resolvedTts,
            analysis = resolvedAnalysis,
            assessor = AssessorSettings()
                .withAzure(BuildConfig.DEV_AZURE_SPEECH_KEY, BuildConfig.DEV_AZURE_SPEECH_REGION)
                .withTencent(
                    BuildConfig.DEV_TENCENT_APP_ID,
                    BuildConfig.DEV_TENCENT_SECRET_ID,
                    BuildConfig.DEV_TENCENT_SECRET_KEY,
                )
                .withXfyun(
                    BuildConfig.DEV_XFYUN_APP_ID,
                    BuildConfig.DEV_XFYUN_API_KEY,
                    BuildConfig.DEV_XFYUN_API_SECRET,
                ),
            prompt = defaultPrompt,
            hosted = resolvedHosted,
            onboardingCompleted = onboardingCompleted,
        )
    }

    private fun read(): AppSettings {
        if (!prefs.contains(KEY_SEEDED)) {
            val initial = defaults()
            write(initial)
            prefs.edit().putBoolean(KEY_SEEDED, true).apply()
            return initial
        }
        val loaded = AppSettings(
            asr = readAsr(prefs),
            tts = readTts(prefs),
            analysis = readAnalysis(prefs),
            assessor = readAssessor(prefs),
            prompt = readPrompt(prefs, defaultPrompt),
            hosted = readHosted(prefs, BuildConfig.VOCA_HOSTED_URL),
            // 既有安装缺少该键时默认视为已完成引导，升级用户不被拉回首启页。
            onboardingCompleted = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, true),
            skin = prefs.getString(KEY_SKIN, "night").orEmpty().ifBlank { "night" },
        )
        val merged = if (BuildConfig.DEBUG) mergeDevDefaults(loaded) else settleProviders(loaded)
        if (merged != loaded ||
            !prefs.contains(KEY_ASR_INITIALIZED) ||
            !prefs.contains(KEY_TTS_INITIALIZED) ||
            !prefs.contains(KEY_ASR_TENCENT_APP_ID) ||
            !prefs.contains(KEY_TTS_TENCENT_APP_ID) ||
            !prefs.contains(KEY_ONBOARDING_COMPLETED) ||
            prefs.contains(LEGACY_HOSTED_BALANCE_MICRO)
        ) {
            write(merged)
        }
        return merged
    }

    /** 非开发构建从旧版 live_* 迁过来后，把尚未选中的 ASR/TTS 落到已迁入的第一个可用供应商。 */
    private fun settleProviders(current: AppSettings): AppSettings {
        var asr = current.asr
        if (!asr.ready) {
            AsrDefaultOrder.firstOrNull { asr.ready(it) }?.let { asr = asr.select(it) }
        }
        var tts = current.tts
        if (!tts.ready) {
            TtsDefaultOrder.firstOrNull { tts.ready(it) }?.let { tts = tts.select(it) }
        }
        return current.copy(asr = asr, tts = tts)
    }

    /** 开发构建下把 .env 里新添的空位凭据补进本地存储，不覆盖已有密钥与显式选中的供应商。 */
    private fun mergeDevDefaults(current: AppSettings): AppSettings {
        var asr = current.asr
        if (asr.qwenApiKey.isBlank() && BuildConfig.DEV_QWEN_API_KEY.isNotBlank()) {
            asr = asr.withKey(AsrVendor.Qwen, BuildConfig.DEV_QWEN_API_KEY)
        }
        if (asr.doubaoApiKey.isBlank() && BuildConfig.DEV_DOUBAO_API_KEY.isNotBlank()) {
            asr = asr.withKey(AsrVendor.Doubao, BuildConfig.DEV_DOUBAO_API_KEY)
        }
        if (!asr.ready(AsrVendor.Tencent) &&
            BuildConfig.DEV_TENCENT_APP_ID.isNotBlank() &&
            BuildConfig.DEV_TENCENT_SECRET_ID.isNotBlank() &&
            BuildConfig.DEV_TENCENT_SECRET_KEY.isNotBlank()
        ) {
            asr = asr.withTencent(
                BuildConfig.DEV_TENCENT_APP_ID,
                BuildConfig.DEV_TENCENT_SECRET_ID,
                BuildConfig.DEV_TENCENT_SECRET_KEY,
            )
        }
        if (asr.geminiKey.isBlank() && BuildConfig.DEV_GEMINI_API_KEY.isNotBlank()) {
            asr = asr.withKey(AsrVendor.Gemini, BuildConfig.DEV_GEMINI_API_KEY)
        }
        if (asr.openAiKey.isBlank() && BuildConfig.DEV_OPENAI_API_KEY.isNotBlank()) {
            asr = asr.withKey(AsrVendor.OpenAi, BuildConfig.DEV_OPENAI_API_KEY)
        }
        if (!asr.ready) {
            AsrDefaultOrder.firstOrNull { asr.ready(it) }?.let { asr = asr.select(it) }
        }

        var tts = current.tts
        if (tts.qwenApiKey.isBlank() && BuildConfig.DEV_QWEN_API_KEY.isNotBlank()) {
            tts = tts.withKey(TtsVendor.Qwen, BuildConfig.DEV_QWEN_API_KEY)
        }
        if (tts.doubaoApiKey.isBlank() && BuildConfig.DEV_DOUBAO_API_KEY.isNotBlank()) {
            tts = tts.withKey(TtsVendor.Doubao, BuildConfig.DEV_DOUBAO_API_KEY)
        }
        if (!tts.ready(TtsVendor.Tencent) &&
            BuildConfig.DEV_TENCENT_APP_ID.isNotBlank() &&
            BuildConfig.DEV_TENCENT_SECRET_ID.isNotBlank() &&
            BuildConfig.DEV_TENCENT_SECRET_KEY.isNotBlank()
        ) {
            tts = tts.withTencent(
                BuildConfig.DEV_TENCENT_APP_ID,
                BuildConfig.DEV_TENCENT_SECRET_ID,
                BuildConfig.DEV_TENCENT_SECRET_KEY,
            )
        }
        if (tts.geminiKey.isBlank() && BuildConfig.DEV_GEMINI_API_KEY.isNotBlank()) {
            tts = tts.withKey(TtsVendor.Gemini, BuildConfig.DEV_GEMINI_API_KEY)
        }
        if (tts.openAiKey.isBlank() && BuildConfig.DEV_OPENAI_API_KEY.isNotBlank()) {
            tts = tts.withKey(TtsVendor.OpenAi, BuildConfig.DEV_OPENAI_API_KEY)
        }
        if (!tts.ready(TtsVendor.Azure) &&
            BuildConfig.DEV_AZURE_SPEECH_KEY.isNotBlank() &&
            BuildConfig.DEV_AZURE_SPEECH_REGION.isNotBlank()
        ) {
            tts = tts.withAzure(BuildConfig.DEV_AZURE_SPEECH_KEY, BuildConfig.DEV_AZURE_SPEECH_REGION)
        }
        if (!tts.ready) {
            TtsDefaultOrder.firstOrNull { tts.ready(it) }?.let { tts = tts.select(it) }
        }

        var analysis = current.analysis
        if (!analysis.of(TextProviderCatalog.deepseek.id).ready && BuildConfig.DEV_DEEPSEEK_API_KEY.isNotBlank()) {
            analysis = analysis.amend(TextProviderCatalog.deepseek.id) {
                it.copy(
                    apiKey = BuildConfig.DEV_DEEPSEEK_API_KEY,
                    model = it.model.ifBlank { BuildConfig.DEV_DEEPSEEK_TEXT_MODEL },
                )
            }
        }
        if (!analysis.of(TextProviderCatalog.qwen.id).ready && BuildConfig.DEV_QWEN_API_KEY.isNotBlank()) {
            analysis = analysis.amend(TextProviderCatalog.qwen.id) {
                it.copy(
                    apiKey = BuildConfig.DEV_QWEN_API_KEY,
                    model = it.model.ifBlank { BuildConfig.DEV_QWEN_TEXT_MODEL },
                )
            }
        }
        if (!analysis.of(TextProviderCatalog.GeminiId).ready && BuildConfig.DEV_GEMINI_API_KEY.isNotBlank()) {
            analysis = analysis.amend(TextProviderCatalog.GeminiId) {
                it.copy(
                    apiKey = BuildConfig.DEV_GEMINI_API_KEY,
                    model = it.model.ifBlank { BuildConfig.DEV_GEMINI_TEXT_MODEL },
                )
            }
        }
        if (!analysis.active.ready) {
            val picked = TextDefaultOrder.firstOrNull { analysis.of(it).ready }
                ?: analysis.saved.entries.firstOrNull { it.value.ready }?.key
            if (picked != null) analysis = analysis.select(picked)
        }

        var assessor = current.assessor
        val selectedAssessor = assessor.resolvedProvider
        if (!assessor.ready(AssessorProvider.Azure) &&
            BuildConfig.DEV_AZURE_SPEECH_KEY.isNotBlank() &&
            BuildConfig.DEV_AZURE_SPEECH_REGION.isNotBlank()
        ) {
            assessor = assessor.withAzure(BuildConfig.DEV_AZURE_SPEECH_KEY, BuildConfig.DEV_AZURE_SPEECH_REGION)
        }
        if (!assessor.ready(AssessorProvider.Tencent) &&
            BuildConfig.DEV_TENCENT_APP_ID.isNotBlank() &&
            BuildConfig.DEV_TENCENT_SECRET_ID.isNotBlank() &&
            BuildConfig.DEV_TENCENT_SECRET_KEY.isNotBlank()
        ) {
            assessor = assessor.withTencent(
                BuildConfig.DEV_TENCENT_APP_ID,
                BuildConfig.DEV_TENCENT_SECRET_ID,
                BuildConfig.DEV_TENCENT_SECRET_KEY,
            )
        }
        if (!assessor.ready(AssessorProvider.Xfyun) &&
            BuildConfig.DEV_XFYUN_APP_ID.isNotBlank() &&
            BuildConfig.DEV_XFYUN_API_KEY.isNotBlank() &&
            BuildConfig.DEV_XFYUN_API_SECRET.isNotBlank()
        ) {
            assessor = assessor.withXfyun(
                BuildConfig.DEV_XFYUN_APP_ID,
                BuildConfig.DEV_XFYUN_API_KEY,
                BuildConfig.DEV_XFYUN_API_SECRET,
            )
        }
        if (selectedAssessor != AssessorProvider.None) {
            assessor = assessor.select(selectedAssessor)
        }

        return current.copy(asr = asr, tts = tts, analysis = analysis, assessor = assessor)
    }

    private fun write(settings: AppSettings) {
        prefs.edit()
            .putAsr(settings.asr)
            .putTts(settings.tts)
            .putAnalysis(settings.analysis)
            .putAssessor(settings.assessor)
            .putString(KEY_PROMPT, settings.prompt)
            .putHosted(settings.hosted)
            .putBoolean(KEY_ONBOARDING_COMPLETED, settings.onboardingCompleted)
            .putString(KEY_SKIN, settings.skin)
            .apply()
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        // 后台刷新模型目录或回写托管余额与主线程设置编辑并发，串行化读改写避免覆盖丢失。
        synchronized(updateLock) {
            val next = transform(_settings.value)
            write(next)
            _settings.value = next
        }
    }

    private companion object {
        const val KEY_SEEDED = "seeded"
        const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        const val KEY_SKIN = "skin"

        val AsrDefaultOrder = listOf(AsrVendor.Qwen, AsrVendor.Doubao, AsrVendor.Tencent, AsrVendor.Gemini, AsrVendor.OpenAi)
        val TtsDefaultOrder = listOf(TtsVendor.Qwen, TtsVendor.Doubao, TtsVendor.Tencent, TtsVendor.Gemini, TtsVendor.OpenAi, TtsVendor.Azure)
        val TextDefaultOrder = listOf(
            TextProviderCatalog.deepseek.id,
            TextProviderCatalog.qwen.id,
            TextProviderCatalog.GeminiId,
        )
    }
}

private const val SETTINGS_FILE_NAME = "voca_secure"
private const val ANDROID_KEYSTORE = "AndroidKeyStore"

@Suppress("DEPRECATION")
private fun createEncryptedPrefs(context: Context): SharedPreferences = EncryptedSharedPreferences.create(
    context,
    SETTINGS_FILE_NAME,
    MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
)

@Suppress("DEPRECATION")
private fun deleteMasterKeyEntry() {
    val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    if (keyStore.containsAlias(MasterKey.DEFAULT_MASTER_KEY_ALIAS)) {
        keyStore.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
    }
}

/**
 * 打开加密配置并立即触发一次全量验签：Keystore 密钥损坏、跨机备份还原错位或 AEAD 验签失败时，
 * 清理坏文件与损坏密钥别名后重建，保证冷启动不崩溃。
 */
internal fun openEncryptedPrefs(
    context: Context,
    createPrefs: () -> SharedPreferences = { createEncryptedPrefs(context) },
    deletePrefs: () -> Boolean = { context.deleteSharedPreferences(SETTINGS_FILE_NAME) },
    clearKeystore: () -> Unit = ::deleteMasterKeyEntry,
): SharedPreferences = try {
    createPrefs().also { it.all }
} catch (e: Exception) {
    DiagLog.log("SETTINGS", "keystore reset: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}")
    runCatching { deletePrefs() }
    runCatching { clearKeystore() }
    createPrefs()
}

private const val KEY_PROMPT = "prompt"

private const val KEY_ASR_INITIALIZED = "asr_v1"
private const val KEY_ASR_PROVIDER = "asr_provider"
private const val KEY_ASR_QWEN_KEY = "asr_qwen_key"
private const val KEY_ASR_DOUBAO_KEY = "asr_doubao_key"
private const val KEY_ASR_TENCENT_APP_ID = "asr_tencent_app_id"
private const val KEY_ASR_TENCENT_SECRET_ID = "asr_tencent_secret_id"
private const val KEY_ASR_TENCENT_SECRET_KEY = "asr_tencent_secret_key"
private const val KEY_ASR_GEMINI_KEY = "asr_gemini_key"
private const val KEY_ASR_OPENAI_KEY = "asr_openai_key"

private const val KEY_TTS_INITIALIZED = "tts_v1"
private const val KEY_TTS_PROVIDER = "tts_provider"
private const val KEY_TTS_QWEN_KEY = "tts_qwen_key"
private const val KEY_TTS_DOUBAO_KEY = "tts_doubao_key"
private const val KEY_TTS_TENCENT_APP_ID = "tts_tencent_app_id"
private const val KEY_TTS_TENCENT_SECRET_ID = "tts_tencent_secret_id"
private const val KEY_TTS_TENCENT_SECRET_KEY = "tts_tencent_secret_key"
private const val KEY_TTS_GEMINI_KEY = "tts_gemini_key"
private const val KEY_TTS_OPENAI_KEY = "tts_openai_key"
private const val KEY_TTS_AZURE_KEY = "tts_azure_key"
private const val KEY_TTS_AZURE_REGION = "tts_azure_region"

/** 旧版实时对话遗留键：升级时自动把用户已填密钥迁进语音识别与语音合成，不丢凭据。 */
private const val LEGACY_LIVE_GEMINI_KEY = "live_api_key"
private const val LEGACY_LIVE_OPENAI_KEY = "live_openai_key"
private const val LEGACY_LIVE_DOUBAO_KEY = "live_doubao_api_key"
private const val LEGACY_LIVE_QWEN_KEY = "live_qwen_api_key"

private fun ttsVoiceKey(vendor: TtsVendor): String = "tts.${vendor.key}.voice"

internal fun readAsr(prefs: SharedPreferences): AsrSettings {
    val hasTencent = prefs.contains(KEY_ASR_TENCENT_APP_ID)
    val tencentAppId = prefs.getString(if (hasTencent) KEY_ASR_TENCENT_APP_ID else KEY_TENCENT_APP_ID, "").orEmpty()
    val tencentSecretId = prefs.getString(if (hasTencent) KEY_ASR_TENCENT_SECRET_ID else KEY_TENCENT_SECRET_ID, "").orEmpty()
    val tencentSecretKey = prefs.getString(if (hasTencent) KEY_ASR_TENCENT_SECRET_KEY else KEY_TENCENT_SECRET_KEY, "").orEmpty()
    if (prefs.contains(KEY_ASR_INITIALIZED)) {
        return AsrSettings(
            provider = prefs.getString(KEY_ASR_PROVIDER, null)
                ?.let { name -> AsrVendor.entries.firstOrNull { it.name == name } },
            qwenApiKey = prefs.getString(KEY_ASR_QWEN_KEY, "").orEmpty(),
            doubaoApiKey = prefs.getString(KEY_ASR_DOUBAO_KEY, "").orEmpty(),
            tencentAppId = tencentAppId,
            tencentSecretId = tencentSecretId,
            tencentSecretKey = tencentSecretKey,
            geminiKey = prefs.getString(KEY_ASR_GEMINI_KEY, "").orEmpty(),
            openAiKey = prefs.getString(KEY_ASR_OPENAI_KEY, "").orEmpty(),
        )
    }
    return AsrSettings(
        provider = null,
        qwenApiKey = prefs.getString(LEGACY_LIVE_QWEN_KEY, "").orEmpty(),
        doubaoApiKey = prefs.getString(LEGACY_LIVE_DOUBAO_KEY, "").orEmpty(),
        tencentAppId = tencentAppId,
        tencentSecretId = tencentSecretId,
        tencentSecretKey = tencentSecretKey,
        geminiKey = prefs.getString(LEGACY_LIVE_GEMINI_KEY, "").orEmpty(),
        openAiKey = prefs.getString(LEGACY_LIVE_OPENAI_KEY, "").orEmpty(),
    )
}

internal fun SharedPreferences.Editor.putAsr(asr: AsrSettings): SharedPreferences.Editor =
    putBoolean(KEY_ASR_INITIALIZED, true)
        .putString(KEY_ASR_PROVIDER, asr.provider?.name)
        .putString(KEY_ASR_QWEN_KEY, asr.qwenApiKey)
        .putString(KEY_ASR_DOUBAO_KEY, asr.doubaoApiKey)
        .putString(KEY_ASR_TENCENT_APP_ID, asr.tencentAppId)
        .putString(KEY_ASR_TENCENT_SECRET_ID, asr.tencentSecretId)
        .putString(KEY_ASR_TENCENT_SECRET_KEY, asr.tencentSecretKey)
        .putString(KEY_ASR_GEMINI_KEY, asr.geminiKey)
        .putString(KEY_ASR_OPENAI_KEY, asr.openAiKey)

internal fun readTts(prefs: SharedPreferences): TtsSettings {
    val hasTencent = prefs.contains(KEY_TTS_TENCENT_APP_ID)
    val tencentAppId = prefs.getString(if (hasTencent) KEY_TTS_TENCENT_APP_ID else KEY_TENCENT_APP_ID, "").orEmpty()
    val tencentSecretId = prefs.getString(if (hasTencent) KEY_TTS_TENCENT_SECRET_ID else KEY_TENCENT_SECRET_ID, "").orEmpty()
    val tencentSecretKey = prefs.getString(if (hasTencent) KEY_TTS_TENCENT_SECRET_KEY else KEY_TENCENT_SECRET_KEY, "").orEmpty()
    if (prefs.contains(KEY_TTS_INITIALIZED)) {
        val voices = TtsVendor.entries.associateWith { vendor ->
            prefs.getString(ttsVoiceKey(vendor), "").orEmpty()
        }.filterValues { it.isNotBlank() }
        return TtsSettings(
            provider = prefs.getString(KEY_TTS_PROVIDER, null)
                ?.let { name -> TtsVendor.entries.firstOrNull { it.name == name } },
            qwenApiKey = prefs.getString(KEY_TTS_QWEN_KEY, "").orEmpty(),
            doubaoApiKey = prefs.getString(KEY_TTS_DOUBAO_KEY, "").orEmpty(),
            tencentAppId = tencentAppId,
            tencentSecretId = tencentSecretId,
            tencentSecretKey = tencentSecretKey,
            geminiKey = prefs.getString(KEY_TTS_GEMINI_KEY, "").orEmpty(),
            openAiKey = prefs.getString(KEY_TTS_OPENAI_KEY, "").orEmpty(),
            azureKey = prefs.getString(KEY_TTS_AZURE_KEY, "").orEmpty(),
            azureRegion = prefs.getString(KEY_TTS_AZURE_REGION, "").orEmpty(),
            voices = voices,
        )
    }
    val migratedVoices = buildMap {
        val legacyGeminiVoice = prefs.getString("live.gemini.voice", "").orEmpty()
        if (TtsVoiceCatalog.isKnown(TtsVendor.Gemini, legacyGeminiVoice)) put(TtsVendor.Gemini, legacyGeminiVoice)
        val legacyOpenAiVoice = prefs.getString("live.openai.voice", "").orEmpty()
        if (TtsVoiceCatalog.isKnown(TtsVendor.OpenAi, legacyOpenAiVoice)) put(TtsVendor.OpenAi, legacyOpenAiVoice)
    }
    return TtsSettings(
        provider = null,
        qwenApiKey = prefs.getString(LEGACY_LIVE_QWEN_KEY, "").orEmpty(),
        doubaoApiKey = prefs.getString(LEGACY_LIVE_DOUBAO_KEY, "").orEmpty(),
        tencentAppId = tencentAppId,
        tencentSecretId = tencentSecretId,
        tencentSecretKey = tencentSecretKey,
        geminiKey = prefs.getString(LEGACY_LIVE_GEMINI_KEY, "").orEmpty(),
        openAiKey = prefs.getString(LEGACY_LIVE_OPENAI_KEY, "").orEmpty(),
        azureKey = prefs.getString(KEY_AZURE_KEY, "").orEmpty(),
        azureRegion = prefs.getString(KEY_AZURE_REGION, "").orEmpty(),
        voices = migratedVoices,
    )
}

internal fun SharedPreferences.Editor.putTts(tts: TtsSettings): SharedPreferences.Editor {
    putBoolean(KEY_TTS_INITIALIZED, true)
    putString(KEY_TTS_PROVIDER, tts.provider?.name)
    putString(KEY_TTS_QWEN_KEY, tts.qwenApiKey)
    putString(KEY_TTS_DOUBAO_KEY, tts.doubaoApiKey)
    putString(KEY_TTS_TENCENT_APP_ID, tts.tencentAppId)
    putString(KEY_TTS_TENCENT_SECRET_ID, tts.tencentSecretId)
    putString(KEY_TTS_TENCENT_SECRET_KEY, tts.tencentSecretKey)
    putString(KEY_TTS_GEMINI_KEY, tts.geminiKey)
    putString(KEY_TTS_OPENAI_KEY, tts.openAiKey)
    putString(KEY_TTS_AZURE_KEY, tts.azureKey)
    putString(KEY_TTS_AZURE_REGION, tts.azureRegion)
    TtsVendor.entries.forEach { vendor ->
        putString(ttsVoiceKey(vendor), tts.voiceOf(vendor))
    }
    return this
}

private const val KEY_ANALYSIS_SAVED = "analysis_saved"
private const val KEY_ANALYSIS_PROVIDER = "analysis_provider"
private const val KEY_ANALYSIS_THINKING = "analysis_thinking"

private const val LEGACY_ANALYSIS_KEY = "analysis_api_key"
private const val LEGACY_ANALYSIS_MODEL = "analysis_model"
private const val LEGACY_ANALYSIS_ENDPOINT = "analysis_endpoint"
private const val LEGACY_ANALYSIS_AUTH = "analysis_auth_kind"
private const val LEGACY_ANALYSIS_AUTH_NAME = "analysis_auth_name"
private const val LEGACY_ANALYSIS_AUTH_PREFIX = "analysis_auth_prefix"

private const val LEGACY_GEMINI_OPENAI_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/openai"
private const val LEGACY_ANTHROPIC_ID = "anthropic"

private fun slotKey(id: String, field: String): String = "analysis.$id.$field"

internal fun readAnalysis(prefs: SharedPreferences): AnalysisSettings {
    val rawProvider = prefs.getString(KEY_ANALYSIS_PROVIDER, null) ?: TextProviderCatalog.deepseek.id
    val thinking = prefs.getBoolean(KEY_ANALYSIS_THINKING, false)
    if (prefs.contains(KEY_ANALYSIS_SAVED)) {
        val rawSaved = prefs.getStringSet(KEY_ANALYSIS_SAVED, null).orEmpty().associateWith { id ->
            AnalysisCredentials(
                apiKey = prefs.getString(slotKey(id, "key"), "").orEmpty(),
                model = prefs.getString(slotKey(id, "model"), "").orEmpty(),
                endpoint = prefs.getString(slotKey(id, "endpoint"), "").orEmpty(),
                authKind = prefs.getString(slotKey(id, "auth"), null)?.let(::authKindOf),
                authName = prefs.getString(slotKey(id, "auth_name"), "").orEmpty(),
                authPrefix = prefs.getString(slotKey(id, "auth_prefix"), "").orEmpty(),
            )
        }
        val normalizedSaved = rawSaved
            .filterKeys { it != LEGACY_ANTHROPIC_ID }
            .mapValues { (id, creds) -> normalizeAnalysisCredentials(id, creds) }
            .filterValues { it != AnalysisCredentials() }
        val provider = resolveAnalysisProvider(rawProvider, normalizedSaved)
        val settings = AnalysisSettings(provider, normalizedSaved, thinking)
        val changed = provider != rawProvider ||
            rawSaved.containsKey(LEGACY_ANTHROPIC_ID) ||
            normalizedSaved.any { (id, creds) -> rawSaved[id] != creds }
        if (changed) {
            prefs.edit().putAnalysis(settings).apply()
        }
        return settings
    }

    val legacy = normalizeAnalysisCredentials(
        rawProvider,
        AnalysisCredentials(
            apiKey = prefs.getString(LEGACY_ANALYSIS_KEY, "").orEmpty(),
            model = prefs.getString(LEGACY_ANALYSIS_MODEL, "").orEmpty(),
            endpoint = prefs.getString(LEGACY_ANALYSIS_ENDPOINT, "").orEmpty(),
            authKind = prefs.getString(LEGACY_ANALYSIS_AUTH, null)?.let(::authKindOf),
            authName = prefs.getString(LEGACY_ANALYSIS_AUTH_NAME, "").orEmpty(),
            authPrefix = prefs.getString(LEGACY_ANALYSIS_AUTH_PREFIX, "").orEmpty(),
        ),
    )
    val migrated = if (rawProvider == LEGACY_ANTHROPIC_ID || legacy == AnalysisCredentials()) {
        emptyMap()
    } else {
        mapOf(rawProvider to legacy)
    }
    val provider = resolveAnalysisProvider(rawProvider, migrated)
    val settings = AnalysisSettings(provider, migrated, thinking)
    prefs.edit()
        .putAnalysis(settings)
        .remove(LEGACY_ANALYSIS_KEY)
        .remove(LEGACY_ANALYSIS_MODEL)
        .remove(LEGACY_ANALYSIS_ENDPOINT)
        .remove(LEGACY_ANALYSIS_AUTH)
        .remove(LEGACY_ANALYSIS_AUTH_NAME)
        .remove(LEGACY_ANALYSIS_AUTH_PREFIX)
        .apply()
    return settings
}

/** 迁掉旧版 Gemini 的 /v1beta/openai 兼容端点与 Bearer 鉴权，老设备升级后无需重填密钥。 */
private fun normalizeAnalysisCredentials(id: String, creds: AnalysisCredentials): AnalysisCredentials {
    if (id != TextProviderCatalog.GeminiId) return creds
    val trimmedEndpoint = creds.endpoint.trim().trimEnd('/')
    if (trimmedEndpoint.equals(LEGACY_GEMINI_OPENAI_ENDPOINT, ignoreCase = true) ||
        trimmedEndpoint.equals("$LEGACY_GEMINI_OPENAI_ENDPOINT/chat/completions", ignoreCase = true)
    ) {
        return creds.copy(
            endpoint = TextProviderCatalog.gemini.endpoint,
            authKind = AuthKind.Header,
            authName = "x-goog-api-key",
            authPrefix = "",
        )
    }
    return creds
}

/** 已移除的 anthropic 配置不能留作当前生效供应商，按目录序顺延到第一家已配齐的合法供应商，否则退回 gemini。 */
private fun resolveAnalysisProvider(rawProvider: String, saved: Map<String, AnalysisCredentials>): String {
    if (rawProvider != LEGACY_ANTHROPIC_ID && (rawProvider.isBlank() || TextProviderCatalog.of(rawProvider) != null)) {
        return rawProvider
    }
    return TextProviderCatalog.all.firstOrNull { saved[it.id]?.ready == true }?.id
        ?: TextProviderCatalog.GeminiId
}

private fun authKindOf(name: String): AuthKind? = AuthKind.entries.firstOrNull { it.name == name }

internal fun SharedPreferences.Editor.putAnalysis(analysis: AnalysisSettings): SharedPreferences.Editor {
    val saved = analysis.saved.filterValues { it != AnalysisCredentials() }
    putStringSet(KEY_ANALYSIS_SAVED, saved.keys)
    saved.forEach { (id, credentials) ->
        putString(slotKey(id, "key"), credentials.apiKey)
        putString(slotKey(id, "model"), credentials.model)
        putString(slotKey(id, "endpoint"), credentials.endpoint)
        putString(slotKey(id, "auth"), credentials.authKind?.name)
        putString(slotKey(id, "auth_name"), credentials.authName)
        putString(slotKey(id, "auth_prefix"), credentials.authPrefix)
    }
    return putString(KEY_ANALYSIS_PROVIDER, analysis.provider)
        .putBoolean(KEY_ANALYSIS_THINKING, analysis.thinking)
}

private const val KEY_ASSESSOR_PROVIDER = "assessor_provider"
private const val KEY_AZURE_KEY = "azure_key"
private const val KEY_AZURE_REGION = "azure_region"
private const val KEY_TENCENT_APP_ID = "tencent_app_id"
private const val KEY_TENCENT_SECRET_ID = "tencent_secret_id"
private const val KEY_TENCENT_SECRET_KEY = "tencent_secret_key"
private const val KEY_XFYUN_APP_ID = "xfyun_app_id"
private const val KEY_XFYUN_API_KEY = "xfyun_api_key"
private const val KEY_XFYUN_API_SECRET = "xfyun_api_secret"

internal fun readAssessor(prefs: SharedPreferences): AssessorSettings {
    val stored = prefs.getString(KEY_ASSESSOR_PROVIDER, null)
        ?.let { name -> AssessorProvider.entries.firstOrNull { it.name == name } }
    val settings = AssessorSettings(
        provider = stored ?: AssessorProvider.None,
        azureKey = prefs.getString(KEY_AZURE_KEY, "").orEmpty(),
        azureRegion = prefs.getString(KEY_AZURE_REGION, "").orEmpty(),
        tencentAppId = prefs.getString(KEY_TENCENT_APP_ID, "").orEmpty(),
        tencentSecretId = prefs.getString(KEY_TENCENT_SECRET_ID, "").orEmpty(),
        tencentSecretKey = prefs.getString(KEY_TENCENT_SECRET_KEY, "").orEmpty(),
        xfyunAppId = prefs.getString(KEY_XFYUN_APP_ID, "").orEmpty(),
        xfyunApiKey = prefs.getString(KEY_XFYUN_API_KEY, "").orEmpty(),
        xfyunApiSecret = prefs.getString(KEY_XFYUN_API_SECRET, "").orEmpty(),
    )
    return settings.copy(provider = settings.resolvedProvider)
}

internal fun SharedPreferences.Editor.putAssessor(settings: AssessorSettings): SharedPreferences.Editor =
    putString(KEY_ASSESSOR_PROVIDER, settings.resolvedProvider.name)
        .putString(KEY_AZURE_KEY, settings.azureKey)
        .putString(KEY_AZURE_REGION, settings.azureRegion)
        .putString(KEY_TENCENT_APP_ID, settings.tencentAppId)
        .putString(KEY_TENCENT_SECRET_ID, settings.tencentSecretId)
        .putString(KEY_TENCENT_SECRET_KEY, settings.tencentSecretKey)
        .putString(KEY_XFYUN_APP_ID, settings.xfyunAppId)
        .putString(KEY_XFYUN_API_KEY, settings.xfyunApiKey)
        .putString(KEY_XFYUN_API_SECRET, settings.xfyunApiSecret)

/**
 * 系统提示词读法：存着的是历代出厂默认时自动升级到最新默认，
 * 用户自己改过的原样保留。
 */
internal fun readPrompt(prefs: SharedPreferences, fallback: String): String {
    val stored = prefs.getString(KEY_PROMPT, null)
    return if (stored == null || stored == SeedContent.DefaultPrompt || stored in SeedContent.LegacyPrompts) {
        fallback
    } else {
        stored
    }
}

private const val KEY_HOSTED_ENABLED = "hosted_enabled"
private const val KEY_HOSTED_BASE_URL = "hosted_base_url"
private const val KEY_HOSTED_TOKEN = "hosted_token"
private const val KEY_HOSTED_EMAIL = "hosted_email"
private const val KEY_HOSTED_VOICE = "hosted_voice"
private const val KEY_HOSTED_CREDITS = "hosted_credits"
private const val KEY_HOSTED_EXPIRES_AT = "hosted_expires_at"
private const val LEGACY_HOSTED_BALANCE_MICRO = "hosted_balance_micro"
private const val LEGACY_MICRO_PER_CREDIT = 6_400L

internal fun readHosted(prefs: SharedPreferences, defaultBaseUrl: String = ""): HostedSettings {
    val storedUrl = prefs.getString(KEY_HOSTED_BASE_URL, "").orEmpty().trim()
    val voice = prefs.getString(KEY_HOSTED_VOICE, "").orEmpty()
        .takeIf(HostedVoiceCatalog::isKnown) ?: HostedVoiceCatalog.DefaultId
    val credits = when {
        prefs.contains(KEY_HOSTED_CREDITS) -> prefs.getLong(KEY_HOSTED_CREDITS, 0L)
        prefs.contains(LEGACY_HOSTED_BALANCE_MICRO) ->
            prefs.getLong(LEGACY_HOSTED_BALANCE_MICRO, 0L) / LEGACY_MICRO_PER_CREDIT
        else -> 0L
    }.coerceAtLeast(0L)
    val expiresAt = prefs.getLong(KEY_HOSTED_EXPIRES_AT, 0L).takeIf { it > 0L }
    return HostedSettings(
        enabled = prefs.getBoolean(KEY_HOSTED_ENABLED, false),
        baseUrl = defaultBaseUrl.trim().ifBlank { storedUrl },
        sessionToken = prefs.getString(KEY_HOSTED_TOKEN, "").orEmpty(),
        email = prefs.getString(KEY_HOSTED_EMAIL, "").orEmpty(),
        voice = voice,
        credits = credits,
        expiresAt = expiresAt,
    )
}

internal fun SharedPreferences.Editor.putHosted(hosted: HostedSettings): SharedPreferences.Editor =
    putBoolean(KEY_HOSTED_ENABLED, hosted.enabled)
        .putString(KEY_HOSTED_BASE_URL, hosted.normalizedBaseUrl)
        .putString(KEY_HOSTED_TOKEN, hosted.sessionToken.trim())
        .putString(KEY_HOSTED_EMAIL, hosted.email.trim())
        .putString(KEY_HOSTED_VOICE, hosted.resolvedVoice)
        .putLong(KEY_HOSTED_CREDITS, hosted.credits.coerceAtLeast(0L))
        .apply {
            val expiresAt = hosted.expiresAt?.takeIf { it > 0L }
            if (expiresAt != null) putLong(KEY_HOSTED_EXPIRES_AT, expiresAt) else remove(KEY_HOSTED_EXPIRES_AT)
        }
        .remove(LEGACY_HOSTED_BALANCE_MICRO)
