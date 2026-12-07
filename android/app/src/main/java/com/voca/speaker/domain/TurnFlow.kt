package com.voca.speaker.domain

/**
 * 解耦式回合生命周期：非法组合在类型层面无法构造。
 *
 * 按住说话 -> 松手整段转写 -> 转写落定成用户气泡 -> 并行触发「流式回复 + 语音合成」与「语法分析 + 发音评测」。
 * 每一段失败彼此隔离：
 * - 转写失败：不生成用户气泡，退回 Idle；
 * - 回复失败：保留用户气泡与文字，记录 failedReplyTurnId 允许单点重试回复；
 * - 合成失败：不阻断文字流，助手气泡照常落定且支持点朗读重播；
 * - 评测失败：对话照常往下走，评分角标显示「重试」。
 */
sealed interface TurnPhase {
    data object Idle : TurnPhase
    data class Recording(val userTurnId: String) : TurnPhase
    data class Transcribing(val userTurnId: String) : TurnPhase
    data class Responding(val userTurnId: String?, val echoTurnId: String) : TurnPhase
}

data class TurnFlowState(
    val phase: TurnPhase = TurnPhase.Idle,
    val turns: List<Turn> = emptyList(),
    val cancelArmed: Boolean = false,
    /** 最近一轮文本回复失败的用户轮 id：界面在对应用户气泡下方提供「重试回复」，不丢已转写文字。 */
    val failedReplyTurnId: String? = null,
    /** 当前回复回合中已建立过气泡的助手轮 id：流式期间一旦被删，迟到增量不再补建。 */
    val createdEchoTurnId: String? = null,
)

/**
 * 每一轮带上会话内的递增序号，排序只认它，避免异步写回打乱展示次序。
 */
internal fun List<Turn>.stampArrival(next: () -> Long): List<Turn> {
    if (none { it.seq == 0L }) return this
    return map { if (it.seq == 0L) it.copy(seq = next()) else it }
}

sealed interface TurnEvent {
    data object PressStart : TurnEvent
    data class ArmCancel(val armed: Boolean) : TurnEvent

    /** 录音收口且通过本地静音闸门：进入转写阶段。 */
    data object CommitRecording : TurnEvent
    data object Cancel : TurnEvent
    data object SilentTurn : TurnEvent
    data class CaptureFailed(val cause: CaptureFailure) : TurnEvent

    /** 整段录音转写完成：落用户气泡，同时并行触发文本回复与语法发音评测。 */
    data class Transcribed(
        val userTurnId: String,
        val text: String,
        val audioPath: String? = null,
        val durationMs: Long = 0L,
    ) : TurnEvent

    /** 语音识别失败或为空：不落用户气泡，退回 Idle 并给出归类提示。 */
    data class TranscribeFailed(val userTurnId: String, val notice: String) : TurnEvent

    /** 文字回合：跳过录音与转写，直接落用户气泡并并行触发回复与分析。 */
    data class TextTurn(val text: String) : TurnEvent

    /** 专项训练（如语块盲测）开场由陪练主动抛出首句情境，不写入用户气泡。 */
    data object RequestOpening : TurnEvent

    /** 流式文本回复增量。 */
    data class AssistantDelta(val echoTurnId: String, val delta: String) : TurnEvent

    /** 流式文本回复正常收口。 */
    data class ReplyComplete(val echoTurnId: String) : TurnEvent

    /** 文本回复失败：保留用户气泡，清理空白助手草稿（已流出部分正文则保留），记录可重试轮次。 */
    data class ReplyFailed(val userTurnId: String?, val echoTurnId: String, val notice: String) : TurnEvent

    /** 仅重发文本回复与语音合成，不重跑语音识别或已完成的评测。 */
    data class RetryReply(val userTurnId: String) : TurnEvent

    /** 用户主动中止当前转写或回复/播报。 */
    data object StopResponding : TurnEvent

    data class TranslationDone(val turnId: String, val translation: String) : TurnEvent
    data class AnalysisDone(val turnId: String, val review: Review, val vocab: List<VocabCard>) : TurnEvent
    data class AnalysisFailed(val turnId: String) : TurnEvent
    data class RetryAnalysis(val turnId: String) : TurnEvent
}

sealed interface TurnEffect {
    data class StartCapture(val turnId: String) : TurnEffect
    data object AbortCapture : TurnEffect
    data class Transcribe(val turnId: String) : TurnEffect
    data class RequestReply(val userTurnId: String?, val echoTurnId: String) : TurnEffect
    data object CancelInFlight : TurnEffect
    data object StopPlayback : TurnEffect
    data class Persist(val turn: Turn, val isNew: Boolean = true) : TurnEffect
    data class Delete(val turnId: String) : TurnEffect
    data class Analyze(val turnId: String, val text: String) : TurnEffect
    data class LearnVocab(val turnId: String, val cards: List<VocabCard>) : TurnEffect
    data class Notify(val message: String) : TurnEffect
}

