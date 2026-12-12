package com.voca.speaker.domain

/** 评测凭据表单的一项字段描述：把字段名、密文标志与读写边界收进领域模型，界面不再按供应商写分支。 */
data class CredentialField(
    val key: String,
    val label: String,
    val secret: Boolean = false,
    val read: (AssessorSettings) -> String,
)

enum class AssessorProvider(val label: String) {
    None("未选择"),
    Azure("微软 Azure 语音评测"),
    Tencent("腾讯智聆口语评测"),
    Xfyun("讯飞评测流式版");

    val fields: List<CredentialField>
        get() = when (this) {
            None -> emptyList()
            Azure -> listOf(
                CredentialField("key", "密钥", secret = true) { it.azureKey },
                CredentialField("region", "区域") { it.azureRegion },
            )
            Tencent -> listOf(
                CredentialField("appId", "AppID") { it.tencentAppId },
                CredentialField("secretId", "SecretID", secret = true) { it.tencentSecretId },
                CredentialField("secretKey", "SecretKey", secret = true) { it.tencentSecretKey },
            )
            Xfyun -> listOf(
                CredentialField("appId", "AppID") { it.xfyunAppId },
                CredentialField("apiKey", "APIKey", secret = true) { it.xfyunApiKey },
                CredentialField("apiSecret", "APISecret", secret = true) { it.xfyunApiSecret },
            )
        }

    fun detail(assessor: AssessorSettings): String = when (this) {
        None -> ""
        Azure -> assessor.azureRegion.ifBlank { "密钥与区域" }
        Tencent, Xfyun -> fields.joinToString("、") { it.label }
    }
}

/** 文本模型请求把密钥放在哪里，三档对应 Bearer 头、自定义头与查询参数。 */
enum class AuthKind { Bearer, Header, Query }

/**
 * 一家对话与分析供应商的配置：密钥、挑好的模型、自定义端点与鉴权落点。
 * endpoint 与 auth 留空表示用目录里的默认值，只有自定义端点需要手填。
 */
data class AnalysisCredentials(
    val apiKey: String = "",
    val model: String = "",
    val endpoint: String = "",
    val authKind: AuthKind? = null,
    val authName: String = "",
    val authPrefix: String = "",
) {
    val ready: Boolean get() = apiKey.isNotBlank()
}

/**
 * 对话与文本分析设置。provider 是当前生效的那家，saved 按供应商 id 各存一份，
 * 配第二家不会覆盖第一家，切回来时密钥与已选模型都在。空串表示一家都没选。
 */
data class AnalysisSettings(
    val provider: String = "",
    val saved: Map<String, AnalysisCredentials> = emptyMap(),
    val thinking: Boolean = false,
) {
    fun of(id: String): AnalysisCredentials = saved[id] ?: AnalysisCredentials()

    val active: AnalysisCredentials get() = of(provider)

    fun amend(id: String, transform: (AnalysisCredentials) -> AnalysisCredentials): AnalysisSettings =
        copy(saved = saved + (id to transform(of(id))))

    fun select(id: String): AnalysisSettings = copy(provider = id)

    fun selectIfReady(id: String): AnalysisSettings = if (of(id).ready) select(id) else this

    fun cleared(id: String): AnalysisSettings {
        val rest = copy(saved = saved - id)
        if (provider != id) return rest
        return rest.copy(provider = rest.saved.entries.firstOrNull { it.value.ready }?.key.orEmpty())
    }

    val apiKey: String get() = active.apiKey
    val model: String get() = active.model
    val endpoint: String get() = active.endpoint
    val authKind: AuthKind? get() = active.authKind
    val authName: String get() = active.authName
    val authPrefix: String get() = active.authPrefix
}

/**
 * 三家发音评测的凭据各占一组。resolvedProvider 只认显式选择，选中且齐备才生效。
 */
data class AssessorSettings(
    val provider: AssessorProvider = AssessorProvider.None,
    val azureKey: String = "",
    val azureRegion: String = "",
    val tencentAppId: String = "",
    val tencentSecretId: String = "",
    val tencentSecretKey: String = "",
    val xfyunAppId: String = "",
    val xfyunApiKey: String = "",
    val xfyunApiSecret: String = "",
) {
    fun ready(vendor: AssessorProvider): Boolean = when (vendor) {
        AssessorProvider.Azure -> azureKey.isNotBlank() && azureRegion.isNotBlank()
        AssessorProvider.Tencent ->
            tencentAppId.isNotBlank() && tencentSecretId.isNotBlank() && tencentSecretKey.isNotBlank()
        AssessorProvider.Xfyun ->
            xfyunAppId.isNotBlank() && xfyunApiKey.isNotBlank() && xfyunApiSecret.isNotBlank()
        AssessorProvider.None -> false
    }

    val resolvedProvider: AssessorProvider
        get() = provider.takeIf(::ready) ?: AssessorProvider.None

    fun select(vendor: AssessorProvider): AssessorSettings = if (ready(vendor)) copy(provider = vendor) else this

    fun withAzure(key: String, region: String): AssessorSettings =
        copy(azureKey = key.trim(), azureRegion = region.trim()).select(AssessorProvider.Azure)

    fun withTencent(appId: String, secretId: String, secretKey: String): AssessorSettings =
        copy(
            tencentAppId = appId.trim(),
            tencentSecretId = secretId.trim(),
            tencentSecretKey = secretKey.trim(),
        ).select(AssessorProvider.Tencent)

    fun withXfyun(appId: String, apiKey: String, apiSecret: String): AssessorSettings =
        copy(
            xfyunAppId = appId.trim(),
            xfyunApiKey = apiKey.trim(),
            xfyunApiSecret = apiSecret.trim(),
        ).select(AssessorProvider.Xfyun)

    fun apply(vendor: AssessorProvider, values: Map<String, String>): AssessorSettings = when (vendor) {
        AssessorProvider.Azure -> withAzure(values["key"].orEmpty(), values["region"].orEmpty())
        AssessorProvider.Tencent -> withTencent(
            appId = values["appId"].orEmpty(),
            secretId = values["secretId"].orEmpty(),
            secretKey = values["secretKey"].orEmpty(),
        )
        AssessorProvider.Xfyun -> withXfyun(
            appId = values["appId"].orEmpty(),
            apiKey = values["apiKey"].orEmpty(),
            apiSecret = values["apiSecret"].orEmpty(),
        )
        AssessorProvider.None -> this
    }

    fun cleared(vendor: AssessorProvider): AssessorSettings {
        val rest = when (vendor) {
            AssessorProvider.Azure -> copy(azureKey = "", azureRegion = "")
            AssessorProvider.Tencent -> copy(tencentAppId = "", tencentSecretId = "", tencentSecretKey = "")
            AssessorProvider.Xfyun -> copy(xfyunAppId = "", xfyunApiKey = "", xfyunApiSecret = "")
            AssessorProvider.None -> this
        }
        if (provider != vendor) return rest
        return rest.copy(
            provider = AssessorProvider.entries.firstOrNull { it != vendor && rest.ready(it) }
                ?: AssessorProvider.None,
        )
    }
}

data class AppSettings(
    val asr: AsrSettings = AsrSettings(),
    val tts: TtsSettings = TtsSettings(),
    val analysis: AnalysisSettings = AnalysisSettings(),
    val assessor: AssessorSettings = AssessorSettings(),
    val prompt: String = "",
    val hosted: HostedSettings = HostedSettings(),
    val onboardingCompleted: Boolean = false,
    val skin: String = "night",
)
