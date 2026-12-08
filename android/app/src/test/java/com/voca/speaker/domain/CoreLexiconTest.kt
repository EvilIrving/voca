package com.voca.speaker.domain

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 端侧离线核心词库引擎测试：验证打包词表解析、形态归一化与美英拼写回退、
 * 主动口语水平画像、i+1 扩词挑选与学术意图触发，以及分析生词排序。
 */
class CoreLexiconTest {

    private fun loadBundledLexicon(): CoreLexicon {
        val candidates = listOf(
            File("src/main/assets/$CoreLexiconAssetName"),
            File("app/src/main/assets/$CoreLexiconAssetName"),
        )
        val asset = candidates.firstOrNull { it.isFile }
            ?: error("找不到打包词库文件 $CoreLexiconAssetName，当前目录=${File(".").absolutePath}")
        return CoreLexicon.parse(asset.readText())
    }

    @Test
    fun `打包词库完整载入牛津 3000、朗文 3000 与 AWL 570 词族并支持美英拼写与屈折匹配`() {
        val lexicon = loadBundledLexicon()

        assertEquals(3743, lexicon.entries.size)
        assertEquals(2974, lexicon.entries.count { it.cefr != null })
        assertEquals(2631, lexicon.entries.count { it.isSpoken })
        assertEquals(529, lexicon.entries.count { it.isWrittenOnly })
        assertEquals(570, lexicon.entries.count { it.isAcademic })

        assertEquals("analyse", lexicon.lookup("analyzed")?.word)
        assertEquals("analyse", lexicon.awlFamilyOf("analytical"))
        assertEquals("analyse", lexicon.awlFamilyOf("analysis"))
        assertEquals("go", lexicon.lookup("went")?.word)
        assertEquals("study", lexicon.lookup("studied")?.word)
        assertEquals("colour", lexicon.lookup("color")?.word)
        assertEquals("so-called", lexicon.lookup("so-called")?.word)
        assertEquals("o'clock", lexicon.lookup("o'clock")?.word)
        assertTrue(lexicon.lookup("absorb")?.isWrittenOnly == true)
    }

    @Test
    fun `样本不足不输出画像，增量 extend 与全量 diagnose 结果一致`() {
        val lexicon = loadBundledLexicon()

        val sparse = lexicon.diagnose(listOf("Hi, I am fine today."))
        assertFalse(sparse.enoughData)
        assertNull(lexiconProfileSummary(sparse))

        val turns = listOf(
            "Yesterday I went to the office early because we had a big meeting about our budget.",
            "My manager asked us to analyze the customer feedback and organize a simple plan.",
            "Honestly I didn't sleep well, so I bought a coffee and tried to focus on the main problem.",
            "After work I walked home, cooked dinner, and watched a short movie with my friends.",
        )
        val full = lexicon.diagnose(turns)
        val incremental = turns.fold(LexiconProfile.Empty) { acc, line -> lexicon.extend(acc, line) }

        assertTrue(full.enoughData)
        assertEquals(full, incremental)
        assertTrue("美式拼写 analyze 命中 AWL 词族 analyse", "analyse" in full.activeAwlFamilies)
        assertTrue("不规则动词 went 归入 go", "go" in full.activeWords)
        assertTrue("缩略式 didn't 归入 do", "do" in full.activeWords)
        val summary = lexiconProfileSummary(full)
        assertNotNull(summary)
        assertTrue(summary!!.contains("本机词库统计"))
        assertTrue(summary.contains(full.currentLevel.label))
    }

    @Test
    fun `口语自然分布下正确区分 A1、A2、B1 与 B2 主动词汇水平`() {
        val lexicon = loadBundledLexicon()
        val a1 = lexicon.entries.filter { it.cefr == CefrLevel.A1 && it.isSpoken }.map { it.word }
        val a2 = lexicon.entries.filter { it.cefr == CefrLevel.A2 && it.isSpoken }.map { it.word }
        val b1 = lexicon.entries.filter { it.cefr == CefrLevel.B1 && it.isSpoken }.map { it.word }
        val b2 = lexicon.entries.filter { it.cefr == CefrLevel.B2 && it.isSpoken }.map { it.word }

        val pA1 = lexicon.diagnose(listOf((a1.take(44) + a2.take(5) + b1.take(1)).joinToString(" ")))
        assertEquals(CefrLevel.A1, pA1.currentLevel)

        val pA2 = lexicon.diagnose(listOf((a1.take(160) + a2.take(35) + b1.take(12) + b2.take(3)).joinToString(" ")))
        assertEquals(CefrLevel.A2, pA2.currentLevel)
        assertEquals(CefrLevel.B1, pA2.nextTargetLevel)

        val pB1 = lexicon.diagnose(listOf((a1.take(200) + a2.take(60) + b1.take(30) + b2.take(10)).joinToString(" ")))
        assertEquals(CefrLevel.B1, pB1.currentLevel)
        assertEquals(CefrLevel.B2, pB1.nextTargetLevel)

        val pB2 = lexicon.diagnose(listOf((a1.take(260) + a2.take(100) + b1.take(60) + b2.take(32)).joinToString(" ")))
        assertEquals(CefrLevel.B2, pB2.currentLevel)
        assertEquals(3, pB2.nextSpokenBand)
    }

