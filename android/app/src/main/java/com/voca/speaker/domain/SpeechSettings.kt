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

    const val PreviewBaseUrl = "https://voca.onecat.work/voices"

    fun previewUrl(vendorKey: String, id: String): String {
        val safeId = id.trim().replace(":", "_")
        return "$PreviewBaseUrl/${vendorKey.lowercase()}/$safeId.mp3"
    }

    fun previewUrl(vendor: TtsVendor, id: String): String = previewUrl(vendor.key, id)

    private const val QWEN_GROUP = "Qwen-Audio 3.1"
    private val QWEN: List<VoiceOption> = listOf(
        VoiceOption("longanhuan_v3.1", "女声 · 多语种，明亮自然", name = "龙安欢", default = true, group = QWEN_GROUP),
        VoiceOption("longanlingxin_v3.1", "女声 · 多语种，温和亲切", name = "龙安灵心", group = QWEN_GROUP),
        VoiceOption("xunanchuan_v3.1", "男声 · 多语种，磁性沉稳", name = "许南川", group = QWEN_GROUP),
        VoiceOption("longanfengyue_v3.1", "女声 · 多语种，自然亲切", name = "龙安风悦", group = QWEN_GROUP),
        VoiceOption("andi_v3.1", "男声 · ABC 英文口音", name = "安迪", group = QWEN_GROUP),
    )

    private const val DOUBAO_GROUP = "Seed-TTS 3.0"
    private val DOUBAO: List<VoiceOption> = listOf(
        VoiceOption("multi_female_lisa_v3_uranus_bigtts", "美式女声 · 自然口语", name = "Lisa", default = true, group = DOUBAO_GROUP),
        VoiceOption("multi_male_tim_v3_uranus_bigtts", "美式男声 · 自然口语", name = "Tim", group = DOUBAO_GROUP),
        VoiceOption("multi_female_stokie_v3_uranus_bigtts", "英式女声 · 清晰纯正", name = "Stokie", group = DOUBAO_GROUP),
        VoiceOption("multi_female_yingyujiaoxue_v3_uranus_bigtts", "美式女声 · 英语教学", name = "Tina", group = DOUBAO_GROUP),
        VoiceOption("multi_female_xiaohe_taiwan_v3_uranus_bigtts", "女声 · 中英双语，温柔", name = "小何", group = DOUBAO_GROUP),
        VoiceOption("multi_male_m191_v3_uranus_bigtts", "男声 · 中英双语，沉稳", name = "云舟", group = DOUBAO_GROUP),
    )

    private const val TENCENT_V2_GROUP = "超自然大模型 2.0"
    private val TENCENT: List<VoiceOption> = listOf(
        VoiceOption("402000", "女声 · 中英双语，自然口语", name = "云晓芙", default = true, group = TENCENT_V2_GROUP),
        VoiceOption("402001", "女声 · 中英双语，温柔甜美", name = "云小团", group = TENCENT_V2_GROUP),
        VoiceOption("402002", "男声 · 中英双语，磁性沉稳", name = "云大围", group = TENCENT_V2_GROUP),
        VoiceOption("403006", "美式女声 · 中英双语", name = "YunMia", group = TENCENT_V2_GROUP),
        VoiceOption("403007", "美式男声 · 中英双语", name = "YunLeo", group = TENCENT_V2_GROUP),
    )

    private const val GEMINI_GROUP = "精选音色"
    private val GEMINI: List<VoiceOption> = listOf(
        VoiceOption("Aoede", "女声 · 轻快随性，多语种", default = true, group = GEMINI_GROUP),
        VoiceOption("Zephyr", "女声 · 明亮清晰，多语种", group = GEMINI_GROUP),
        VoiceOption("Kore", "女声 · 坚定利落，多语种", group = GEMINI_GROUP),
        VoiceOption("Charon", "男声 · 低沉稳重，多语种", group = GEMINI_GROUP),
        VoiceOption("Puck", "男声 · 活泼轻快，多语种", group = GEMINI_GROUP),
    )

    private const val OPENAI_GROUP = "精选音色"
    private val OPENAI: List<VoiceOption> = listOf(
        VoiceOption("marin", "女声 · 明亮自然，多语种", default = true, group = OPENAI_GROUP),
        VoiceOption("cedar", "男声 · 沉稳中性，多语种", group = OPENAI_GROUP),
        VoiceOption("coral", "女声 · 亲切明快，多语种", group = OPENAI_GROUP),
        VoiceOption("sage", "女声 · 温和知性，多语种", group = OPENAI_GROUP),
        VoiceOption("ash", "男声 · 低沉磁性，多语种", group = OPENAI_GROUP),
    )

    private const val AZURE_GROUP = "DragonHD 高清神经音色"
    private val AZURE: List<VoiceOption> = listOf(
        VoiceOption("en-US-Ava:DragonHDLatestNeural", "美式女声 · 自然亲切", name = "Ava", default = true, group = AZURE_GROUP),
        VoiceOption("en-US-Andrew:DragonHDLatestNeural", "美式男声 · 温暖沉稳", name = "Andrew", group = AZURE_GROUP),
        VoiceOption("en-US-Emma:DragonHDLatestNeural", "美式女声 · 明快清晰", name = "Emma", group = AZURE_GROUP),
        VoiceOption("en-US-Brian:DragonHDLatestNeural", "美式男声 · 随性真诚", name = "Brian", group = AZURE_GROUP),
        VoiceOption("en-GB-Sonia:DragonHDLatestNeural", "英式女声 · 沉稳纯正", name = "Sonia", group = AZURE_GROUP),
        VoiceOption("en-GB-Ryan:DragonHDLatestNeural", "英式男声 · 清晰礼貌", name = "Ryan", group = AZURE_GROUP),
    )
}
