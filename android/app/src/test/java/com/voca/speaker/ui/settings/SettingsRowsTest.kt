package com.voca.speaker.ui.settings

import com.voca.speaker.data.analysis.TextModel
import com.voca.speaker.data.analysis.TextProviderCatalog
import com.voca.speaker.domain.AnalysisCredentials
import com.voca.speaker.domain.AnalysisSettings
import com.voca.speaker.domain.AppSettings
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import com.voca.speaker.domain.AssessorProvider
import com.voca.speaker.domain.AssessorSettings
import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVendor
import com.voca.speaker.domain.TtsVoiceCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页四组行为：存一家切到那家，清一家落到同组另一个已配好的家，都不剩就空着；同组凭据与音色互不覆盖。
 */
class SettingsRowsTest {

    @Test
    fun `语音合成存一家切过去，别家凭据与音色原样留着`() {
        val withQwen = AppSettings().let {
            it.copy(tts = it.tts.apply(TtsVendor.Qwen, mapOf("key" to " sk-qwen "), "longanlingxin_v3.1"))
        }
        assertEquals(TtsVendor.Qwen, withQwen.tts.provider)
        assertEquals("sk-qwen", withQwen.tts.qwenApiKey)
        assertEquals("longanlingxin_v3.1", withQwen.tts.voice)

        val withDoubao = withQwen.let {
            it.copy(tts = it.tts.apply(TtsVendor.Doubao, mapOf("key" to "db-key"), "multi_female_xiaohe_taiwan_v3_uranus_bigtts"))
        }
        assertEquals(TtsVendor.Doubao, withDoubao.tts.provider)
        assertEquals("sk-qwen", withDoubao.tts.qwenApiKey)
        assertEquals("multi_female_xiaohe_taiwan_v3_uranus_bigtts", withDoubao.tts.voice)

        val back = withDoubao.let { it.copy(tts = it.tts.select(TtsVendor.Qwen)) }
        assertEquals("longanlingxin_v3.1", back.tts.voice)
    }

    @Test
    fun `语音识别空着保存不切过去，清除生效家回落同组下一家`() {
        val asr = AsrSettings(qwenApiKey = "sk-qwen", doubaoApiKey = "db-key").select(AsrVendor.Doubao)
        val blank = asr.saved(AsrVendor.OpenAi, "  ")
        assertEquals(AsrVendor.Doubao, blank.provider)
        assertFalse(blank.ready(AsrVendor.OpenAi))

        val cleared = blank.cleared(AsrVendor.Doubao)
        assertEquals(AsrVendor.Qwen, cleared.provider)
        assertEquals("", cleared.doubaoApiKey)

        val empty = cleared.cleared(AsrVendor.Qwen)
        assertNull(empty.provider)
        assertFalse(empty.ready)
    }

    @Test
    fun `语音合成清掉生效家落到同组另一家且音色不丢`() {
        val tts = TtsSettings(geminiKey = "AIza", doubaoApiKey = "key")
            .withVoice(TtsVendor.Gemini, "Puck")
            .select(TtsVendor.Doubao)

        val cleared = tts.cleared(TtsVendor.Doubao)
        assertEquals("", cleared.doubaoApiKey)
        assertEquals(TtsVendor.Gemini, cleared.provider)
        assertEquals("Puck", cleared.voice)
        assertTrue(TtsVoiceCatalog.isKnown(TtsVendor.Gemini, cleared.voice))
    }

    @Test
    fun `对话与分析存一家切过去，配第二家不动第一家`() {
        val deepseek = TextProviderCatalog.deepseek.copy(models = listOf(TextModel("deepseek-chat")))
        val gemini = TextProviderCatalog.of(TextProviderCatalog.GeminiId)!!.copy(
            models = listOf(TextModel("gemini-flash-latest")),
        )
        val first = AppSettings().withAnalysisCredentials(
            provider = deepseek,
            apiKey = "sk-deep",
            model = "deepseek-chat",
            endpoint = "",
            authKind = null,
            authName = "",
            authPrefix = "",
        )
        val both = first.withAnalysisCredentials(
            provider = gemini,
            apiKey = "AIza-gem",
            model = "gemini-flash-latest",
            endpoint = "",
            authKind = null,
            authName = "",
            authPrefix = "",
        )

        assertEquals("gemini", both.analysis.provider)
        assertEquals("sk-deep", both.analysis.of("deepseek").apiKey)
        assertEquals("deepseek-chat", both.analysis.of("deepseek").model)
        assertEquals("AIza-gem", both.analysis.of(TextProviderCatalog.GeminiId).apiKey)
    }

    @Test
    fun `对话与分析清掉生效那家落到另一家，清单外模型不写回`() {
        val both = AnalysisSettings(
            provider = "deepseek",
            saved = mapOf(
                "deepseek" to AnalysisCredentials(apiKey = "sk-deep", model = "deepseek-chat"),
                "kimi" to AnalysisCredentials(apiKey = "sk-kimi", model = "kimi-k2"),
            ),
        )

        val oneLeft = both.cleared("deepseek")
        assertEquals("kimi", oneLeft.provider)
        val noneLeft = oneLeft.cleared("kimi")
        assertEquals("", noneLeft.provider)

        val provider = TextProviderCatalog.deepseek.copy(models = listOf(TextModel("deepseek-chat")))
        assertNull(AppSettings(analysis = both).withAnalysisModel(provider, ""))
        assertNull(AppSettings(analysis = both).withAnalysisModel(provider, "deepseek-v9"))
    }

    @Test
    fun `评测两家都齐备时由显式选择说了算`() {
        val azure = AssessorSettings().withAzure("key", "eastasia")
        assertEquals(AssessorProvider.Azure, azure.resolvedProvider)

        val both = azure.withXfyun("app", "key", "secret")
        assertEquals(AssessorProvider.Xfyun, both.resolvedProvider)

        val backToAzure = both.select(AssessorProvider.Azure)
        assertEquals(AssessorProvider.Azure, backToAzure.resolvedProvider)
        assertEquals("app", backToAzure.xfyunAppId)

        val cleared = backToAzure.cleared(AssessorProvider.Azure)
        assertEquals(AssessorProvider.Xfyun, cleared.resolvedProvider)
    }
}
