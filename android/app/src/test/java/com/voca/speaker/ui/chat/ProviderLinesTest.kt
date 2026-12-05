package com.voca.speaker.ui.chat

import com.voca.speaker.data.analysis.TextModel
import com.voca.speaker.data.analysis.TextProviderCatalog
import com.voca.speaker.data.settings.SettingsProjection
import com.voca.speaker.domain.AnalysisCredentials
import com.voca.speaker.domain.AnalysisSettings
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import com.voca.speaker.domain.AssessorProvider
import com.voca.speaker.domain.AssessorSettings
import com.voca.speaker.domain.AuthKind
import com.voca.speaker.domain.ProviderGroup
import com.voca.speaker.domain.ProviderLine
import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVendor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页四组投影：语音识别、对话与分析、语音合成、发音评测。
 */
class ProviderLinesTest {

    @Test
    fun `语音识别五行，第二行是默认模型名`() {
        val lines = group(AppSettings(), ProviderGroup.Asr)

        assertEquals(listOf("qwen", "doubao", "tencent", "gemini", "openai"), lines.map { it.key })
        assertEquals(
            listOf("qwen-audio-3.1-asr-flash", "volc.seedasr.auc", "Hy-ASR-3.0-preview", "gemini-3.5-transcribe", "gpt-transcribe"),
            lines.map { it.detail },
        )
        assertTrue(lines.none { it.configured })
        assertTrue(lines.none { it.active })
    }

    @Test
    fun `语音合成六行，第二行带当前音色展示名与模型名`() {
        val tts = TtsSettings(qwenApiKey = "sk-qwen", doubaoApiKey = "db-key")
            .withVoice(TtsVendor.Doubao, "multi_female_xiaohe_taiwan_v3_uranus_bigtts")
            .select(TtsVendor.Doubao)
        val lines = group(AppSettings(tts = tts), ProviderGroup.Tts)

        assertEquals(listOf("qwen", "doubao", "tencent", "gemini", "openai", "azure"), lines.map { it.key })
        assertEquals(listOf("doubao"), lines.filter { it.active }.map { it.key })
        assertTrue(lines.first { it.key == "doubao" }.detail.startsWith("小何"))
        assertTrue(lines.first { it.key == "gemini" }.detail.endsWith("gemini-3.8-flash-tts"))
        assertTrue(lines.first { it.key == "tencent" }.detail.startsWith("云晓芙"))
        assertTrue(lines.first { it.key == "qwen" }.configured)
        assertFalse(lines.first { it.key == "gemini" }.configured)
    }

    @Test
    fun `对话与分析八家一行不落，包含千问与自定义端点`() {
        val settings = AppSettings(
            analysis = AnalysisSettings(
                provider = "deepseek",
                saved = mapOf("deepseek" to AnalysisCredentials(apiKey = "sk-deep", model = "deepseek-chat")),
            ),
        )
        val lines = group(settings, ProviderGroup.Text)

        assertEquals(8, lines.size)
        assertEquals(
            listOf("deepseek", "qwen", "gemini", "openai", "anthropic", "kimi", "glm", "custom"),
            lines.map { it.key },
        )
        assertEquals("deepseek-chat", lines.first { it.key == "deepseek" }.detail)
        assertTrue(lines.first { it.key == "deepseek" }.active)
        assertEquals("dashscope.aliyuncs.com", lines.first { it.key == "qwen" }.detail)
    }

    @Test
    fun `评测三行各看自己的凭据，生效只认显式选中的那家`() {
        val azure = AssessorSettings().withAzure("key", "eastasia")
        val both = azure.withXfyun("app", "key", "secret")
        val rows = group(AppSettings(assessor = both), ProviderGroup.Assessor)

        assertEquals(listOf("azure", "tencent", "xfyun"), rows.map { it.key })
        assertEquals(listOf("xfyun"), rows.filter { it.active }.map { it.key })
        assertEquals(AssessorProvider.Xfyun, both.resolvedProvider)
    }

    @Test
    fun `自定义端点与清单注入保持独立`() {
        val settings = AppSettings(
            asr = AsrSettings(qwenApiKey = "sk-qwen").select(AsrVendor.Qwen),
            analysis = AnalysisSettings(
                provider = TextProviderCatalog.CustomId,
                saved = mapOf(
                    TextProviderCatalog.CustomId to AnalysisCredentials(
                        apiKey = "sk-custom",
                        model = "my-model",
                        endpoint = "https://api.example.com/v1",
                        authKind = AuthKind.Header,
                        authName = "x-api-key",
                    ),
                ),
            ),
        )
        val custom = group(settings, ProviderGroup.Text).first { it.key == TextProviderCatalog.CustomId }
        assertEquals("my-model", custom.detail)
        assertTrue(custom.configured && custom.active)

        val injected = injectModels(TextProviderCatalog.all, "qwen", listOf(TextModel("qwen-flash-2025-07-28")))
        assertEquals(listOf("qwen-flash-2025-07-28"), injected.first { it.id == "qwen" }.models.map { it.id })
        assertTrue(injected.first { it.id == "deepseek" }.models.isEmpty())
    }

    private fun group(settings: AppSettings, group: ProviderGroup): List<ProviderLine> =
        SettingsProjection.providerLines(settings).filter { it.group == group }
}
