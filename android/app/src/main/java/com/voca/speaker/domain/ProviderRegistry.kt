package com.voca.speaker.domain

import androidx.compose.runtime.Immutable

@Immutable
data class AsrSpec(
    val vendor: AsrVendor,
    val label: String,
    val supportsOpus: Boolean,
    val maxAudioSec: Int,
    val requiredFields: List<String>,
)

@Immutable
data class TtsSpec(
    val vendor: TtsVendor,
    val label: String,
    val streaming: Boolean,
    val sampleRateHz: Int,
    val requiredFields: List<String>,
)

@Immutable
data class AssessorSpec(
    val provider: AssessorProvider,
    val label: String,
    val requiresReferenceText: Boolean,
    val maxAudioSec: Int,
    val supportsIpa: Boolean,
    val requiredFields: List<String>,
)

@Immutable
data class TextSpec(
    val id: String,
    val label: String,
    val supportsJsonMode: Boolean,
    val custom: Boolean,
    val requiredFields: List<String>,
)

/**
 * 四组供应商的统一能力注册表：用穷举表集中描述协议能力、音频上限与必填凭据字段，
 * 避免界面与状态机按供应商枚举散落条件分支，新增枚举项时编译期即强制补齐规格。
 */
object ProviderRegistry {

    // 与单轮录音上限（16kHz 16bit 单声道 5 分钟 / 9.6MB）对齐。
    private const val SingleTurnMaxAudioSec = 300

    // 下行合成统一使用 24kHz 单声道 16 位 PCM。
    private const val DownlinkSampleRateHz = 24_000

    private val asrByVendor: Map<AsrVendor, AsrSpec> =
        AsrVendor.entries.associateWith(::buildAsrSpec)

    private val ttsByVendor: Map<TtsVendor, TtsSpec> =
        TtsVendor.entries.associateWith(::buildTtsSpec)

    private val assessorByProvider: Map<AssessorProvider, AssessorSpec> =
        AssessorProvider.entries.associateWith(::buildAssessorSpec)

    private val textById: Map<String, TextSpec> = listOf(
        TextSpec(
            id = "deepseek",
            label = "DeepSeek",
            supportsJsonMode = true,
            custom = false,
            requiredFields = listOf("apiKey"),
        ),
        TextSpec(
            id = "qwen",
            label = "千问",
            supportsJsonMode = true,
            custom = false,
            requiredFields = listOf("apiKey"),
        ),
        TextSpec(
            id = "gemini",
            label = "Gemini",
            supportsJsonMode = true,
            custom = false,
            requiredFields = listOf("apiKey"),
        ),
        TextSpec(
            id = "openai",
            label = "OpenAI",
            supportsJsonMode = true,
            custom = false,
            requiredFields = listOf("apiKey"),
        ),
        TextSpec(
            id = "kimi",
            label = "Kimi",
            supportsJsonMode = true,
            custom = false,
            requiredFields = listOf("apiKey"),
        ),
        TextSpec(
            id = "glm",
            label = "GLM",
            supportsJsonMode = true,
            custom = false,
            requiredFields = listOf("apiKey"),
        ),
        TextSpec(
            id = "custom",
            label = "自定义端点",
            supportsJsonMode = true,
            custom = true,
            requiredFields = listOf("apiKey", "endpoint"),
        ),
    ).associateBy { it.id }

    val allAsr: List<AsrSpec> = AsrVendor.entries.map { asrByVendor.getValue(it) }
    val allTts: List<TtsSpec> = TtsVendor.entries.map { ttsByVendor.getValue(it) }
    val allAssessor: List<AssessorSpec> = AssessorProvider.entries.map { assessorByProvider.getValue(it) }
    val allText: List<TextSpec> = textById.values.toList()

    fun asr(vendor: AsrVendor): AsrSpec = asrByVendor.getValue(vendor)

    fun tts(vendor: TtsVendor): TtsSpec = ttsByVendor.getValue(vendor)

    fun assessor(provider: AssessorProvider): AssessorSpec = assessorByProvider.getValue(provider)

    fun text(id: String): TextSpec? = textById[id]

    private fun buildAsrSpec(vendor: AsrVendor): AsrSpec {
        val supportsOpus = when (vendor) {
            AsrVendor.Qwen,
            AsrVendor.Doubao,
            AsrVendor.Gemini,
            -> true
            // 腾讯云走 16kHz PCM 实时分片，OpenAI 转写接口上传 16kHz WAV。
            AsrVendor.Tencent,
            AsrVendor.OpenAi,
            -> false
        }
        return AsrSpec(
            vendor = vendor,
            label = vendor.label,
            supportsOpus = supportsOpus,
            maxAudioSec = SingleTurnMaxAudioSec,
            requiredFields = vendor.fields.map { it.key },
        )
    }

    private fun buildTtsSpec(vendor: TtsVendor): TtsSpec {
        // 千问、豆包、腾讯云与 OpenAI 均经 WebSocket 持续接收流式音频帧；Gemini 与 Azure 走分句 REST。
        val streaming = when (vendor) {
            TtsVendor.Qwen,
            TtsVendor.Doubao,
            TtsVendor.Tencent,
            TtsVendor.OpenAi,
            -> true
            TtsVendor.Gemini,
            TtsVendor.Azure,
            -> false
        }
        return TtsSpec(
            vendor = vendor,
            label = vendor.label,
            streaming = streaming,
            sampleRateHz = DownlinkSampleRateHz,
            requiredFields = vendor.fields.map { it.key },
        )
    }

    private fun buildAssessorSpec(provider: AssessorProvider): AssessorSpec = when (provider) {
        AssessorProvider.None -> AssessorSpec(
            provider = provider,
            label = provider.label,
            requiresReferenceText = false,
            maxAudioSec = 0,
            supportsIpa = false,
            requiredFields = emptyList(),
        )
        AssessorProvider.Azure -> AssessorSpec(
            provider = provider,
            label = provider.label,
            requiresReferenceText = false,
            maxAudioSec = 30,
            supportsIpa = true,
            requiredFields = provider.fields.map { it.key },
        )
        AssessorProvider.Tencent -> AssessorSpec(
            provider = provider,
            label = provider.label,
            requiresReferenceText = false,
            maxAudioSec = 60,
            supportsIpa = true,
            requiredFields = provider.fields.map { it.key },
        )
        AssessorProvider.Xfyun -> AssessorSpec(
            provider = provider,
            label = provider.label,
            requiresReferenceText = true,
            maxAudioSec = SingleTurnMaxAudioSec,
            supportsIpa = false,
            requiredFields = provider.fields.map { it.key },
        )
    }
}
