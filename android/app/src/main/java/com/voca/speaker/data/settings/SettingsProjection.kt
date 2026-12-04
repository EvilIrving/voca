package com.voca.speaker.data.settings

import com.voca.speaker.data.analysis.TextProvider
import com.voca.speaker.data.analysis.TextProviderCatalog
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.AsrVendor
import com.voca.speaker.domain.AssessorProvider
import com.voca.speaker.domain.ProviderGroup
import com.voca.speaker.domain.ProviderLine
import com.voca.speaker.domain.TtsVendor
import com.voca.speaker.domain.TtsVoiceCatalog
import com.voca.speaker.domain.key

/**
 * 设置页四组供应商投影：语音识别、对话与分析、语音合成、发音评测。
 * 界面只消费 [ProviderLine]，不写供应商分支。
 */
object SettingsProjection {

    fun providerLines(settings: AppSettings): List<ProviderLine> {
        val asr = settings.asr
        val asrLines = AsrVendor.entries.map { vendor ->
            ProviderLine(
                group = ProviderGroup.Asr,
                key = vendor.key,
                name = vendor.label,
                detail = vendor.defaultModel,
                configured = asr.ready(vendor),
                active = asr.provider == vendor,
            )
        }
        val analysis = settings.analysis
        val textLines = TextProviderCatalog.all.map { provider ->
            val own = analysis.of(provider.id)
            ProviderLine(
                group = ProviderGroup.Text,
                key = provider.id,
                name = provider.label,
                detail = own.model.ifBlank { hostOf(provider) },
                configured = own.ready,
                active = analysis.provider == provider.id,
            )
        }
        val tts = settings.tts
        val ttsLines = TtsVendor.entries.map { vendor ->
            val voiceLabel = TtsVoiceCatalog.displayName(vendor, tts.voiceOf(vendor))
            ProviderLine(
                group = ProviderGroup.Tts,
                key = vendor.key,
                name = vendor.label,
                detail = "$voiceLabel · ${vendor.defaultModel}",
                configured = tts.ready(vendor),
                active = tts.provider == vendor,
            )
        }
        val assessor = settings.assessor
        val assessorLines = AssessorProvider.entries.filter { it != AssessorProvider.None }.map { vendor ->
            ProviderLine(
                group = ProviderGroup.Assessor,
                key = vendor.key,
                name = vendor.label,
                detail = vendor.detail(assessor),
                configured = assessor.ready(vendor),
                active = assessor.resolvedProvider == vendor,
            )
        }
        return asrLines + textLines + ttsLines + assessorLines
    }

    private fun hostOf(provider: TextProvider): String =
        provider.endpoint.substringAfter("://").substringBefore('/').ifBlank { "未填写" }
}