data class Reduction(val state: TurnFlowState, val effects: List<TurnEffect>)

object TurnFlow {

    fun reduce(
        state: TurnFlowState,
        event: TurnEvent,
        nextTurnId: (String) -> String,
    ): Reduction {
        val effects = mutableListOf<TurnEffect>()
        val next = when (event) {
            TurnEvent.PressStart -> when (val phase = state.phase) {
                TurnPhase.Idle -> {
                    effects += TurnEffect.CancelInFlight
                    beginRecording(state, effects, nextTurnId)
                }
                is TurnPhase.Transcribing -> {
                    effects += TurnEffect.CancelInFlight
                    effects += TurnEffect.Delete(phase.userTurnId)
                    beginRecording(state, effects, nextTurnId)
                }
                is TurnPhase.Responding -> {
                    val settled = interruptResponding(state, phase, effects)
                    beginRecording(settled, effects, nextTurnId)
                }
                is TurnPhase.Recording -> state
            }

            is TurnEvent.ArmCancel -> when (state.phase) {
                is TurnPhase.Recording -> state.copy(cancelArmed = event.armed)
                else -> state
            }

            TurnEvent.CommitRecording -> when (val phase = state.phase) {
                is TurnPhase.Recording -> {
                    effects += TurnEffect.Transcribe(phase.userTurnId)
                    state.copy(phase = TurnPhase.Transcribing(phase.userTurnId), cancelArmed = false)
                }
                else -> state
            }

            TurnEvent.Cancel -> when (val phase = state.phase) {
                is TurnPhase.Recording -> {
                    effects += TurnEffect.AbortCapture
                    effects += TurnEffect.Delete(phase.userTurnId)
                    state.copy(phase = TurnPhase.Idle, cancelArmed = false)
                }
                else -> state
            }

            TurnEvent.SilentTurn -> when (val phase = state.phase) {
                is TurnPhase.Recording -> {
                    effects += TurnEffect.AbortCapture
                    effects += TurnEffect.Delete(phase.userTurnId)
                    state.copy(phase = TurnPhase.Idle, cancelArmed = false)
                }
                else -> state
            }

            is TurnEvent.CaptureFailed -> when (val phase = state.phase) {
                is TurnPhase.Recording -> {
                    effects += TurnEffect.AbortCapture
                    effects += TurnEffect.Delete(phase.userTurnId)
                    effects += TurnEffect.Notify(event.cause.notice)
                    state.copy(phase = TurnPhase.Idle, cancelArmed = false)
                }
                else -> state
            }

            is TurnEvent.Transcribed -> {
                val phase = state.phase as? TurnPhase.Transcribing
                if (phase == null || phase.userTurnId != event.userTurnId) {
                    state
                } else {
                    val trimmed = event.text.trim()
                    if (trimmed.isEmpty()) {
                        effects += TurnEffect.Delete(event.userTurnId)
                        effects += TurnEffect.Notify("没有听清，请重说")
                        state.copy(phase = TurnPhase.Idle, cancelArmed = false)
                    } else {
                        launchUserTurn(
                            state = state,
                            userTurnId = event.userTurnId,
                            text = trimmed,
                            audioPath = event.audioPath,
                            durationMs = event.durationMs,
                            effects = effects,
                            nextTurnId = nextTurnId,
                        )
                    }
                }
            }

            is TurnEvent.TranscribeFailed -> {
                val phase = state.phase as? TurnPhase.Transcribing
                if (phase == null || phase.userTurnId != event.userTurnId) {
                    state
                } else {
                    effects += TurnEffect.Delete(event.userTurnId)
                    if (event.notice.isNotBlank()) effects += TurnEffect.Notify(event.notice)
                    state.copy(phase = TurnPhase.Idle, cancelArmed = false)
                }
            }

            is TurnEvent.TextTurn -> {
                val trimmed = event.text.trim()
                if (trimmed.isEmpty()) {
                    state
                } else {
                    val base = when (val phase = state.phase) {
                        TurnPhase.Idle -> {
                            // 上一轮文本虽已收尾但 TTS 可能仍在播报，发出新一轮前立刻停播断流。
                            effects += TurnEffect.CancelInFlight
                            effects += TurnEffect.StopPlayback
                            state
                        }
                        is TurnPhase.Recording -> return Reduction(state, emptyList())
                        is TurnPhase.Transcribing -> {
                            effects += TurnEffect.CancelInFlight
                            effects += TurnEffect.Delete(phase.userTurnId)
                            state.copy(phase = TurnPhase.Idle)
                        }
                        is TurnPhase.Responding -> interruptResponding(state, phase, effects)
                    }
                    launchUserTurn(
                        state = base,
                        userTurnId = nextTurnId("user"),
                        text = trimmed,
                        audioPath = null,
                        durationMs = 0L,
                        effects = effects,
                        nextTurnId = nextTurnId,
                    )
                }
            }

            TurnEvent.RequestOpening -> {
                if (state.phase != TurnPhase.Idle || state.turns.isNotEmpty()) {
                    state
                } else {
                    val echoId = nextTurnId("echo")
                    effects += TurnEffect.CancelInFlight
                    effects += TurnEffect.StopPlayback
                    effects += TurnEffect.RequestReply(null, echoId)
                    state.copy(
                        phase = TurnPhase.Responding(userTurnId = null, echoTurnId = echoId),
                        cancelArmed = false,
                        failedReplyTurnId = null,
                        createdEchoTurnId = null,
                    )
                }
            }

            is TurnEvent.AssistantDelta -> {
                val phase = state.phase as? TurnPhase.Responding
                if (phase == null || phase.echoTurnId != event.echoTurnId || event.delta.isEmpty()) {
                    state
                } else {
                    val allowCreate = state.createdEchoTurnId != event.echoTurnId
                    val updated = state.turns.upsertEchoText(event.echoTurnId, event.delta, allowCreate = allowCreate)
                    state.copy(
                        turns = updated,
                        createdEchoTurnId = if (updated.any { it.id == event.echoTurnId }) {
                            event.echoTurnId
                        } else {
                            state.createdEchoTurnId
                        },
                    )
                }
            }

            is TurnEvent.ReplyComplete -> {
                val phase = state.phase as? TurnPhase.Responding
                if (phase == null || phase.echoTurnId != event.echoTurnId) {
                    state
                } else {
                    val echo = state.turns.firstOrNull { it.id == event.echoTurnId }
                    if (echo != null && echo.text.isNotBlank()) {
                        effects += TurnEffect.Persist(echo, isNew = true)
                        state.copy(
                            phase = TurnPhase.Idle,
                            cancelArmed = false,
                            failedReplyTurnId = null,
                            createdEchoTurnId = null,
                        )
                    } else {
                        state.copy(
                            phase = TurnPhase.Idle,
                            turns = state.turns.filterNot { it.id == event.echoTurnId },
                            cancelArmed = false,
                            createdEchoTurnId = null,
                        )
                    }
                }
            }

            is TurnEvent.ReplyFailed -> {
                val phase = state.phase as? TurnPhase.Responding
                if (phase == null || phase.echoTurnId != event.echoTurnId) {
                    state
                } else {
                    if (event.notice.isNotBlank()) effects += TurnEffect.Notify(event.notice)
                    val echo = state.turns.firstOrNull { it.id == event.echoTurnId }
                    if (echo != null && echo.text.isNotBlank()) {
                        // 已经吐出部分回复时保留已见内容，不抹掉用户正在读的文字。
                        effects += TurnEffect.Persist(echo, isNew = true)
                        state.copy(
                            phase = TurnPhase.Idle,
                            cancelArmed = false,
                            failedReplyTurnId = null,
                            createdEchoTurnId = null,
                        )
                    } else {
                        state.copy(
                            phase = TurnPhase.Idle,
                            turns = state.turns.filterNot { it.id == event.echoTurnId },
                            cancelArmed = false,
                            failedReplyTurnId = event.userTurnId ?: phase.userTurnId,
                            createdEchoTurnId = null,
                        )
                    }
                }
            }

            is TurnEvent.RetryReply -> {
                val userTurn = state.turns.firstOrNull {
                    it.id == event.userTurnId && it.speaker == Speaker.User && it.text.isNotBlank()
                }
                if (userTurn == null || state.phase is TurnPhase.Recording) {
                    state
                } else {
                    val base = when (val phase = state.phase) {
                        TurnPhase.Idle -> state
                        is TurnPhase.Transcribing -> {
                            effects += TurnEffect.CancelInFlight
                            effects += TurnEffect.Delete(phase.userTurnId)
                            state.copy(phase = TurnPhase.Idle, createdEchoTurnId = null)
                        }
                        is TurnPhase.Responding -> interruptResponding(state, phase, effects)
                        is TurnPhase.Recording -> state
                    }
                    val echoId = nextTurnId("echo")
                    effects += TurnEffect.RequestReply(userTurn.id, echoId)
                    base.copy(
                        phase = TurnPhase.Responding(userTurn.id, echoId),
                        failedReplyTurnId = null,
                        cancelArmed = false,
                        createdEchoTurnId = null,
                    )
                }
            }

            TurnEvent.StopResponding -> when (val phase = state.phase) {
                is TurnPhase.Transcribing -> {
                    effects += TurnEffect.CancelInFlight
                    effects += TurnEffect.Delete(phase.userTurnId)
                    state.copy(phase = TurnPhase.Idle, cancelArmed = false, createdEchoTurnId = null)
                }
                is TurnPhase.Responding -> interruptResponding(state, phase, effects)
                else -> {
                    // 文本已收尾但 TTS 仍在播报/拉流时点「停止」，同时断掉在飞合成与本地播放器。
                    effects += TurnEffect.CancelInFlight
                    effects += TurnEffect.StopPlayback
                    state
                }
            }

            is TurnEvent.AnalysisDone -> {
                if (event.vocab.isNotEmpty()) {
                    effects += TurnEffect.LearnVocab(event.turnId, event.vocab)
                }
                markTurn(state, event.turnId, effects) { it.copy(review = event.review, analysis = AnalysisStatus.Ready) }
            }

            is TurnEvent.AnalysisFailed ->
                markTurn(state, event.turnId, effects) { it.copy(analysis = AnalysisStatus.Failed) }

            is TurnEvent.RetryAnalysis -> {
                val turn = state.turns.firstOrNull { it.id == event.turnId && it.text.isNotBlank() }
                if (turn == null) {
                    state
                } else {
                    effects += TurnEffect.Analyze(turn.id, turn.text)
                    markTurn(state, turn.id, effects) { it.copy(analysis = AnalysisStatus.Pending) }
                }
            }

            is TurnEvent.TranslationDone ->
                markTurn(state, event.turnId, effects) { it.copy(translation = event.translation) }
        }
        return Reduction(next, effects)
    }

