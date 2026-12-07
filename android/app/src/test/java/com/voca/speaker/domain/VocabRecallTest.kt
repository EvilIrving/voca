package com.voca.speaker.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语块回流挑选、主动/提示调用判定、屈折词边界匹配与两套运行时提示段的纯逻辑测试。
 */
class VocabRecallTest {

    private val day = 86_400_000L
    private val todayStart = 1_700_006_400_000L

    private fun card(
        word: String,
        repeats: Int = 1,
        lastSeenAt: Long = todayStart - day,
        mastery: VocabMastery = VocabMastery.New,
        meaning: String = "释义",
        register: String = "",
    ) = VocabCard(
        id = word,
        word = word,
        phonetic = "",
        meaning = meaning,
        example = "I used $word.",
        highlight = word,
        repeats = repeats,
        lastSeenAt = lastSeenAt,
        mastery = mastery,
        register = register,
    )

    @Test
    fun `自由对练静默挑选按掌握度与复现次数排序，跳过冷却期内的已掌握语块`() {
        val cards = listOf(
            card("today chunk", repeats = 1, lastSeenAt = todayStart + 1_000),
            card("mastered recent", repeats = 1, lastSeenAt = todayStart - day, mastery = VocabMastery.Mastered),
            card("mastered old", repeats = 1, lastSeenAt = todayStart - 4 * day, mastery = VocabMastery.Mastered),
            card("prompted chunk", repeats = 1, lastSeenAt = todayStart - 2 * day, mastery = VocabMastery.Prompted),
            card("new older", repeats = 1, lastSeenAt = todayStart - 3 * day, mastery = VocabMastery.New),
            card("new frequent", repeats = 3, lastSeenAt = todayStart - 5 * day, mastery = VocabMastery.New),
        )

        val picked = selectRecallChunks(cards, todayStart, limit = 3)
        assertEquals(listOf("new older", "new frequent", "prompted chunk"), picked.map { it.word })

        val wider = selectRecallChunks(cards, todayStart, limit = 10)
        assertEquals(
            listOf("new older", "new frequent", "prompted chunk", "mastered old"),
            wider.map { it.word },
        )
    }

    @Test
    fun `显式盲测优先挑待复习池，不足三条时从今天词条补齐`() {
        val cards = listOf(
            card("due one", repeats = 1, lastSeenAt = todayStart - day),
            card("today one", repeats = 1, lastSeenAt = todayStart + 1_000),
            card("today two", repeats = 2, lastSeenAt = todayStart + 2_000),
        )

        val picked = selectBlindTestChunks(cards, todayStart, limit = 3)
        assertEquals(listOf("due one", "today one", "today two"), picked.map { it.word })
    }

    @Test
    fun `词边界短语匹配兼容常见英语屈折与省略号，拒绝子串误伤`() {
        assertTrue(containsChunk("I've been snowed under with deadlines lately!", "snowed under"))
        assertTrue(containsChunk("Let's grab a quick bite — actually we grabbed a bite earlier.", "grab a bite"))
        assertTrue(containsChunk("We are wrapping up the release right now.", "wrap up"))
        assertTrue(containsChunk("She studied abroad for two years.", "study"))
        assertTrue(containsChunk("One of the main reasons is that it saves time.", "one of the main reasons is that..."))

        assertFalse("word 不能误命中 world", containsChunk("The world is big.", "word"))
        assertFalse("in 不能误命中 think", containsChunk("I think so.", "in"))
        assertFalse("词序不对不算命中", containsChunk("up wrap now", "wrap up"))
    }

    @Test
    fun `根据本场助手是否先说出目标语块区分主动调用与提示后调用`() {
        val targets = listOf(
            card("snowed under"),
            card("wrap up"),
            card("call it a day"),
        )
        val priorAssistant = listOf(
            "Busy week? How are you holding up with all those deadlines?",
            "You could also say wrap up when you finish a task.",
        )

        val recalled = detectRecalledChunks(
            userText = "Honestly I've been snowed under all week, so I'm wrapping up early.",
            targetChunks = targets,
            priorAssistantTurns = priorAssistant,
        )

        assertEquals(
            mapOf(
                "snowed under" to VocabMastery.Mastered,
                "wrap up" to VocabMastery.Prompted,
            ),
            recalled,
        )
    }

    @Test
    fun `运行时回收提示段区分自由对练与显式盲测模式`() {
        assertEquals("", recallPromptBlock(emptyList(), blindTest = false))
        val chunks = listOf(card("snowed under", meaning = "忙得不可开交", register = "口语"))

        val freeBlock = recallPromptBlock(chunks, blindTest = false)
        assertTrue(freeBlock.contains("snowed under（口语）：忙得不可开交"))
        assertTrue(freeBlock.contains("不要直接念清单"))

        val blindBlock = recallPromptBlock(chunks, blindTest = true)
        assertTrue(blindBlock.contains("语块盲测复习"))
        assertTrue(blindBlock.contains("不要提前念出"))
        assertTrue(blindBlock.contains("三阶递进提示"))
    }
}
