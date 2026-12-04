package com.voca.speaker.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechSettingsTest {

    @Test
    fun `语音识别保存即生效、清除时回落到同组另一家已配置供应商`() {
        val first = AsrSettings().saved(AsrVendor.Qwen, " sk-qwen ")
        assertEquals(AsrVendor.Qwen, first.provider)
        assertEquals("sk-qwen", first.qwenApiKey)
        assertTrue(first.ready)

        val both = first.saved(AsrVendor.Doubao, "db-key")
        assertEquals(AsrVendor.Doubao, both.provider)
        assertEquals("sk-qwen", both.qwenApiKey)

        val afterClear = both.cleared(AsrVendor.Doubao)
        assertEquals(AsrVendor.Qwen, afterClear.provider)
        assertFalse(afterClear.ready(AsrVendor.Doubao))

        val none = afterClear.cleared(AsrVendor.Qwen)
        assertNull(none.provider)
        assertFalse(none.ready)
    }

    @Test
    fun `语音合成按供应商隔离凭据与音色并支持 Azure 双字段`() {
        val qwen = TtsSettings().apply(TtsVendor.Qwen, mapOf("key" to "sk-qwen"), "Serena")
        assertEquals(TtsVendor.Qwen, qwen.provider)
        assertEquals("Serena", qwen.voice)

        val azurePartial = qwen.apply(TtsVendor.Azure, mapOf("key" to "az-key", "region" to ""), "en-US-AvaMultilingualNeural")
        assertEquals("Azure 缺少区域时不能抢占生效位", TtsVendor.Qwen, azurePartial.provider)
        assertFalse(azurePartial.ready(TtsVendor.Azure))

        val azureReady = azurePartial.apply(
            TtsVendor.Azure,
            mapOf("key" to "az-key", "region" to "eastasia"),
            "en-US-AndrewMultilingualNeural",
        )
        assertEquals(TtsVendor.Azure, azureReady.provider)
        assertEquals("en-US-AndrewMultilingualNeural", azureReady.voice)
        assertEquals("Serena", azureReady.voiceOf(TtsVendor.Qwen))
    }

    @Test
    fun `音色目录每个合成供应商都有默认音色且支持中文展示名`() {
        for (vendor in TtsVendor.entries) {
            val voices = TtsVoiceCatalog.voices(vendor)
            assertTrue("${vendor.name} 音色清单不能为空", voices.isNotEmpty())
            assertTrue(TtsVoiceCatalog.isKnown(vendor, TtsVoiceCatalog.defaultId(vendor)))
        }
        assertEquals("vivi", TtsVoiceCatalog.displayName(TtsVendor.Doubao, "zh_female_vv_uranus_bigtts"))
        assertEquals("小何", TtsVoiceCatalog.displayName(TtsVendor.Doubao, "zh_female_xiaohe_uranus_bigtts"))
    }
}
