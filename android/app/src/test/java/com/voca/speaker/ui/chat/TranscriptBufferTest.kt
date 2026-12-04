package com.voca.speaker.ui.chat

import com.voca.speaker.domain.TurnEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 流式文本合帧：同属一轮的连续块并成一条，换轮或别的回合事件到之前先交出上一段，一条不丢。
 */
class TranscriptBufferTest {

    @Test
    fun `同属一轮的连续块并成一条`() {
        val buffer = TranscriptBuffer()
        assertNull(buffer.hold("Good mor", "t1"))
        assertNull(buffer.hold("ning, ", "t1"))
        assertNull(buffer.hold("how are you?", "t1"))
        assertEquals(TurnEvent.AssistantDelta("t1", "Good morning, how are you?"), buffer.drain())
    }

    @Test
    fun `取走之后缓冲是空的`() {
        val buffer = TranscriptBuffer()
        buffer.hold("one", "t1")
        assertEquals(TurnEvent.AssistantDelta("t1", "one"), buffer.drain())
        assertNull(buffer.drain())
    }

    @Test
    fun `换了一轮先交出上一段再收这一块`() {
        val buffer = TranscriptBuffer()
        buffer.hold("first", "t1")
        assertEquals(TurnEvent.AssistantDelta("t1", "first"), buffer.hold("second", "t2"))
        assertEquals(TurnEvent.AssistantDelta("t2", "second"), buffer.drain())
    }

    @Test
    fun `什么都还没收到时取不出东西`() {
        assertNull(TranscriptBuffer().drain())
    }
}
