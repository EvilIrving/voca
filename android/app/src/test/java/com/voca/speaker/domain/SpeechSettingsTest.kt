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
        assertEquals("402000", TtsVoiceCatalog.defaultId(TtsVendor.Tencent))
        assertEquals("云晓芙", TtsVoiceCatalog.displayName(TtsVendor.Tencent, "402000"))
        assertEquals("智斌", TtsVoiceCatalog.displayName(TtsVendor.Tencent, "501000"))
        assertEquals("爱小溪", TtsVoiceCatalog.displayName(TtsVendor.Tencent, "601000"))
    }

    @Test
    fun `语音识别与合成的供应商顺序与默认模型均为最新核实版本`() {
        assertEquals(
            listOf(AsrVendor.Qwen, AsrVendor.Doubao, AsrVendor.Tencent, AsrVendor.Gemini, AsrVendor.OpenAi),
            AsrVendor.entries,
        )
        assertEquals("qwen3-asr-flash", AsrVendor.Qwen.defaultModel)
        assertEquals("volc.bigasr.auc_turbo", AsrVendor.Doubao.defaultModel)
        assertEquals("16k_zh_large", AsrVendor.Tencent.defaultModel)
        assertEquals("gemini-3.5-transcribe", AsrVendor.Gemini.defaultModel)
        assertEquals("gpt-4o-transcribe", AsrVendor.OpenAi.defaultModel)

        assertEquals(
            listOf(
                TtsVendor.Qwen,
                TtsVendor.Doubao,
                TtsVendor.Tencent,
                TtsVendor.Gemini,
                TtsVendor.OpenAi,
                TtsVendor.Azure,
            ),
            TtsVendor.entries,
        )
        assertEquals("qwen3-tts-flash-realtime", TtsVendor.Qwen.defaultModel)
        assertEquals("seed-tts-2.0", TtsVendor.Doubao.defaultModel)
        assertEquals("stream_wsv2", TtsVendor.Tencent.defaultModel)
        assertEquals("gemini-3.8-flash-tts", TtsVendor.Gemini.defaultModel)
        assertEquals("gpt-4o-mini-tts", TtsVendor.OpenAi.defaultModel)
    }

    @Test
    fun `腾讯云语音识别三字段齐备才就绪且支持读写与清除回落`() {
        val base = AsrSettings().saved(AsrVendor.Qwen, "sk-qwen")
        assertEquals(
            listOf(SpeechCredentialField.AppId, SpeechCredentialField.SecretId, SpeechCredentialField.SecretKey),
            AsrVendor.Tencent.fields,
        )

        val partial = base.apply(
            AsrVendor.Tencent,
            mapOf("appId" to "1300000001", "secretId" to "AKID-test", "secretKey" to " "),
        )
        assertFalse(partial.ready(AsrVendor.Tencent))
        assertEquals(AsrVendor.Qwen, partial.resolvedProvider)

        val ready = partial.apply(
            AsrVendor.Tencent,
            mapOf("appId" to " 1300000001 ", "secretId" to " AKID-test ", "secretKey" to " secret-key "),
        )
        assertTrue(ready.ready(AsrVendor.Tencent))
        assertEquals(AsrVendor.Tencent, ready.resolvedProvider)
        assertEquals(
            mapOf("appId" to "1300000001", "secretId" to "AKID-test", "secretKey" to "secret-key"),
            ready.fieldsOf(AsrVendor.Tencent),
        )

        val cleared = ready.cleared(AsrVendor.Tencent)
        assertFalse(cleared.ready(AsrVendor.Tencent))
        assertEquals(AsrVendor.Qwen, cleared.resolvedProvider)
        assertEquals("", cleared.tencentAppId)
        assertEquals("", cleared.tencentSecretId)
        assertEquals("", cleared.tencentSecretKey)
    }

    @Test
    fun `腾讯云语音合成三字段齐备才就绪并独立保存音色`() {
        val base = TtsSettings().apply(TtsVendor.Qwen, mapOf("key" to "sk-qwen"), "Cherry")
        assertEquals(
            listOf(SpeechCredentialField.AppId, SpeechCredentialField.SecretId, SpeechCredentialField.SecretKey),
            TtsVendor.Tencent.fields,
        )

        val partial = base.apply(
            TtsVendor.Tencent,
            mapOf("appId" to "1300000001", "secretId" to "", "secretKey" to "secret-key"),
            "501000",
        )
        assertFalse(partial.ready(TtsVendor.Tencent))
        assertEquals(TtsVendor.Qwen, partial.resolvedProvider)

        val ready = partial.apply(
            TtsVendor.Tencent,
            mapOf("appId" to " 1300000001 ", "secretId" to " AKID-tts ", "secretKey" to " sec-tts "),
            "501000",
        )
        assertTrue(ready.ready(TtsVendor.Tencent))
        assertEquals(TtsVendor.Tencent, ready.resolvedProvider)
        assertEquals("501000", ready.voice)
        assertEquals(
            mapOf("appId" to "1300000001", "secretId" to "AKID-tts", "secretKey" to "sec-tts"),
            ready.fieldsOf(TtsVendor.Tencent),
        )

        val cleared = ready.cleared(TtsVendor.Tencent)
        assertFalse(cleared.ready(TtsVendor.Tencent))
        assertEquals(TtsVendor.Qwen, cleared.resolvedProvider)
        assertEquals("Cherry", cleared.voice)
    }
}
