package com.voca.speaker.ui.chat

import android.app.Application
import com.voca.speaker.data.SessionStore
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.TurnEffect
import com.voca.speaker.domain.TurnEvent
import com.voca.speaker.domain.TurnFlow
import com.voca.speaker.domain.TurnFlowState
import com.voca.speaker.domain.TurnPhase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * 轮次删除：只把指定那一轮从库与状态机中撤掉，
 * 同一段里别的轮次原样留着，流式迟到增量与迟到译文更新都不能把已删轮次写活。
 */
@RunWith(RobolectricTestRunner::class)
class TurnDeleteTest {

    private val app: Application = RuntimeEnvironment.getApplication()

    @Test
    fun `删除只从库里拿走指定那一轮`() = runBlocking {
        val store = SessionStore(app)
        store.insertTurn(Turn(id = "d1", speaker = Speaker.User, text = "删掉前面的"))
        store.insertTurn(Turn(id = "d2", speaker = Speaker.Echo, text = "要删的这一句", translation = "要被一起删的译文"))
        store.insertTurn(Turn(id = "d3", speaker = Speaker.Echo, text = "删掉后面的"))

        store.deleteTurn("d2")

        val left = SessionStore(app).loadTurns()
        assertEquals(listOf("d1", "d3"), left.map { it.id })
        assertEquals(listOf("删掉前面的", "删掉后面的"), left.map { it.text })
    }

    @Test
    fun `删完之后再落库不会把那一轮带回来`() = runBlocking {
        val store = SessionStore(app)
        store.insertTurn(Turn(id = "r1", speaker = Speaker.Echo, text = "先写进来"))
        store.deleteTurn("r1")
        store.insertTurn(Turn(id = "r2", speaker = Speaker.Echo, text = "后来的一句"))

        assertEquals(listOf("r2"), SessionStore(app).loadTurns().map { it.id })
    }

    @Test
    fun `列表里减掉一轮只影响这一轮`() {
        val turns = listOf(
            Turn(id = "a", speaker = Speaker.User, text = "第一句"),
            Turn(id = "b", speaker = Speaker.Echo, text = "第二句"),
            Turn(id = "c", speaker = Speaker.Echo, text = "第三句"),
        )

        assertEquals(listOf("a", "c"), turns.minusTurn("b").map { it.id })
        assertEquals(listOf("a", "b", "c"), turns.map { it.id })
    }

    @Test
    fun `流式期间删除助手轮后，迟到增量不复活且停响应不落盘`() {
        var seq = 0
        val nextId: (String) -> String = { prefix -> "$prefix-${++seq}" }

        var state = TurnFlow.reduce(TurnFlowState(), TurnEvent.TextTurn("Hello"), nextId).state
        val phase = state.phase as TurnPhase.Responding
        assertEquals("echo-2", phase.echoTurnId)

        state = TurnFlow.reduce(state, TurnEvent.AssistantDelta("echo-2", "Hi "), nextId).state
        assertEquals(listOf("user-1", "echo-2"), state.turns.map { it.id })

        // 模拟流式吐字期间删除正在生成的助手轮。
        val afterDelete = state.copy(turns = state.turns.minusTurn("echo-2"))

        val afterLateDelta = TurnFlow.reduce(afterDelete, TurnEvent.AssistantDelta("echo-2", "there!"), nextId)
        assertEquals("迟到增量不能补建已删的助手气泡", listOf("user-1"), afterLateDelta.state.turns.map { it.id })
        assertTrue(afterLateDelta.effects.isEmpty())

        val stopped = TurnFlow.reduce(afterLateDelta.state, TurnEvent.StopResponding, nextId)
        assertEquals(TurnPhase.Idle, stopped.state.phase)
        assertEquals(listOf("user-1"), stopped.state.turns.map { it.id })
        assertTrue(stopped.effects.any { it == TurnEffect.CancelInFlight })
        assertTrue(stopped.effects.any { it == TurnEffect.StopPlayback })
        assertTrue(
            "停响应时不能持久化已删助手轮",
            stopped.effects.none { it is TurnEffect.Persist && it.turn.id == "echo-2" },
        )
    }

    @Test
    fun `upsertEchoText 默认只更新已存在轮次，不会凭空追加已删助手轮`() {
        val turns = listOf(Turn(id = "user-1", speaker = Speaker.User, text = "Hello"))
        val updated = with(TurnFlow) { turns.upsertEchoText("echo-2", "late delta") }

        assertEquals(turns, updated)
    }

    @Test
    fun `已删轮次的迟到译文只走 updateTurn 而不复活`() = runBlocking {
        val store = SessionStore(app)
        val echo = Turn(id = "e-late", speaker = Speaker.Echo, text = "Good morning.")
        store.insertTurn(echo)

        val translatedReduction = TurnFlow.reduce(
            TurnFlowState(turns = listOf(echo)),
            TurnEvent.TranslationDone("e-late", "早上好。"),
        ) { "id" }
        val persistEffect = translatedReduction.effects.filterIsInstance<TurnEffect.Persist>().single()
        assertFalse("译文写回必须标记为更新而非新插", persistEffect.isNew)

        store.deleteTurn("e-late")
        assertFalse(store.updateTurn(persistEffect.turn))
        assertTrue(store.loadTurns().isEmpty())
    }
}