    private fun beginRecording(
        state: TurnFlowState,
        effects: MutableList<TurnEffect>,
        nextTurnId: (String) -> String,
    ): TurnFlowState {
        val id = nextTurnId("user")
        effects += TurnEffect.StopPlayback
        effects += TurnEffect.StartCapture(id)
        return state.copy(
            phase = TurnPhase.Recording(id),
            cancelArmed = false,
            createdEchoTurnId = null,
        )
    }

    /** 用户发言落定：立刻落库用户气泡，并行派发文本回复与语法发音评测，互不阻塞。 */
    private fun launchUserTurn(
        state: TurnFlowState,
        userTurnId: String,
        text: String,
        audioPath: String?,
        durationMs: Long,
        effects: MutableList<TurnEffect>,
        nextTurnId: (String) -> String,
    ): TurnFlowState {
        val userTurn = Turn(
            id = userTurnId,
            speaker = Speaker.User,
            text = text,
            audioPath = audioPath,
            durationMs = durationMs,
            analysis = AnalysisStatus.Pending,
        )
        val echoId = nextTurnId("echo")
        effects += TurnEffect.Persist(userTurn, isNew = true)
        effects += TurnEffect.Analyze(userTurnId, text)
        effects += TurnEffect.RequestReply(userTurnId, echoId)
        return state.copy(
            phase = TurnPhase.Responding(userTurnId, echoId),
            turns = state.turns + userTurn,
            cancelArmed = false,
            failedReplyTurnId = null,
            createdEchoTurnId = null,
        )
    }

