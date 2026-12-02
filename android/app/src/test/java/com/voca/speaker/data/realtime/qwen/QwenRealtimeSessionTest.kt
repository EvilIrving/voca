package com.voca.speaker.data.realtime.qwen

import com.voca.speaker.data.realtime.Pcm
import com.voca.speaker.data.realtime.RealtimeEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 千问适配器的响应号隔离与就绪契约：
 * session.created 不提前报就绪；打断旧回复后迅速发起新一轮，
 * 旧响应迟到的音字与 response.done（即使 status=completed）也不能误杀新一轮。
 */
class QwenRealtimeSessionTest {

    @Test
    fun `千问自报支持本地录音松手突发上传`() {
        val session = QwenRealtimeSession(apiKey = "k", model = "m", onEvent = {})
        assertTrue(session.capabilities.burstUplink)
        session.close()
    }

    @Test
    fun `只有 session_updated 才报 Ready，session_created 忽略`() {
        val events = mutableListOf<RealtimeEvent>()
        val session = QwenRealtimeSession(apiKey = "k", model = "m", onEvent = { events += it })

        session.receive("""{"type":"session.created","session":{"turn_detection":{"type":"server_vad"}}}""")
        assertTrue("未收到 session.updated 前不能报就绪", events.isEmpty())

        session.receive("""{"type":"session.updated","session":{"turn_detection":null}}""")
        assertEquals(listOf(RealtimeEvent.Ready), events)
        session.close()
    }

    @Test
    fun `打断旧回复并提交新录音后，旧响应迟到的音字与 completed 不误杀新一轮`() {
        val events = mutableListOf<RealtimeEvent>()
        val session = QwenRealtimeSession(apiKey = "k", model = "m", onEvent = { events += it })
        session.receive("""{"type":"session.updated"}""")
        events.clear()

        // 第一轮正在生成 resp_1
        session.sendAudioTurn(ByteArray(3200) { 1 })
        session.receive("""{"type":"response.created","response":{"id":"resp_1"}}""")
        session.receive("""{"type":"response.audio_transcript.delta","response_id":"resp_1","delta":"Old"}""")
        assertEquals(1, events.filterIsInstance<RealtimeEvent.AssistantText>().size)

        // 用户按下打断第一轮，立刻松手提交第二轮
        session.startTurn()
        session.sendAudioTurn(ByteArray(3200) { 2 })
        events.clear()

        // 第一轮迟到的音频、字幕与 response.done(status=completed) 到达，必须全部丢弃
        val oldPcm = Pcm.encodeBase64(ByteArray(16) { 9 })
        session.receive("""{"type":"response.audio.delta","response_id":"resp_1","delta":"$oldPcm"}""")
        session.receive("""{"type":"response.audio_transcript.delta","response_id":"resp_1","delta":" tail"}""")
        session.receive("""{"type":"response.done","response":{"id":"resp_1","status":"completed"}}""")
        assertTrue("旧响应迟到的内容与收尾不能泄露进新一轮，实际 $events", events.isEmpty())

        // 第二轮 resp_2 正常到达并完成
        session.receive("""{"type":"response.created","response":{"id":"resp_2"}}""")
        session.receive("""{"type":"conversation.item.input_audio_transcription.completed","transcript":"New question"}""")
        session.receive("""{"type":"response.audio_transcript.delta","response_id":"resp_2","delta":"Fresh reply"}""")
        session.receive("""{"type":"response.done","response":{"id":"resp_2","status":"completed"}}""")

        assertEquals(
            listOf(
                RealtimeEvent.UserText("New question"),
                RealtimeEvent.AssistantText("Fresh reply"),
                RealtimeEvent.TurnComplete,
            ),
            events,
        )
        session.close()
    }
}
