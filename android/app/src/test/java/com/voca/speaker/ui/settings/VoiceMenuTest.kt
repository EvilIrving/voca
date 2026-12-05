package com.voca.speaker.ui.settings

import com.voca.speaker.domain.TtsSettings
import com.voca.speaker.domain.TtsVendor
import com.voca.speaker.domain.TtsVoiceCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语音合成音色下拉：候选来自各家核实过的静态目录，豆包与 Azure 展示易读短名，接口 id 不上屏。
 */
class VoiceMenuTest {

    @Test
    fun `各合成供应商候选与目录一一对应且带风格词`() {
        val geminiMenu = voiceMenu(TtsVendor.Gemini, "Aoede")
        assertEquals(30, geminiMenu.options.size)
        assertEquals("轻快", geminiMenu.options.first { it.id == "Aoede" }.note)
        assertEquals("Aoede", geminiMenu.selected)

        val qwenMenu = voiceMenu(TtsVendor.Qwen, "Cherry")
        assertEquals(listOf("Cherry", "Serena", "Ethan", "Chelsie"), qwenMenu.options.map { it.id })
        assertTrue(qwenMenu.options.all { !it.note.isNullOrBlank() })
    }

    @Test
    fun `豆包下拉展示中文名，底层 speaker id 不上屏`() {
        val menu = voiceMenu(TtsVendor.Doubao, "zh_female_xiaohe_uranus_bigtts")
        assertEquals(listOf("vivi", "小何", "云舟", "Tim"), menu.options.map { it.label })
        assertTrue(menu.options.none { it.label.contains("bigtts") || it.label.contains("_") })
        assertEquals("小何", voiceName(TtsVendor.Doubao, "zh_female_xiaohe_uranus_bigtts"))
    }

    @Test
    fun `腾讯云语音合成目录展示大模型音色中文名，底层编号不上屏`() {
        val menu = voiceMenu(TtsVendor.Tencent, "402000")
        assertEquals(listOf("云晓芙", "云小团", "云大围", "智小柔", "智小敏", "智斌", "爱小溪"), menu.options.map { it.label })
        assertEquals("云晓芙", voiceName(TtsVendor.Tencent, "402000"))
    }

    @Test
    fun `目录外旧音色自动拉回默认`() {
        val stale = TtsSettings(voices = mapOf(TtsVendor.Gemini to "en-us-arlo"))
        assertEquals(TtsVoiceCatalog.defaultId(TtsVendor.Gemini), currentVoice(stale, TtsVendor.Gemini))
    }
}
