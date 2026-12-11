package com.voca.speaker.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PauseAnalysisTest {
    private fun timed(vararg spans: Triple<String, Int, Int>) =
        spans.map { (word, start, end) -> WordScore(word, 90, start, end) }

    @Test
    fun `没有时间的词不出报告`() {
        assertNull(analyzePauses(listOf(WordScore("a", 90), WordScore("b", 90))))
    }

    @Test
    fun `词太少不出报告`() {
        assertNull(analyzePauses(timed(Triple("hi", 0, 300), Triple("there", 400, 700))))
    }

    @Test
    fun `停在连接词前算构思，停在冠词后算找词，短于阈值不计`() {
        val report = analyzePauses(
            timed(
                Triple("i", 0, 200),
                Triple("like", 250, 500),
                Triple("travelling", 520, 1100),
                Triple("because", 2100, 2500),
                Triple("it", 2550, 2700),
                Triple("is", 2750, 2900),
                Triple("the", 2950, 3100),
                Triple("best", 4300, 4700),
            ),
        )!!

        assertEquals(2, report.pauses.size)
        assertEquals(PauseKind.Planning, report.pauses[0].kind)
        assertEquals(1000, report.pauses[0].lengthMs)
        assertEquals(PauseKind.WordSearch, report.pauses[1].kind)
        assertEquals(1200, report.pauses[1].lengthMs)
        assertEquals(1200, report.longestPauseMs)
        assertEquals(1, report.planning)
        assertEquals(1, report.wordSearch)
    }

    @Test
    fun `语速按词数除以首尾跨度`() {
        val words = (0 until 10).map { WordScore("w$it", 90, it * 600, it * 600 + 500) }

        val report = analyzePauses(words)!!

        assertEquals(10 * 60_000 / 5_900, report.wordsPerMinute)
        assertEquals(0, report.pauses.size)
    }
}
