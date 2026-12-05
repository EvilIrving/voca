package com.voca.speaker.domain

/** 表单字段描述：把凭据键、中文标签与密文标志收进领域模型，设置页不写供应商分支。 */
data class SpeechCredentialField(
    val key: String,
    val label: String,
    val secret: Boolean = false,
) {
    companion object {
        val ApiKey = SpeechCredentialField("key", "API Key", secret = true)
        val AzureKey = SpeechCredentialField("key", "密钥", secret = true)
        val AzureRegion = SpeechCredentialField("region", "区域")
        val AppId = SpeechCredentialField("appId", "AppID", secret = false)
        val SecretId = SpeechCredentialField("secretId", "SecretID", secret = false)
        val SecretKey = SpeechCredentialField("secretKey", "SecretKey", secret = true)
    }
}

/** 一条合成音色：id 原样传给接口，name 与 style 供设置页下拉展示，group 用于分族。 */
data class VoiceOption(
    val id: String,
    val style: String,
    val name: String = id,
    val default: Boolean = false,
    val group: String = "",
)

/** 语音识别供应商：松手后把整段录音转成文字。 */
enum class AsrVendor(val label: String, val defaultModel: String) {
    Qwen("千问语音识别", "qwen-audio-3.1-asr-flash"),
    Doubao("豆包语音识别", "volc.seedasr.auc"),
    Tencent("腾讯云语音识别", "Hy-ASR-3.0-preview"),
    Gemini("Gemini 语音识别", "gemini-3.5-transcribe"),
    OpenAi("OpenAI 语音识别", "gpt-transcribe");

    val key: String get() = name.lowercase()

    val fields: List<SpeechCredentialField>
        get() = when (this) {
            Tencent -> listOf(
                SpeechCredentialField.AppId,
                SpeechCredentialField.SecretId,
                SpeechCredentialField.SecretKey,
            )
            else -> listOf(SpeechCredentialField.ApiKey)
        }

    fun readFields(settings: AsrSettings): Map<String, String> = when (this) {
        Tencent -> mapOf(
            "appId" to settings.tencentAppId,
            "secretId" to settings.tencentSecretId,
            "secretKey" to settings.tencentSecretKey,
        )
        else -> mapOf("key" to settings.keyOf(this))
    }
}

/** 语音识别设置：各家凭据独立存放，选谁谁生效。 */
data class AsrSettings(
    val provider: AsrVendor? = null,
    val qwenApiKey: String = "",
    val doubaoApiKey: String = "",
    val tencentAppId: String = "",
    val tencentSecretId: String = "",
    val tencentSecretKey: String = "",
    val geminiKey: String = "",
    val openAiKey: String = "",
) {
    fun keyOf(vendor: AsrVendor): String = when (vendor) {
        AsrVendor.Qwen -> qwenApiKey
        AsrVendor.Doubao -> doubaoApiKey
        AsrVendor.Tencent -> tencentSecretKey
        AsrVendor.Gemini -> geminiKey
        AsrVendor.OpenAi -> openAiKey
    }

    fun fieldsOf(vendor: AsrVendor): Map<String, String> = vendor.readFields(this)

    fun ready(vendor: AsrVendor): Boolean = when (vendor) {
        AsrVendor.Tencent ->
            tencentAppId.isNotBlank() && tencentSecretId.isNotBlank() && tencentSecretKey.isNotBlank()
        else -> keyOf(vendor).isNotBlank()
    }

    val ready: Boolean get() = provider?.let(::ready) == true

    val resolvedProvider: AsrVendor? get() = provider?.takeIf(::ready)

    val activeKey: String get() = provider?.let(::keyOf).orEmpty()

    fun withKey(vendor: AsrVendor, key: String): AsrSettings = when (vendor) {
        AsrVendor.Qwen -> copy(qwenApiKey = key.trim())
        AsrVendor.Doubao -> copy(doubaoApiKey = key.trim())
        AsrVendor.Tencent -> copy(tencentSecretKey = key.trim())
        AsrVendor.Gemini -> copy(geminiKey = key.trim())
        AsrVendor.OpenAi -> copy(openAiKey = key.trim())
    }

    fun withTencent(appId: String, secretId: String, secretKey: String): AsrSettings =
        copy(
            tencentAppId = appId.trim(),
            tencentSecretId = secretId.trim(),
            tencentSecretKey = secretKey.trim(),
        )

    fun saved(vendor: AsrVendor, key: String): AsrSettings =
        withKey(vendor, key).selectIfReady(vendor)

    fun apply(vendor: AsrVendor, values: Map<String, String>): AsrSettings {
        val updated = when (vendor) {
            AsrVendor.Tencent -> withTencent(
                appId = values["appId"].orEmpty(),
                secretId = values["secretId"].orEmpty(),
                secretKey = values["secretKey"].orEmpty(),
            )
            else -> withKey(vendor, values["key"].orEmpty())
        }
        return updated.selectIfReady(vendor)
    }

    fun select(vendor: AsrVendor): AsrSettings = copy(provider = vendor)

    fun selectIfReady(vendor: AsrVendor): AsrSettings =
        if (ready(vendor)) select(vendor) else this

    fun cleared(vendor: AsrVendor): AsrSettings {
        val rest = when (vendor) {
            AsrVendor.Tencent -> copy(tencentAppId = "", tencentSecretId = "", tencentSecretKey = "")
            else -> withKey(vendor, "")
        }
        if (provider != vendor) return rest
        return rest.copy(provider = AsrVendor.entries.firstOrNull { it != vendor && rest.ready(it) })
    }
}

