package com.voca.speaker.data.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SentenceSplitterTest {

    @Test
    fun `流式逐字推送按英文句末标点正确切句`() {
        val splitter = SentenceSplitter()
        val emitted = mutableListOf<String>()

        for (chunk in listOf("Sounds ", "great! ", "What ", "did you ", "eat for lunch? ", "Tell me more.")) {
            emitted += splitter.push(chunk)
        }
        splitter.flush()?.let { emitted += it }

        assertEquals(
            listOf("Sounds great!", "What did you eat for lunch?", "Tell me more."),
            emitted,
        )
    }

    @Test
    fun `小数点缩写与省略号不会把整句切碎`() {
        val splitter = SentenceSplitter()
        val emitted = mutableListOf<String>()

        emitted += splitter.push("Dr. Smith aims for IELTS 6.5, e.g. speaking daily... ")
        emitted += splitter.push("That really works! ")
        splitter.flush()?.let { emitted += it }

        assertEquals(
            listOf("Dr. Smith aims for IELTS 6.5, e.g. speaking daily...", "That really works!"),
            emitted,
        )
    }

    @Test
    fun `长句超过阈值可在逗号处提前吐出压低首包延迟`() {
        val splitter = SentenceSplitter(clauseFlushChars = 40)
        val emitted = mutableListOf<String>()

        emitted += splitter.push("When you take your time to organize your thoughts clearly, ")
        assertEquals(listOf("When you take your time to organize your thoughts clearly,"), emitted)

        emitted += splitter.push("your fluency improves fast.")
        splitter.flush()?.let { emitted += it }
        assertEquals(2, emitted.size)
        assertEquals("your fluency improves fast.", emitted[1])
    }

    @Test
    fun `朗读清洗去掉 Markdown 星号标题和分隔线`() {
        val raw = "***\n**Quick Feedback:** `going` -> *went*\n- Try saying it naturally."
        assertEquals("Quick Feedback: going -> went Try saying it naturally.", SpeechSanitizer.cleanSentence(raw))
        assertNull(SentenceSplitter().flush())
    }
}