    private fun interruptResponding(
        state: TurnFlowState,
        phase: TurnPhase.Responding,
        effects: MutableList<TurnEffect>,
    ): TurnFlowState {
        effects += TurnEffect.CancelInFlight
        effects += TurnEffect.StopPlayback
        val echo = state.turns.firstOrNull { it.id == phase.echoTurnId }
        val turns = if (echo != null && echo.text.isNotBlank()) {
            effects += TurnEffect.Persist(echo, isNew = true)
            state.turns
        } else {
            state.turns.filterNot { it.id == phase.echoTurnId }
        }
        return state.copy(
            phase = TurnPhase.Idle,
            turns = turns,
            cancelArmed = false,
            createdEchoTurnId = null,
        )
    }

    private fun markTurn(
        state: TurnFlowState,
        turnId: String,
        effects: MutableList<TurnEffect>,
        transform: (Turn) -> Turn,
    ): TurnFlowState {
        val turn = state.turns.firstOrNull { it.id == turnId } ?: return state
        val updated = transform(turn)
        // 评测与译文只更新已有轮次，不触发新插入，避免已删轮次借迟到回调复活。
        effects += TurnEffect.Persist(updated, isNew = false)
        return state.copy(turns = state.turns.map { if (it.id == turnId) updated else it })
    }

    /** 仅首块流式增量允许创建助手气泡；一旦气泡已建又在流式期间被删，后续迟到增量不再补建。 */
    internal fun List<Turn>.upsertEchoText(
        id: String,
        delta: String,
        allowCreate: Boolean = false,
    ): List<Turn> {
        val existing = firstOrNull { it.id == id }
        return when {
            existing != null -> map { if (it.id == id) it.copy(text = it.text + delta) else it }
            allowCreate -> this + Turn(id = id, speaker = Speaker.Echo, text = delta)
            else -> this
        }
    }
}