/** 语音合成供应商：把回复文字实时合成 24kHz 音频并支持例句/改写朗读。 */
enum class TtsVendor(val label: String, val defaultModel: String) {
    Qwen("千问语音合成", "qwen-audio-3.1-tts-flash"),
    Doubao("豆包语音合成", "doubao-seed-tts-3.0"),
    Tencent("腾讯云语音合成", "stream_wsv2"),
    Gemini("Gemini 语音合成", "gemini-3.8-flash-tts"),
    OpenAi("OpenAI 语音合成", "gpt-realtime-2.1-mini"),
    Azure("微软 Azure 语音合成", "en-US-Ava:DragonHDLatestNeural");

    val key: String get() = name.lowercase()

    val fields: List<SpeechCredentialField>
        get() = when (this) {
            Tencent -> listOf(
                SpeechCredentialField.AppId,
                SpeechCredentialField.SecretId,
                SpeechCredentialField.SecretKey,
            )
            Azure -> listOf(
                SpeechCredentialField.AzureKey,
                SpeechCredentialField.AzureRegion,
            )
            else -> listOf(SpeechCredentialField.ApiKey)
        }

    fun readFields(settings: TtsSettings): Map<String, String> = when (this) {
        Tencent -> mapOf(
            "appId" to settings.tencentAppId,
            "secretId" to settings.tencentSecretId,
            "secretKey" to settings.tencentSecretKey,
        )
        Azure -> mapOf("key" to settings.azureKey, "region" to settings.azureRegion)
        else -> mapOf("key" to settings.keyOf(this))
    }
}

/** 语音合成设置：各家凭据与音色独立存放，选谁谁生效。 */
data class TtsSettings(
    val provider: TtsVendor? = null,
    val qwenApiKey: String = "",
    val doubaoApiKey: String = "",
    val tencentAppId: String = "",
    val tencentSecretId: String = "",
    val tencentSecretKey: String = "",
    val geminiKey: String = "",
    val openAiKey: String = "",
    val azureKey: String = "",
    val azureRegion: String = "",
    val voices: Map<TtsVendor, String> = emptyMap(),
) {
    fun keyOf(vendor: TtsVendor): String = when (vendor) {
        TtsVendor.Qwen -> qwenApiKey
        TtsVendor.Doubao -> doubaoApiKey
        TtsVendor.Tencent -> tencentSecretKey
        TtsVendor.Gemini -> geminiKey
        TtsVendor.OpenAi -> openAiKey
        TtsVendor.Azure -> azureKey
    }

    fun fieldsOf(vendor: TtsVendor): Map<String, String> = vendor.readFields(this)

    fun ready(vendor: TtsVendor): Boolean = when (vendor) {
        TtsVendor.Tencent ->
            tencentAppId.isNotBlank() && tencentSecretId.isNotBlank() && tencentSecretKey.isNotBlank()
        TtsVendor.Azure -> azureKey.isNotBlank() && azureRegion.isNotBlank()
        else -> keyOf(vendor).isNotBlank()
    }

    val ready: Boolean get() = provider?.let(::ready) == true

    val resolvedProvider: TtsVendor? get() = provider?.takeIf(::ready)

    fun voiceOf(vendor: TtsVendor): String =
        TtsVoiceCatalog.resolve(vendor, voices[vendor])

    val voice: String get() = provider?.let(::voiceOf).orEmpty()

    fun withKey(vendor: TtsVendor, key: String): TtsSettings = when (vendor) {
        TtsVendor.Qwen -> copy(qwenApiKey = key.trim())
        TtsVendor.Doubao -> copy(doubaoApiKey = key.trim())
        TtsVendor.Tencent -> copy(tencentSecretKey = key.trim())
        TtsVendor.Gemini -> copy(geminiKey = key.trim())
        TtsVendor.OpenAi -> copy(openAiKey = key.trim())
        TtsVendor.Azure -> copy(azureKey = key.trim())
    }

    fun withTencent(appId: String, secretId: String, secretKey: String): TtsSettings =
        copy(
            tencentAppId = appId.trim(),
            tencentSecretId = secretId.trim(),
            tencentSecretKey = secretKey.trim(),
        )

    fun withAzure(key: String, region: String): TtsSettings =
        copy(azureKey = key.trim(), azureRegion = region.trim())

    fun withVoice(vendor: TtsVendor, voice: String): TtsSettings =
        copy(voices = voices + (vendor to voice))

    fun apply(
        vendor: TtsVendor,
        values: Map<String, String>,
        voice: String = voiceOf(vendor),
    ): TtsSettings {
        val updated = when (vendor) {
            TtsVendor.Tencent -> withTencent(
                appId = values["appId"].orEmpty(),
                secretId = values["secretId"].orEmpty(),
                secretKey = values["secretKey"].orEmpty(),
            )
            TtsVendor.Azure -> withAzure(values["key"].orEmpty(), values["region"].orEmpty())
            else -> withKey(vendor, values["key"].orEmpty())
        }
        return updated.withVoice(vendor, voice).selectIfReady(vendor)
    }

    fun select(vendor: TtsVendor): TtsSettings = copy(provider = vendor)

    fun selectIfReady(vendor: TtsVendor): TtsSettings =
        if (ready(vendor)) select(vendor) else this

    fun cleared(vendor: TtsVendor): TtsSettings {
        val rest = when (vendor) {
            TtsVendor.Tencent -> copy(tencentAppId = "", tencentSecretId = "", tencentSecretKey = "")
            TtsVendor.Azure -> copy(azureKey = "", azureRegion = "")
            else -> withKey(vendor, "")
        }
        if (provider != vendor) return rest
        return rest.copy(provider = TtsVendor.entries.firstOrNull { it != vendor && rest.ready(it) })
    }
}

