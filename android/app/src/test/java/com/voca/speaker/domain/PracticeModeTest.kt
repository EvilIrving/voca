package com.voca.speaker.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PracticeModeTest {

    @Test
    fun `wire 往返解析全部六种模式，未知值回退自由对练`() {
        PracticeMode.entries.forEach { mode ->
            assertEquals(mode, PracticeMode.of(mode.wire))
        }
        assertEquals(PracticeMode.Free, PracticeMode.of(null))
        assertEquals(PracticeMode.Free, PracticeMode.of(""))
        assertEquals(PracticeMode.Free, PracticeMode.of("unknown_mode"))
    }

    @Test
    fun `自由对练与诊断提炼由用户先开口，其余专项模式返回开场触发提示`() {
        assertNull(modeOpeningPrompt(PracticeMode.Free))
        assertNull(modeOpeningPrompt(PracticeMode.Diagnostic))

        val sample = listOf(
            VocabCard(
                id = "1",
                word = "snowed under",
                phonetic = "/snoʊd ˈʌn.dɚ/",
                meaning = "忙到喘不过气",
                example = "I've been snowed under with work lately.",
                highlight = "snowed under",
                repeats = 1,
            ),
        )
        assertNotNull(modeOpeningPrompt(PracticeMode.ChunkDrill, sample))
        assertEquals(BlindTestOpeningPrompt, modeOpeningPrompt(PracticeMode.BlindRecall, sample))
        assertNotNull(modeOpeningPrompt(PracticeMode.Ielts))
        assertNotNull(modeOpeningPrompt(PracticeMode.ScriptPause, scriptText = "I've been snowed under lately."))
    }

    @Test
    fun `专项模式运行时提示段带入目标语块与台词材料`() {
        assertEquals("", modePromptBlock(PracticeMode.Free))
        val chunk = VocabCard(
            id = "c1",
            word = "get a chance to",
            phonetic = "",
            meaning = "找到机会做某事",
            example = "Did you get a chance to call him?",
            highlight = "get a chance to",
            repeats = 1,
        )
        assertTrue(modePromptBlock(PracticeMode.ChunkDrill, listOf(chunk)).contains("get a chance to"))
        assertTrue(modePromptBlock(PracticeMode.ScriptPause, scriptText = "Don't take it for granted.").contains("Don't take it for granted."))
        assertTrue(modePromptBlock(PracticeMode.Ielts).contains("Part 1"))
        assertTrue(modePromptBlock(PracticeMode.Diagnostic).contains("诊断"))
    }
}
