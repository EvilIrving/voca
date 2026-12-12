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
        assertEquals(5, geminiMenu.options.size)
        assertEquals("女声 · 轻快随性，多语种", geminiMenu.options.first { it.id == "Aoede" }.note)
        assertEquals("Aoede", geminiMenu.selected)

        val qwenMenu = voiceMenu(TtsVendor.Qwen, "longanhuan_v3.1")
        assertEquals(
            listOf("longanhuan_v3.1", "longanlingxin_v3.1", "xunanchuan_v3.1", "longanfengyue_v3.1", "andi_v3.1"),
            qwenMenu.options.map { it.id },
        )
        assertEquals(listOf("龙安欢", "龙安灵心", "许南川", "龙安风悦", "安迪"), qwenMenu.options.map { it.label })
        assertTrue(qwenMenu.options.all { !it.note.isNullOrBlank() })

        assertEquals(
            "https://voca.onecat.work/voices/azure/en-US-Ava_DragonHDLatestNeural.mp3",
            TtsVoiceCatalog.previewUrl(TtsVendor.Azure, "en-US-Ava:DragonHDLatestNeural"),
        )
    }

    @Test
    fun `豆包下拉展示短名，底层 speaker id 不上屏`() {
        val menu = voiceMenu(TtsVendor.Doubao, "multi_female_xiaohe_taiwan_v3_uranus_bigtts")
        assertEquals(listOf("Lisa", "Tim", "Stokie", "Tina", "小何", "云舟"), menu.options.map { it.label })
        assertTrue(menu.options.none { it.label.contains("bigtts") || it.label.contains("_") })
        assertEquals("小何", voiceName(TtsVendor.Doubao, "multi_female_xiaohe_taiwan_v3_uranus_bigtts"))
    }

    @Test
    fun `腾讯云语音合成目录仅展示超自然大模型 2_0 音色名，底层编号不上屏`() {
        val menu = voiceMenu(TtsVendor.Tencent, "402000")
        assertEquals(listOf("云晓芙", "云小团", "云大围", "YunMia", "YunLeo"), menu.options.map { it.label })
        assertEquals("云晓芙", voiceName(TtsVendor.Tencent, "402000"))
    }

    @Test
    fun `目录外旧音色自动拉回默认`() {
        val stale = TtsSettings(voices = mapOf(TtsVendor.Gemini to "en-us-arlo"))
        assertEquals(TtsVoiceCatalog.defaultId(TtsVendor.Gemini), currentVoice(stale, TtsVendor.Gemini))
    }
}