/**
 * 语音合成静态音色目录：按合成供应商分档，全部选用经接口核实可用的音色。
 */
object TtsVoiceCatalog {

    fun voices(vendor: TtsVendor): List<VoiceOption> = when (vendor) {
        TtsVendor.Qwen -> QWEN
        TtsVendor.Doubao -> DOUBAO
        TtsVendor.Tencent -> TENCENT
        TtsVendor.Gemini -> GEMINI
        TtsVendor.OpenAi -> OPENAI
        TtsVendor.Azure -> AZURE
    }

    fun defaultId(vendor: TtsVendor): String =
        voices(vendor).firstOrNull { it.default }?.id ?: voices(vendor).first().id

    fun isKnown(vendor: TtsVendor, id: String): Boolean = voices(vendor).any { it.id == id }

    /** 目录内音色原样保留，未命中时回落到该供应商默认音色。 */
    fun resolve(vendor: TtsVendor, id: String?): String {
        val raw = id?.trim().orEmpty()
        return raw.takeIf { isKnown(vendor, it) } ?: defaultId(vendor)
    }

    fun displayName(vendor: TtsVendor, id: String): String =
        voices(vendor).firstOrNull { it.id == id }?.name ?: id

    private const val QWEN_GROUP = "Qwen-Audio 3.1"
    private val QWEN: List<VoiceOption> = listOf(
        VoiceOption("longanhuan_v3.1", "女声 · 中英双语，明亮自然", name = "龙安环", default = true, group = QWEN_GROUP),
        VoiceOption("longanlingxin_v3.1", "女声 · 中英双语，温和亲切", name = "龙安灵心", group = QWEN_GROUP),
        VoiceOption("xunanchuan_v3.1", "男声 · 中英双语，沉稳自然", name = "许南川", group = QWEN_GROUP),
        VoiceOption("longanyang_v3.1", "男声 · 中英双语，阳光清爽", name = "龙安洋", group = QWEN_GROUP),
    )

    private const val DOUBAO_GROUP = "Seed-TTS 3.0"
    private val DOUBAO: List<VoiceOption> = listOf(
        VoiceOption("multi_female_lisa_v3_uranus_bigtts", "美式女声 · 陪聊口语，自然地道", name = "Lisa", default = true, group = DOUBAO_GROUP),
        VoiceOption("multi_male_tim_v3_uranus_bigtts", "美式男声 · 陪聊口语，自然地道", name = "Tim", group = DOUBAO_GROUP),
        VoiceOption("multi_female_stokie_v3_uranus_bigtts", "英式女声 · 陪聊口语，清晰纯正", name = "Stokie", group = DOUBAO_GROUP),
        VoiceOption("multi_female_xiaohe_taiwan_v3_uranus_bigtts", "女声 · 中英双语，温柔陪伴", name = "小何", group = DOUBAO_GROUP),
        VoiceOption("multi_male_m191_v3_uranus_bigtts", "男声 · 中英双语，沉稳清晰", name = "云舟", group = DOUBAO_GROUP),
    )

