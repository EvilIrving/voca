package com.voca.speaker.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 突发上传与开场白的状态机验收：
 * burstUplink 线路在离线或录音中途断连时仍允许完成本地录音并在松手后提交等待重连补发；
 * 开场白通过 Greet 事件进入 Awaiting，正常展示并可随时被打断，不误触发重说提示与语法分析。
 */
class BurstUplinkFlowTest {

    private class Drive(private val burst: Boolean = true) {
        var state = TurnFlowState()
        val effects = mutableListOf<TurnEffect>()
        private var counter = 0

        fun send(vararg sequence: TurnEvent): List<TurnEffect> {
            val before = effects.size
            sequence.forEach { event ->
                val reduction = TurnFlow.reduce(
                    state,
                    event,
                    nextTurnId = { prefix -> "$prefix-${++counter}" },
                    burstUplink = burst,
                )
                state = reduction.state
                effects += reduction.effects
            }
            return effects.subList(before, effects.size).toList()
        }
    }

    @Test
    fun `突发上传线路离线时按下照常本地录音，松手保留轮次并提交`() {
        val drive = Drive(burst = true)
        val started = drive.send(TurnEvent.PressStart)

        assertTrue("离线也能开始本地录音", drive.state.phase is TurnPhase.Recording)
        assertTrue((drive.state.phase as TurnPhase.Recording).offline)
        assertTrue(started.any { it is TurnEffect.StartCapture })
        assertFalse("离线起录不发 SendTurnStart", started.contains(TurnEffect.SendTurnStart))

        val committed = drive.send(TurnEvent.Commit)
        assertTrue("松手进等待态，由外层重连补发整段录音", drive.state.phase is TurnPhase.Awaiting)
        assertTrue(committed.contains(TurnEffect.StopCapture))
        assertTrue(committed.contains(TurnEffect.SendTurnEnd))
        assertFalse("不能因为离线删掉用户刚说的话", committed.any { it is TurnEffect.Delete })
        assertFalse("不能误弹网络异常作废提示", committed.any { it is TurnEffect.Notify })
    }

    @Test
    fun `突发上传线路录音中途断连后松手同样保留轮次`() {
        val drive = Drive(burst = true)
        drive.send(TurnEvent.SessionReady, TurnEvent.PressStart, TurnEvent.SessionLost)
        val committed = drive.send(TurnEvent.Commit)

        assertTrue(drive.state.phase is TurnPhase.Awaiting)
        assertTrue(committed.contains(TurnEffect.SendTurnEnd))
        assertFalse(committed.any { it is TurnEffect.Delete })
    }

    @Test
    fun `开场白走状态机进入等待态，正常落气泡且收尾不弹重说提示`() {
        val drive = Drive(burst = true)
        drive.send(TurnEvent.SessionReady)
        val greeted = drive.send(TurnEvent.Greet("Say hello briefly."))

        assertTrue(greeted.contains(TurnEffect.SendText("Say hello briefly.")))
        assertEquals(TurnPhase.Awaiting(userTurnId = null, echoTurnId = null), drive.state.phase)

        val replied = drive.send(
            TurnEvent.Audio(ByteArray(8)),
            TurnEvent.AssistantText("Hey! How is your day going?"),
            TurnEvent.TurnComplete,
        )
        assertEquals(TurnPhase.Idle, drive.state.phase)
        assertEquals(listOf("Hey! How is your day going?"), drive.state.turns.map { it.text })
        assertFalse("开场白没有用户发言，不能弹没听清", replied.any { it is TurnEffect.Notify })
        assertFalse("开场白不触发用户语法分析", replied.any { it is TurnEffect.Analyze })
        assertFalse("不能把开场白气泡删掉", replied.any { it is TurnEffect.Delete })
    }
}
