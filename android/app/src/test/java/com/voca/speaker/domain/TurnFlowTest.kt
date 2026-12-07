package com.voca.speaker.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 解耦回合状态机行为验证：每一步失败严格隔离，支持独立重试，用户气泡永远排在助手回复前面。
 */
class TurnFlowTest {

    private class Harness {
        var state = TurnFlowState()
        private var seq = 0

        fun send(vararg events: TurnEvent): List<TurnEffect> {
            val out = mutableListOf<TurnEffect>()
            for (event in events) {
                val reduction = TurnFlow.reduce(state, event) { prefix -> "$prefix-${++seq}" }
                state = reduction.state
                out += reduction.effects
            }
            return out
        }
    }

    @Test
    fun `录音转写完成后同时并行触发文本回复与语法发音评测`() {
        val h = Harness()
        val startEffects = h.send(TurnEvent.PressStart)
        assertTrue(h.state.phase is TurnPhase.Recording)
        assertTrue(startEffects.any { it is TurnEffect.StopPlayback })
        assertTrue(startEffects.any { it is TurnEffect.StartCapture })

        val commitEffects = h.send(TurnEvent.CommitRecording)
        assertEquals(TurnPhase.Transcribing("user-1"), h.state.phase)
        assertEquals(listOf(TurnEffect.Transcribe("user-1")), commitEffects)
        assertTrue("转写未完成前不建空白用户气泡", h.state.turns.isEmpty())

        val transcribedEffects = h.send(
            TurnEvent.Transcribed("user-1", "I went hiking yesterday.", "/turns/user-1.pcm", 3_200L),
        )
        assertEquals(TurnPhase.Responding("user-1", "echo-2"), h.state.phase)
        assertEquals(1, h.state.turns.size)
        assertEquals("/turns/user-1.pcm", h.state.turns.single().audioPath)
        assertEquals(3_200L, h.state.turns.single().durationMs)
        assertEquals(AnalysisStatus.Pending, h.state.turns.single().analysis)
        assertTrue("并行派出评测", transcribedEffects.any { it == TurnEffect.Analyze("user-1", "I went hiking yesterday.") })
        assertTrue("并行派出回复", transcribedEffects.any { it == TurnEffect.RequestReply("user-1", "echo-2") })

        h.send(
            TurnEvent.AssistantDelta("echo-2", "Sounds refreshing! "),
            TurnEvent.AssistantDelta("echo-2", "Which trail did you take?"),
        )
        val finishEffects = h.send(TurnEvent.ReplyComplete("echo-2"))
        assertEquals(TurnPhase.Idle, h.state.phase)
        assertEquals(listOf(Speaker.User, Speaker.Echo), h.state.turns.map { it.speaker })
        assertEquals("Sounds refreshing! Which trail did you take?", h.state.turns[1].text)
        assertTrue(finishEffects.any { it is TurnEffect.Persist && it.turn.id == "echo-2" })
    }

    @Test
    fun `语音识别失败不落用户气泡并退回空闲`() {
        val h = Harness()
        h.send(TurnEvent.PressStart, TurnEvent.CommitRecording)

        val effects = h.send(TurnEvent.TranscribeFailed("user-1", "语音识别：网络异常"))

        assertEquals(TurnPhase.Idle, h.state.phase)
        assertTrue("转写失败绝不产生用户气泡", h.state.turns.isEmpty())
        assertTrue(effects.any { it == TurnEffect.Delete("user-1") })
        assertTrue(effects.any { it == TurnEffect.Notify("语音识别：网络异常") })
    }

    @Test
    fun `文本回复失败保留用户气泡并支持单点重试回复而不重跑分析`() {
        val h = Harness()
        h.send(
            TurnEvent.PressStart,
            TurnEvent.CommitRecording,
            TurnEvent.Transcribed("user-1", "I want to practice English."),
        )

        val failEffects = h.send(TurnEvent.ReplyFailed("user-1", "echo-2", "对话模型：请求太频繁"))
        assertEquals(TurnPhase.Idle, h.state.phase)
        assertEquals("用户气泡与文字必须保留", listOf("I want to practice English."), h.state.turns.map { it.text })
        assertEquals("user-1", h.state.failedReplyTurnId)
        assertTrue(failEffects.any { it == TurnEffect.Notify("对话模型：请求太频繁") })

        val retryEffects = h.send(TurnEvent.RetryReply("user-1"))
        assertEquals(TurnPhase.Responding("user-1", "echo-3"), h.state.phase)
        assertNull(h.state.failedReplyTurnId)
        assertEquals(listOf(TurnEffect.RequestReply("user-1", "echo-3")), retryEffects)
        assertTrue("重试回复不应重复触发转写或分析", retryEffects.none { it is TurnEffect.Analyze || it is TurnEffect.Transcribe })
    }