    private const val TENCENT_V2_GROUP = "超自然大模型 2.0"
    private val TENCENT: List<VoiceOption> = listOf(
        VoiceOption("402000", "聊天女声 · 中英双语，自然口语", name = "云晓芙", default = true, group = TENCENT_V2_GROUP),
        VoiceOption("402001", "温柔女声 · 中英双语，甜美陪伴", name = "云小团", group = TENCENT_V2_GROUP),
        VoiceOption("402002", "磁性男声 · 中英双语，沉稳交流", name = "云大围", group = TENCENT_V2_GROUP),
    )

    private const val GEMINI_GROUP = "预置音色"
    private val GEMINI: List<VoiceOption> = listOf(
        VoiceOption("Aoede", "轻快", default = true, group = GEMINI_GROUP),
        VoiceOption("Zephyr", "明亮", group = GEMINI_GROUP),
        VoiceOption("Puck", "活泼", group = GEMINI_GROUP),
        VoiceOption("Charon", "稳重", group = GEMINI_GROUP),
        VoiceOption("Kore", "坚定", group = GEMINI_GROUP),
        VoiceOption("Fenrir", "激昂", group = GEMINI_GROUP),
        VoiceOption("Leda", "年轻", group = GEMINI_GROUP),
        VoiceOption("Orus", "坚定", group = GEMINI_GROUP),
        VoiceOption("Callirrhoe", "随和", group = GEMINI_GROUP),
        VoiceOption("Autonoe", "明亮", group = GEMINI_GROUP),
        VoiceOption("Enceladus", "气声", group = GEMINI_GROUP),
        VoiceOption("Iapetus", "清晰", group = GEMINI_GROUP),
        VoiceOption("Umbriel", "随和", group = GEMINI_GROUP),
        VoiceOption("Algieba", "顺滑", group = GEMINI_GROUP),
        VoiceOption("Despina", "顺滑", group = GEMINI_GROUP),
        VoiceOption("Erinome", "清晰", group = GEMINI_GROUP),
        VoiceOption("Algenib", "沙哑", group = GEMINI_GROUP),
        VoiceOption("Rasalgethi", "信息型", group = GEMINI_GROUP),
        VoiceOption("Laomedeia", "活泼", group = GEMINI_GROUP),
        VoiceOption("Achernar", "柔和", group = GEMINI_GROUP),
        VoiceOption("Alnilam", "坚定", group = GEMINI_GROUP),
        VoiceOption("Schedar", "平稳", group = GEMINI_GROUP),
        VoiceOption("Gacrux", "成熟", group = GEMINI_GROUP),
        VoiceOption("Pulcherrima", "外向", group = GEMINI_GROUP),
        VoiceOption("Achird", "友好", group = GEMINI_GROUP),
        VoiceOption("Zubenelgenubi", "随性", group = GEMINI_GROUP),
        VoiceOption("Vindemiatrix", "温柔", group = GEMINI_GROUP),
        VoiceOption("Sadachbia", "生动", group = GEMINI_GROUP),
        VoiceOption("Sadaltager", "博学", group = GEMINI_GROUP),
        VoiceOption("Sulafat", "温暖", group = GEMINI_GROUP),
    )

    private const val OPENAI_GROUP = "内置音色"
    private val OPENAI: List<VoiceOption> = listOf(
        VoiceOption("alloy", "中性", default = true, group = OPENAI_GROUP),
        VoiceOption("ash", "沉稳", group = OPENAI_GROUP),
        VoiceOption("ballad", "叙事", group = OPENAI_GROUP),
        VoiceOption("coral", "明亮", group = OPENAI_GROUP),
        VoiceOption("echo", "低沉", group = OPENAI_GROUP),
        VoiceOption("sage", "温和", group = OPENAI_GROUP),
        VoiceOption("shimmer", "轻软", group = OPENAI_GROUP),
        VoiceOption("verse", "亲切", group = OPENAI_GROUP),
        VoiceOption("marin", "自然", group = OPENAI_GROUP),
        VoiceOption("cedar", "厚实", group = OPENAI_GROUP),
    )

    private const val AZURE_GROUP = "DragonHD 高清神经音色"
    private val AZURE: List<VoiceOption> = listOf(
        VoiceOption("en-US-Ava:DragonHDLatestNeural", "美式女声 · 大模型高清，自然情感", name = "Ava", default = true, group = AZURE_GROUP),
        VoiceOption("en-US-Andrew:DragonHDLatestNeural", "美式男声 · 大模型高清，温暖自然", name = "Andrew", group = AZURE_GROUP),
        VoiceOption("en-US-Emma:DragonHDLatestNeural", "美式女声 · 大模型高清，明快清晰", name = "Emma", group = AZURE_GROUP),
        VoiceOption("en-US-Brian:DragonHDLatestNeural", "美式男声 · 大模型高清，沉稳亲切", name = "Brian", group = AZURE_GROUP),
    )
}
