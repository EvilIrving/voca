package com.voca.speaker.domain

import com.voca.speaker.data.analysis.TextProviderCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 能力注册表完整性验证：四组枚举与文本目录全部有一一对应的规格项，上限与必填字段口径准确。
 */
class ProviderRegistryTest {

    @Test
    fun `语音识别注册表穷举全部枚举且音频上限为正`() {
        assertEquals(AsrVendor.entries, ProviderRegistry.allAsr.map { it.vendor })
        assertEquals(AsrVendor.entries.size, ProviderRegistry.allAsr.map { it.vendor }.toSet().size)

        for (vendor in AsrVendor.entries) {
            val spec = ProviderRegistry.asr(vendor)
            assertEquals(vendor, spec.vendor)
            assertEquals(vendor.label, spec.label)
            assertTrue("${vendor.name} 音频上限必须为正", spec.maxAudioSec > 0)
            assertEquals(vendor.fields.map { it.key }, spec.requiredFields)
            assertTrue("${vendor.name} 至少需要一项凭据字段", spec.requiredFields.isNotEmpty())
            assertSame(spec, ProviderRegistry.allAsr.first { it.vendor == vendor })
        }

        assertTrue(ProviderRegistry.asr(AsrVendor.Qwen).supportsOpus)
        assertTrue(ProviderRegistry.asr(AsrVendor.Doubao).supportsOpus)
        assertTrue(ProviderRegistry.asr(AsrVendor.Gemini).supportsOpus)
        assertFalse(ProviderRegistry.asr(AsrVendor.Tencent).supportsOpus)
        assertFalse(ProviderRegistry.asr(AsrVendor.OpenAi).supportsOpus)
    }

    @Test
    fun `语音合成注册表穷举全部枚举且统一 24kHz 下行采样率`() {
        assertEquals(TtsVendor.entries, ProviderRegistry.allTts.map { it.vendor })
        assertEquals(TtsVendor.entries.size, ProviderRegistry.allTts.map { it.vendor }.toSet().size)

        for (vendor in TtsVendor.entries) {
            val spec = ProviderRegistry.tts(vendor)
            assertEquals(vendor, spec.vendor)
            assertEquals(vendor.label, spec.label)
            assertEquals(24_000, spec.sampleRateHz)
            assertEquals(vendor.fields.map { it.key }, spec.requiredFields)
            assertTrue("${vendor.name} 至少需要一项凭据字段", spec.requiredFields.isNotEmpty())
            assertSame(spec, ProviderRegistry.allTts.first { it.vendor == vendor })
        }

        assertTrue(ProviderRegistry.tts(TtsVendor.Qwen).streaming)
        assertTrue(ProviderRegistry.tts(TtsVendor.Doubao).streaming)
        assertTrue(ProviderRegistry.tts(TtsVendor.Tencent).streaming)
        assertTrue(ProviderRegistry.tts(TtsVendor.OpenAi).streaming)
        assertFalse(ProviderRegistry.tts(TtsVendor.Gemini).streaming)
        assertFalse(ProviderRegistry.tts(TtsVendor.Azure).streaming)
    }

    @Test
    fun `发音评测注册表穷举全部枚举且生效供应商音频上限与能力口径一致`() {
        assertEquals(AssessorProvider.entries, ProviderRegistry.allAssessor.map { it.provider })
        assertEquals(AssessorProvider.entries.size, ProviderRegistry.allAssessor.map { it.provider }.toSet().size)

        val none = ProviderRegistry.assessor(AssessorProvider.None)
        assertEquals(0, none.maxAudioSec)
        assertFalse(none.requiresReferenceText)
        assertFalse(none.supportsIpa)
        assertTrue(none.requiredFields.isEmpty())

        for (provider in AssessorProvider.entries.filter { it != AssessorProvider.None }) {
            val spec = ProviderRegistry.assessor(provider)
            assertEquals(provider, spec.provider)
            assertEquals(provider.label, spec.label)
            assertTrue("${provider.name} 音频上限必须为正", spec.maxAudioSec > 0)
            assertEquals(provider.fields.map { it.key }, spec.requiredFields)
            assertTrue("${provider.name} 至少需要一项凭据字段", spec.requiredFields.isNotEmpty())
            assertSame(spec, ProviderRegistry.allAssessor.first { it.provider == provider })
        }

        val azure = ProviderRegistry.assessor(AssessorProvider.Azure)
        assertEquals(30, azure.maxAudioSec)
        assertFalse(azure.requiresReferenceText)
        assertTrue(azure.supportsIpa)

        val tencent = ProviderRegistry.assessor(AssessorProvider.Tencent)
        assertEquals(60, tencent.maxAudioSec)
        assertFalse(tencent.requiresReferenceText)
        assertTrue(tencent.supportsIpa)

        val xfyun = ProviderRegistry.assessor(AssessorProvider.Xfyun)
        assertEquals(300, xfyun.maxAudioSec)
        assertTrue(xfyun.requiresReferenceText)
        assertFalse(xfyun.supportsIpa)
    }

    @Test
    fun `文本供应商摘要目录与 TextProviderCatalog 一一对应`() {
        assertEquals(TextProviderCatalog.all.map { it.id }, ProviderRegistry.allText.map { it.id })
        for (provider in TextProviderCatalog.all) {
            val spec = ProviderRegistry.text(provider.id)
            assertNotNull("缺少文本供应商规格: ${provider.id}", spec)
            assertEquals(provider.label, spec!!.label)
            assertEquals(provider.jsonMode, spec.supportsJsonMode)
            assertEquals(provider.custom, spec.custom)
            assertTrue(spec.requiredFields.isNotEmpty())
        }
        assertNull(ProviderRegistry.text("nonexistent"))
    }
}