    @Test
    fun `回复已吐出半截时中断或失败仍保留已生成的助手文字`() {
        val h = Harness()
        h.send(TurnEvent.TextTurn("Tell me a story."))
        h.send(TurnEvent.AssistantDelta("echo-2", "Once upon a time"))

        val stopEffects = h.send(TurnEvent.StopResponding)
        assertEquals(TurnPhase.Idle, h.state.phase)
        assertEquals(listOf("Tell me a story.", "Once upon a time"), h.state.turns.map { it.text })
        assertTrue(stopEffects.any { it is TurnEffect.CancelInFlight })
        assertTrue(stopEffects.any { it is TurnEffect.StopPlayback })
        assertTrue(stopEffects.any { it is TurnEffect.Persist && it.turn.id == "echo-2" })
    }

    @Test
    fun `评测失败不影响继续说话且支持单独重试分析`() {
        val h = Harness()
        h.send(TurnEvent.TextTurn("I go there yesterday."))
        h.send(TurnEvent.AnalysisFailed("user-1"))
        assertEquals(AnalysisStatus.Failed, h.state.turns.first().analysis)
        assertEquals("评测失败不阻断正在生成的回复", TurnPhase.Responding("user-1", "echo-2"), h.state.phase)

        val retryEffects = h.send(TurnEvent.RetryAnalysis("user-1"))
        assertEquals(AnalysisStatus.Pending, h.state.turns.first().analysis)
        assertTrue(retryEffects.any { it == TurnEffect.Analyze("user-1", "I go there yesterday.") })
    }

    @Test
    fun `静音或取消收音立即回空闲且不留气泡`() {
        val h = Harness()
        h.send(TurnEvent.PressStart)
        val silentEffects = h.send(TurnEvent.SilentTurn)
        assertEquals(TurnPhase.Idle, h.state.phase)
        assertTrue(h.state.turns.isEmpty())
        assertTrue(silentEffects.any { it is TurnEffect.AbortCapture })

        h.send(TurnEvent.PressStart)
        val failEffects = h.send(TurnEvent.CaptureFailed(CaptureFailure.Busy))
        assertEquals(TurnPhase.Idle, h.state.phase)
        assertTrue(failEffects.any { it == TurnEffect.Notify(CaptureFailure.Busy.notice) })
    }

    @Test
    fun `回复文字已收尾但仍在播报时点停止会同时取消在飞合成与停播`() {
        val h = Harness()
        h.send(
            TurnEvent.TextTurn("Hello"),
            TurnEvent.AssistantDelta("echo-2", "Hi!"),
            TurnEvent.ReplyComplete("echo-2"),
        )
        assertEquals(TurnPhase.Idle, h.state.phase)

        val stopEffects = h.send(TurnEvent.StopResponding)
        assertTrue(stopEffects.any { it is TurnEffect.CancelInFlight })
        assertTrue(stopEffects.any { it is TurnEffect.StopPlayback })
    }

    @Test
    fun `语块盲测空段触发 RequestOpening 直接进入助手开场且不生成伪用户气泡`() {
        val h = Harness()
        val openEffects = h.send(TurnEvent.RequestOpening)

        assertEquals(TurnPhase.Responding(userTurnId = null, echoTurnId = "echo-1"), h.state.phase)
        assertTrue(openEffects.any { it == TurnEffect.RequestReply(null, "echo-1") })
        assertTrue(h.state.turns.isEmpty())

        h.send(
            TurnEvent.AssistantDelta("echo-1", "Imagine your week is packed with deadlines. How would you describe it?"),
            TurnEvent.ReplyComplete("echo-1"),
        )
        assertEquals(TurnPhase.Idle, h.state.phase)
        assertEquals(1, h.state.turns.size)
        assertEquals(Speaker.Echo, h.state.turns.single().speaker)

        // 已有轮次后再次收到 RequestOpening 静默忽略。
        val ignored = h.send(TurnEvent.RequestOpening)
        assertTrue(ignored.isEmpty())
    }
}
