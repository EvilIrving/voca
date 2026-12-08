package com.voca.speaker.domain

import com.voca.speaker.data.SeedContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 记忆的三条规矩：系统提示怎么拼、改写回来的东西收不收、一次改写该看哪几句话。
 * 记忆是内部机制，这里断言的是它的边界，不是它在界面上长什么样。
 */
class MemoryTest {

    private fun user(id: String, text: String) = Turn(id = id, speaker = Speaker.User, text = text)

    private fun echo(id: String, text: String) = Turn(id = id, speaker = Speaker.Echo, text = text)

    @Test
    fun `角色提示词在前，记忆在中，运行时语块回收与扩词提示接在末尾`() {
        val prompt = systemPromptOf(
            "你是陪练。",
            "他下周三要去面试。",
            "待回收语块：snowed under",
            "候选高频词：approach",
        )

        assertTrue("角色原样留在最前面", prompt.startsWith("你是陪练。"))
        assertTrue("记忆接着说", prompt.indexOf("他下周三要去面试。") > prompt.indexOf("你是陪练。"))
        assertTrue("记忆前面有一句交代", prompt.contains("当作你自己的记忆"))
        assertTrue("语块回收段在扩词段之前", prompt.indexOf("待回收语块：snowed under") < prompt.indexOf("候选高频词：approach"))
        assertTrue("扩词提示接在末尾", prompt.endsWith("候选高频词：approach"))
    }

    @Test
    fun `没有记忆就只剩角色提示词`() {
        assertEquals("你是陪练。", systemPromptOf("你是陪练。", ""))
        assertEquals("你是陪练。", systemPromptOf("你是陪练。", "   \n "))
        assertEquals("", systemPromptOf("", ""))
    }

    @Test
    fun `没有角色提示词时记忆照旧进系统提示`() {
        val prompt = systemPromptOf("", "他习惯先想十秒再开口。")

        assertTrue(prompt.contains("他习惯先想十秒再开口。"))
        assertFalse("空角色不留一段空行", prompt.startsWith("\n"))
    }

    @Test
    fun `空文本与没变的那份都不收`() {
        assertNull("改写失败就当这一轮没记住新东西", admitMemory("他叫李明。", null))
        assertNull(admitMemory("他叫李明。", "  "))
        assertNull("一字不差的不必写一遍", admitMemory("他叫李明。", "他叫李明。"))
    }

    @Test
    fun `收下来的记忆去掉首尾空白`() {
        assertEquals("他叫李明，准备雅思。", admitMemory("他叫李明。", "  他叫李明，准备雅思。\n"))
    }

    @Test
    fun `抄了原文的长文本整份退回`() {
        val copied = "他叫李明。".repeat(MemoryMaxChars)
        assertNull("超过上限说明它在抄对话", admitMemory("他叫李明。", copied))
        assertEquals("正好到上限还收", "字".repeat(MemoryMaxChars), admitMemory("他叫李明。", "字".repeat(MemoryMaxChars)))
    }

    @Test
    fun `每日材料按预算保留最新对话并跳过空白轮`() {
        val turns = listOf(
            echo("e0", "   "),
            user("u1", "First sentence."),
            echo("e1", "Second sentence."),
            user("u2", "Latest sentence."),
        )

        assertEquals(
            "学生：First sentence.\n助教：Second sentence.\n学生：Latest sentence.",
            dailyMemoryMaterial(turns),
        )
        assertEquals(
            "学生：Latest sentence.",
            dailyMemoryMaterial(turns, budget = 20),
        )
        assertNull(dailyMemoryMaterial(emptyList()))
        assertNull(dailyMemoryMaterial(listOf(echo("e0", "  "))))
        assertNull(dailyMemoryMaterial(emptyList(), lexiconSummary = "本机词库统计：不应单独触发"))
        assertEquals(
            "本机词库统计：处于 A2\n学生：First sentence.\n助教：Second sentence.\n学生：Latest sentence.",
            dailyMemoryMaterial(turns, lexiconSummary = "本机词库统计：处于 A2"),
        )
    }

    @Test
    fun `每日材料附带用户轮次的语法评测与地道改写，原句一致时不重复拼接改写`() {
        val wrong = Turn(
            id = "u1",
            speaker = Speaker.User,
            text = "Yesterday I go to the gym.",
            review = Review(
                original = "Yesterday I go to the gym.",
                grammar = GrammarReview(72, "yesterday 表示过去时间，动词 go 需要改成过去式 went。"),
                pronunciation = null,
                rewrites = listOf(
                    Rewrite(Register.Idiomatic, "I went to the gym yesterday.", "我昨天去了健身房。"),
                    Rewrite(Register.Advanced, "I hit the gym yesterday.", "我昨天去锻炼了。"),
                ),
            ),
        )
        val same = Turn(
            id = "u2",
            speaker = Speaker.User,
            text = "I went to the gym yesterday.",
            review = Review(
                original = "I went to the gym yesterday.",
                grammar = GrammarReview(95, "时态和词序都很自然。"),
                pronunciation = null,
                rewrites = listOf(
                    Rewrite(Register.Idiomatic, "I went to the gym yesterday.", "我昨天去了健身房。"),
                ),
            ),
        )

        val material = dailyMemoryMaterial(listOf(wrong, echo("e1", "Nice!"), same))

        assertEquals(
            "学生：Yesterday I go to the gym.（语法72分：yesterday 表示过去时间，动词 go 需要改成过去式 went。；地道说法：I went to the gym yesterday.）\n" +
                "助教：Nice!\n" +
                "学生：I went to the gym yesterday.（语法95分：时态和词序都很自然。）",
            material,
        )
    }

    @Test
    fun `每日材料同时纳入声学发音分与最多两条易错音素`() {
        val turn = Turn(
            id = "u3",
            speaker = Speaker.User,
            text = "I think the world is changing.",
            review = Review(
                original = "I think the world is changing.",
                grammar = GrammarReview(92, "语法准确。"),
                pronunciation = PronunciationReview(
                    score = 74,
                    note = "准确度 75 · 流利度 73",
                    phonemes = listOf(
                        PhonemeIssue("think", "/θɪŋk/", "咬舌音偏 s"),
                        PhonemeIssue("world", "/wɜːrld/", "卷舌与尾音 l 丢失"),
                        PhonemeIssue("changing", "/ˈtʃeɪndʒɪŋ/", "重音偏后"),
                    ),
                ),
                rewrites = emptyList(),
            ),
        )

        val line = dailyMemoryMaterial(listOf(turn))

        assertEquals(
            "学生：I think the world is changing.（语法92分：语法准确。；发音74分，易错音素：think /θɪŋk/、world /wɜːrld/）",
            line,
        )
    }

    @Test
    fun `跨天准入严格对比本地零点`() {
        val today = 1_700_000_000_000L
        assertTrue(shouldRefreshDailyMemory(today - 1L, today))
        assertFalse(shouldRefreshDailyMemory(today, today))
        assertFalse(shouldRefreshDailyMemory(today + 1_000L, today))
    }

    @Test
    fun `默认记忆是叙述，不是带标记的待办`() {
        val seed = SeedContent.DefaultMemory

        assertTrue("默认记忆是这一场的起点，不能空", seed.isNotBlank())
        assertTrue("整段在一行的长度里", seed.length <= MemoryMaxChars)
        listOf("TODO", "- ", "【", "<!--", "时间戳：", "（待补）").forEach {
            assertFalse("默认记忆里不该出现 $it", seed.contains(it))
        }
    }
}