    @Test
    fun `自由对练扩词排除已说词、生词本、助手近句、虚词与纯书面词，并按种子稳定轮换`() {
        val lexicon = loadBundledLexicon()
        val profile = lexicon.diagnose(
            listOf(
                "I want to improve my daily English conversation with practical examples at work and home. " +
                    "Every morning I read short articles, listen to podcasts, and talk about technology, travel, " +
                    "health, family, weather, music, food, and weekend schedules.",
            ),
        )
        val saved = listOf(
            VocabCard("1", "approach", "", "方法", "Take a new approach.", "approach", 1),
            VocabCard("2", "handle pressure", "", "抗压", "She handles pressure well.", "handles pressure", 1),
        )
        val assistant = listOf("Let's figure out a comfortable schedule and discuss your routine.")

        val pickedA = lexicon.selectExpansionWords(
            profile = profile,
            savedVocab = saved,
            recentAssistantTurns = assistant,
            academicIntent = false,
            limit = 3,
            seed = 100L,
        )
        val pickedSameSeed = lexicon.selectExpansionWords(
            profile = profile,
            savedVocab = saved,
            recentAssistantTurns = assistant,
            academicIntent = false,
            limit = 3,
            seed = 100L,
        )
        val pickedOtherSeed = lexicon.selectExpansionWords(
            profile = profile,
            savedVocab = saved,
            recentAssistantTurns = assistant,
            academicIntent = false,
            limit = 3,
            seed = 101L,
        )

        assertEquals(3, pickedA.size)
        assertEquals(pickedA, pickedSameSeed)
        assertNotEquals(pickedA.map { it.word }, pickedOtherSeed.map { it.word })
        for (entry in pickedA) {
            assertTrue("日常模式只挑朗文口语词: ${entry.word}", entry.isSpoken)
            assertFalse("不挑纯书面词: ${entry.word}", entry.isWrittenOnly)
            assertFalse("不挑用户已主动说出的词: ${entry.word}", entry.word in profile.activeWords)
            assertFalse("不挑生词本已有词: ${entry.word}", entry.word == "approach" || entry.word == "handle")
            assertFalse("不挑助手刚用过的词: ${entry.word}", entry.word == "figure" || entry.word == "discuss")
        }
    }

    @Test
    fun `提示词或记忆命中雅思或学术意图时自动纳入 AWL 学术词族并生成紧凑扩词提示`() {
        val lexicon = loadBundledLexicon()
        assertTrue(hasAcademicIntent("帮我练习雅思口语 Part 3", ""))
        assertTrue(hasAcademicIntent("普通陪练", "下个月考 TOEFL，准备申请留学"))
        assertFalse(hasAcademicIntent("日常聊生活和旅游", "喜欢打羽毛球"))

        val picked = lexicon.selectExpansionWords(
            profile = LexiconProfile.Empty,
            savedVocab = emptyList(),
            recentAssistantTurns = emptyList(),
            academicIntent = true,
            limit = 3,
            seed = 42L,
        )

        assertEquals(3, picked.size)
        assertTrue("学术模式下至少包含一条未激活 AWL 词族", picked.any { it.isAcademic })
        assertTrue("其余候选仍保持朗文口语频段", picked.count { it.isSpoken } >= 2)

        val block = expansionPromptBlock(picked, LexiconProfile.Empty, academicIntent = true)
        assertTrue(block.isNotBlank())
        assertTrue("运行时扩词提示控制在紧凑体积内，避免膨胀 token", block.length < 240)
        assertTrue(block.contains("不要孤立报单词"))
        assertTrue(block.contains(picked.first().word))
    }

    @Test
    fun `异步分析生词排序将口语语块与高频口语词置于纯书面词之前，学术模式提升 AWL 权重`() {
        val lexicon = loadBundledLexicon()
        val writtenOnly = VocabCard("1", "absorb", "", "吸收", "Plants absorb water.", "absorb", 1)
        val spokenChunk = VocabCard("2", "handle it", "", "处理", "I can handle it.", "handle it", 1)
        val academicOnly = VocabCard("3", "hypothesis", "", "假设", "Test the hypothesis.", "hypothesis", 1)

        val dailyRanked = lexicon.rankAnalysisVocab(listOf(writtenOnly, spokenChunk), academicIntent = false)
        assertEquals(listOf("handle it", "absorb"), dailyRanked.map { it.word })

        val academicRanked = lexicon.rankAnalysisVocab(listOf(writtenOnly, academicOnly), academicIntent = true)
        assertEquals(listOf("hypothesis", "absorb"), academicRanked.map { it.word })
    }
}
