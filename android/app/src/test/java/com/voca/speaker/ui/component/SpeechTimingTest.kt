package com.voca.speaker.ui.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语音朗读时间映射：流式音频期间不会因已入队音频过短而把高亮提前拉到末尾，
 * 完整重播时游标严格对齐实测音频时长，标点停顿与中英双语权重符合真实语速。
 */
class SpeechTimingTest {

    @Test
    fun `流式语音刚到两秒时三句长文游标停留在第一句内`() {
        val sentence1 = "Good morning, it is great to hear your voice again today."
        val sentence2 = "Let us start with a quick warm-up about your recent trip."
        val sentence3 = "Whenever you feel ready, tell me what surprised you most there."
        val text = "$sentence1 $sentence2 $sentence3"
        assertTrue("测试文本长度应接近 180 字，实际=${text.length}", text.length in 170..195)

        val cumulative = SpeechTiming.cumulativeWeights(text)
        val cursor = SpeechTiming.cursorFor(
            cumulative = cumulative,
            playedMs = 1_600L,
            enqueuedMs = 2_000L,
            audioStreaming = true,
        )

        val ratio = cursor / text.length
        assertTrue("游标应留在第一句内（< 35%），实际 cursor=$cursor, ratio=$ratio", ratio < 0.35f)
        assertTrue("游标应未跨过第一句句末", cursor < sentence1.length.toFloat())
        assertTrue("已播 1.6 秒后游标应明显前进", cursor > 10f)
    }

    @Test
    fun `流式语音实测入队时长超出估算时以实测时长兜底`() {
        val text = "Hello world."
        val cumulative = SpeechTiming.cumulativeWeights(text)
        val cursor = SpeechTiming.cursorFor(
            cumulative = cumulative,
            playedMs = 2_000L,
            enqueuedMs = 4_000L,
            audioStreaming = true,
        )
        assertTrue("慢速朗读未播完时游标不应提前到末尾: $cursor", cursor < text.length.toFloat())
        assertTrue("已播一半时游标应处于中段: $cursor", cursor in 4f..10f)
    }

    @Test
    fun `完整音频重播从零平滑单调推进到句末`() {
        val text = "That sounds like a wonderful plan! Let us practice the key phrases together."
        val cumulative = SpeechTiming.cumulativeWeights(text)
        val totalMs = 10_000L

        assertEquals(0f, SpeechTiming.cursorFor(cumulative, 0L, totalMs, audioStreaming = false), 0.0001f)

        var previous = 0f
        for (playedMs in 500L..9_500L step 500L) {
            val current = SpeechTiming.cursorFor(cumulative, playedMs, totalMs, audioStreaming = false)
            assertTrue("playedMs=$playedMs 应严格单调前进: prev=$previous, cur=$current", current > previous)
            assertTrue("播完前不应越过正文长度", current < text.length.toFloat())
            previous = current
        }

        assertEquals(
            text.length.toFloat(),
            SpeechTiming.cursorFor(cumulative, totalMs, totalMs, audioStreaming = false),
            0.0001f,
        )
        assertEquals(
            text.length.toFloat(),
            SpeechTiming.cursorFor(cumulative, totalMs + 1_500L, totalMs, audioStreaming = false),
            0.0001f,
        )
    }

    @Test
    fun `句末标点停顿使游标在句界处明显放缓`() {
        val text = "abcdefghij. klmnopqrst"
        val cumulative = SpeechTiming.cumulativeWeights(text)
        val totalWeight = cumulative.last()
        val totalMs = 10_000L

        // 分别取「纯字母中段」与「句号停顿区间」同样 500ms 窗口内游标前进的字符数。
        val letterStartMs = (cumulative[2] / totalWeight * totalMs).toLong()
        val letterAdvance = SpeechTiming.cursorFor(cumulative, letterStartMs + 500L, totalMs, false) -
            SpeechTiming.cursorFor(cumulative, letterStartMs, totalMs, false)

        val periodStartMs = (cumulative[10] / totalWeight * totalMs).toLong()
        val periodAdvance = SpeechTiming.cursorFor(cumulative, periodStartMs + 500L, totalMs, false) -
            SpeechTiming.cursorFor(cumulative, periodStartMs, totalMs, false)

        assertTrue(
            "句末标点处字符推进应明显慢于纯字母段: period=$periodAdvance, letter=$letterAdvance",
            periodAdvance < letterAdvance * 0.4f,
        )
    }

    @Test
    fun `中英双语权重与各类标点符合校准值`() {
        val chinese = "你好世界"
        val english = "word"
        val cnWeights = SpeechTiming.cumulativeWeights(chinese)
        val enWeights = SpeechTiming.cumulativeWeights(english)

        assertEquals(4 * 3.6f, cnWeights.last(), 0.001f)
        assertEquals(4 * 1.0f, enWeights.last(), 0.001f)
        assertTrue(
            "同字数中文估算时长应高于英文纯字母",
            SpeechTiming.estimateDurationMs(cnWeights.last()) > SpeechTiming.estimateDurationMs(enWeights.last()),
        )

        val mixed = "你好，Hello—\"ok\"!\n"
        val mixedWeights = SpeechTiming.cumulativeWeights(mixed)
        assertEquals(mixed.length + 1, mixedWeights.size)
        val expected = 3.6f + 3.6f + 3.0f + 5 * 1.0f + 3.0f + 0.1f + 2 * 1.0f + 0.1f + 6.2f + 6.2f
        assertEquals(expected, mixedWeights.last(), 0.01f)
    }

    @Test
    fun `空串与边界输入安全归零且不越界`() {
        val empty = SpeechTiming.cumulativeWeights("")
        assertEquals(1, empty.size)
        assertEquals(0f, empty[0], 0.0001f)
        assertEquals(0f, SpeechTiming.cursorFor(empty, 500L, 1_000L, false), 0.0001f)
        assertEquals(0f, SpeechTiming.cursorFor(empty, 500L, 1_000L, true), 0.0001f)

        val single = SpeechTiming.cumulativeWeights("A")
        assertEquals(0f, SpeechTiming.cursorFor(single, -100L, 1_000L, false), 0.0001f)
        assertEquals(0f, SpeechTiming.cursorFor(single, 0L, 0L, false), 0.0001f)
        assertEquals(0.5f, SpeechTiming.cursorFor(single, 500L, 1_000L, false), 0.001f)
        assertEquals(300L, SpeechTiming.estimateDurationMs(0f))

        assertFalse(PlaybackState.Idle.active)
        assertFalse(PlaybackState.Idle.audioStreaming)
        assertEquals(0L, PlaybackState.Idle.playedMs)
        assertEquals(0L, PlaybackState.Idle.enqueuedMs)
    }
}
