import Foundation

/// 解耦式回合生命周期：按住说话 -> 松手整段转写 -> 落用户气泡 -> 并行触发「流式回复 + 合成」与「语法 + 发音评测」。
public enum TurnPhase: Hashable, Sendable {
    case idle
    case recording(userTurnId: String)
    case transcribing(userTurnId: String)
    case responding(userTurnId: String?, echoTurnId: String)
}

public struct TurnFlowState: Hashable, Sendable {
    public var phase: TurnPhase
    public var turns: [Turn]
    public var cancelArmed: Bool
    public var failedReplyTurnId: String?
    public var createdEchoTurnId: String?

    public init(
        phase: TurnPhase = .idle,
        turns: [Turn] = [],
        cancelArmed: Bool = false,
        failedReplyTurnId: String? = nil,
        createdEchoTurnId: String? = nil
    ) {
        self.phase = phase
        self.turns = turns
        self.cancelArmed = cancelArmed
        self.failedReplyTurnId = failedReplyTurnId
        self.createdEchoTurnId = createdEchoTurnId
    }
}

public enum TurnEvent: Hashable, Sendable {
    case pressStart
    case armCancel(Bool)
    case commitRecording
    case cancel
    case silentTurn
    case captureFailed(CaptureFailure)
    case transcribed(userTurnId: String, text: String, audioPath: String? = nil, durationMs: Int64 = 0)
    case transcribeFailed(userTurnId: String, notice: String)
    case textTurn(String)
    case requestOpening
    case assistantDelta(echoTurnId: String, delta: String)
    case replyComplete(echoTurnId: String)
    case replyFailed(userTurnId: String?, echoTurnId: String, notice: String)
    case retryReply(userTurnId: String)
    case stopResponding
    case translationDone(turnId: String, translation: String)
    case analysisDone(turnId: String, review: Review, vocab: [VocabCard])
    case analysisFailed(turnId: String)
    case retryAnalysis(turnId: String)
}

public enum TurnEffect: Hashable, Sendable {
    case startCapture(turnId: String)
    case abortCapture
    case transcribe(turnId: String)
    case requestReply(userTurnId: String?, echoTurnId: String)
    case cancelInFlight
    case stopPlayback
    case persist(turn: Turn, isNew: Bool = true)
    case delete(turnId: String)
    case analyze(turnId: String, text: String)
    case learnVocab(turnId: String, cards: [VocabCard])
    case notify(message: String)
}

public struct TurnReduction: Hashable, Sendable {
    public let state: TurnFlowState
    public let effects: [TurnEffect]

    public init(state: TurnFlowState, effects: [TurnEffect]) {
        self.state = state
        self.effects = effects
    }
}

public extension Array where Element == Turn {
    func stampingArrival(next: () -> Int64) -> [Turn] {
        guard contains(where: { $0.seq == 0 }) else { return self }
        return map { turn in
            guard turn.seq == 0 else { return turn }
            return Turn(
                id: turn.id,
                speaker: turn.speaker,
                text: turn.text,
                review: turn.review,
                audioPath: turn.audioPath,
                analysis: turn.analysis,
                saved: turn.saved,
                translation: turn.translation,
                sessionId: turn.sessionId,
                durationMs: turn.durationMs,
                seq: next()
            )
        }
    }

    func upsertingEchoText(id: String, delta: String, allowCreate: Bool = false) -> [Turn] {
        if contains(where: { $0.id == id }) {
            return map { turn in
                guard turn.id == id else { return turn }
                return Turn(
                    id: turn.id,
                    speaker: turn.speaker,
                    text: turn.text + delta,
                    review: turn.review,
                    audioPath: turn.audioPath,
                    analysis: turn.analysis,
                    saved: turn.saved,
                    translation: turn.translation,
                    sessionId: turn.sessionId,
                    durationMs: turn.durationMs,
                    seq: turn.seq
                )
            }
        }
        if allowCreate {
            return self + [Turn(id: id, speaker: .echo, text: delta)]
        }
        return self
    }
}

public enum TurnFlow {
    public static func reduce(
        state: TurnFlowState,
        event: TurnEvent,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        nextId: ((String) -> String)? = nil
    ) -> TurnReduction {
        var seqCounter: Int64 = 0
        let idGen: (String) -> String = nextId ?? { prefix in
            seqCounter += 1
            return "\(prefix)-\(nowMs)-\(seqCounter)"
        }
        var effects: [TurnEffect] = []

        switch event {
        case .pressStart:
            switch state.phase {
            case .idle:
                effects.append(.cancelInFlight)
                let next = beginRecording(state: state, effects: &effects, nextId: idGen)
                return TurnReduction(state: next, effects: effects)
            case .transcribing(let userTurnId):
                effects.append(.cancelInFlight)
                effects.append(.delete(turnId: userTurnId))
                let next = beginRecording(state: state, effects: &effects, nextId: idGen)
                return TurnReduction(state: next, effects: effects)
            case .responding(_, let echoTurnId):
                let settled = interruptResponding(state: state, echoTurnId: echoTurnId, effects: &effects)
                let next = beginRecording(state: settled, effects: &effects, nextId: idGen)
                return TurnReduction(state: next, effects: effects)
            case .recording:
                return TurnReduction(state: state, effects: effects)
            }

        case .armCancel(let armed):
            guard case .recording = state.phase else { return TurnReduction(state: state, effects: effects) }
            var next = state
            next.cancelArmed = armed
            return TurnReduction(state: next, effects: effects)

        case .commitRecording:
            guard case .recording(let userTurnId) = state.phase else {
                return TurnReduction(state: state, effects: effects)
            }
            effects.append(.transcribe(turnId: userTurnId))
            var next = state
            next.phase = .transcribing(userTurnId: userTurnId)
            next.cancelArmed = false
            return TurnReduction(state: next, effects: effects)

        case .cancel:
            guard case .recording(let userTurnId) = state.phase else {
                return TurnReduction(state: state, effects: effects)
            }
            effects.append(.abortCapture)
            effects.append(.delete(turnId: userTurnId))
            var next = state
            next.phase = .idle
            next.cancelArmed = false
            return TurnReduction(state: next, effects: effects)

        case .silentTurn:
            guard case .recording(let userTurnId) = state.phase else {
                return TurnReduction(state: state, effects: effects)
            }
            effects.append(.abortCapture)
            effects.append(.delete(turnId: userTurnId))
            var next = state
            next.phase = .idle
            next.cancelArmed = false
            return TurnReduction(state: next, effects: effects)

        case .captureFailed(let cause):
            guard case .recording(let userTurnId) = state.phase else {
                return TurnReduction(state: state, effects: effects)
            }
            effects.append(.abortCapture)
            effects.append(.delete(turnId: userTurnId))
            effects.append(.notify(message: cause.notice))
            var next = state
            next.phase = .idle
            next.cancelArmed = false
            return TurnReduction(state: next, effects: effects)

        case .transcribed(let userTurnId, let text, let audioPath, let durationMs):
            guard case .transcribing(let activeId) = state.phase, activeId == userTurnId else {
                return TurnReduction(state: state, effects: effects)
            }
            let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty {
                effects.append(.delete(turnId: userTurnId))
                effects.append(.notify(message: "没有听清，请重说"))
                var next = state
                next.phase = .idle
                next.cancelArmed = false
                return TurnReduction(state: next, effects: effects)
            }
            let next = launchUserTurn(
                state: state,
                userTurnId: userTurnId,
                text: trimmed,
                audioPath: audioPath,
                durationMs: durationMs,
                effects: &effects,
                nextId: idGen
            )
            return TurnReduction(state: next, effects: effects)

        case .transcribeFailed(let userTurnId, let notice):
            guard case .transcribing(let activeId) = state.phase, activeId == userTurnId else {
                return TurnReduction(state: state, effects: effects)
            }
            effects.append(.delete(turnId: userTurnId))
            if !notice.isBlank { effects.append(.notify(message: notice)) }
            var next = state
            next.phase = .idle
            next.cancelArmed = false
            return TurnReduction(state: next, effects: effects)

        case .textTurn(let rawText):
            let trimmed = rawText.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { return TurnReduction(state: state, effects: effects) }
            let base: TurnFlowState
            switch state.phase {
            case .idle:
                effects.append(.cancelInFlight)
                effects.append(.stopPlayback)
                base = state
            case .recording:
                return TurnReduction(state: state, effects: [])
            case .transcribing(let userTurnId):
                effects.append(.cancelInFlight)
                effects.append(.delete(turnId: userTurnId))
                var cleared = state
                cleared.phase = .idle
                base = cleared
            case .responding(_, let echoTurnId):
                base = interruptResponding(state: state, echoTurnId: echoTurnId, effects: &effects)
            }
            let next = launchUserTurn(
                state: base,
                userTurnId: idGen("user"),
                text: trimmed,
                audioPath: nil,
                durationMs: 0,
                effects: &effects,
                nextId: idGen
            )
            return TurnReduction(state: next, effects: effects)

        case .requestOpening:
            guard state.phase == .idle, state.turns.isEmpty else {
                return TurnReduction(state: state, effects: effects)
            }
            let echoId = idGen("echo")
            effects.append(.cancelInFlight)
            effects.append(.stopPlayback)
            effects.append(.requestReply(userTurnId: nil, echoTurnId: echoId))
            var next = state
            next.phase = .responding(userTurnId: nil, echoTurnId: echoId)
            next.cancelArmed = false
            next.failedReplyTurnId = nil
            next.createdEchoTurnId = nil
            return TurnReduction(state: next, effects: effects)

        case .assistantDelta(let echoTurnId, let delta):
            guard case .responding(_, let activeEchoId) = state.phase,
                  activeEchoId == echoTurnId,
                  !delta.isEmpty else {
                return TurnReduction(state: state, effects: effects)
            }
            let allowCreate = state.createdEchoTurnId != echoTurnId
            let updated = state.turns.upsertingEchoText(id: echoTurnId, delta: delta, allowCreate: allowCreate)
            var next = state
            next.turns = updated
            if updated.contains(where: { $0.id == echoTurnId }) {
                next.createdEchoTurnId = echoTurnId
            }
            return TurnReduction(state: next, effects: effects)

        case .replyComplete(let echoTurnId):
            guard case .responding(_, let activeEchoId) = state.phase, activeEchoId == echoTurnId else {
                return TurnReduction(state: state, effects: effects)
            }
            var next = state
            next.phase = .idle
            next.cancelArmed = false
            next.createdEchoTurnId = nil
            if let echo = state.turns.first(where: { $0.id == echoTurnId }), !echo.text.isBlank {
                effects.append(.persist(turn: echo, isNew: true))
                next.failedReplyTurnId = nil
            } else {
                next.turns = state.turns.filter { $0.id != echoTurnId }
            }
            return TurnReduction(state: next, effects: effects)

        case .replyFailed(let userTurnId, let echoTurnId, let notice):
            guard case .responding(let phaseUserId, let activeEchoId) = state.phase, activeEchoId == echoTurnId else {
                return TurnReduction(state: state, effects: effects)
            }
            if !notice.isBlank { effects.append(.notify(message: notice)) }
            var next = state
            next.phase = .idle
            next.cancelArmed = false
            next.createdEchoTurnId = nil
            if let echo = state.turns.first(where: { $0.id == echoTurnId }), !echo.text.isBlank {
                effects.append(.persist(turn: echo, isNew: true))
                next.failedReplyTurnId = nil
            } else {
                next.turns = state.turns.filter { $0.id != echoTurnId }
                next.failedReplyTurnId = userTurnId ?? phaseUserId
            }
            return TurnReduction(state: next, effects: effects)

        case .retryReply(let userTurnId):
            guard let userTurn = state.turns.first(where: {
                $0.id == userTurnId && $0.speaker == .user && !$0.text.isBlank
            }) else {
                return TurnReduction(state: state, effects: effects)
            }
            if case .recording = state.phase {
                return TurnReduction(state: state, effects: effects)
            }
            let base: TurnFlowState
            switch state.phase {
            case .idle:
                base = state
            case .transcribing(let activeUserId):
                effects.append(.cancelInFlight)
                effects.append(.delete(turnId: activeUserId))
                var cleared = state
                cleared.phase = .idle
                cleared.createdEchoTurnId = nil
                base = cleared
            case .responding(_, let echoTurnId):
                base = interruptResponding(state: state, echoTurnId: echoTurnId, effects: &effects)
            case .recording:
                base = state
            }
            let echoId = idGen("echo")
            effects.append(.requestReply(userTurnId: userTurn.id, echoTurnId: echoId))
            var next = base
            next.phase = .responding(userTurnId: userTurn.id, echoTurnId: echoId)
            next.failedReplyTurnId = nil
            next.cancelArmed = false
            next.createdEchoTurnId = nil
            return TurnReduction(state: next, effects: effects)

        case .stopResponding:
            switch state.phase {
            case .transcribing(let userTurnId):
                effects.append(.cancelInFlight)
                effects.append(.delete(turnId: userTurnId))
                var next = state
                next.phase = .idle
                next.cancelArmed = false
                next.createdEchoTurnId = nil
                return TurnReduction(state: next, effects: effects)
            case .responding(_, let echoTurnId):
                let next = interruptResponding(state: state, echoTurnId: echoTurnId, effects: &effects)
                return TurnReduction(state: next, effects: effects)
            case .idle, .recording:
                effects.append(.cancelInFlight)
                effects.append(.stopPlayback)
                return TurnReduction(state: state, effects: effects)
            }

        case .analysisDone(let turnId, let review, let vocab):
            if !vocab.isEmpty {
                effects.append(.learnVocab(turnId: turnId, cards: vocab))
            }
            let next = markTurn(state: state, turnId: turnId, effects: &effects) { t in
                Turn(
                    id: t.id, speaker: t.speaker, text: t.text, review: review,
                    audioPath: t.audioPath, analysis: .ready, saved: t.saved,
                    translation: t.translation, sessionId: t.sessionId,
                    durationMs: t.durationMs, seq: t.seq
                )
            }
            return TurnReduction(state: next, effects: effects)

        case .analysisFailed(let turnId):
            let next = markTurn(state: state, turnId: turnId, effects: &effects) { t in
                Turn(
                    id: t.id, speaker: t.speaker, text: t.text, review: t.review,
                    audioPath: t.audioPath, analysis: .failed, saved: t.saved,
                    translation: t.translation, sessionId: t.sessionId,
                    durationMs: t.durationMs, seq: t.seq
                )
            }
            return TurnReduction(state: next, effects: effects)

        case .retryAnalysis(let turnId):
            guard let turn = state.turns.first(where: { $0.id == turnId && !$0.text.isBlank }) else {
                return TurnReduction(state: state, effects: effects)
            }
            effects.append(.analyze(turnId: turn.id, text: turn.text))
            let next = markTurn(state: state, turnId: turn.id, effects: &effects) { t in
                Turn(
                    id: t.id, speaker: t.speaker, text: t.text, review: t.review,
                    audioPath: t.audioPath, analysis: .pending, saved: t.saved,
                    translation: t.translation, sessionId: t.sessionId,
                    durationMs: t.durationMs, seq: t.seq
                )
            }
            return TurnReduction(state: next, effects: effects)

        case .translationDone(let turnId, let translation):
            let next = markTurn(state: state, turnId: turnId, effects: &effects) { t in
                Turn(
                    id: t.id, speaker: t.speaker, text: t.text, review: t.review,
                    audioPath: t.audioPath, analysis: t.analysis, saved: t.saved,
                    translation: translation, sessionId: t.sessionId,
                    durationMs: t.durationMs, seq: t.seq
                )
            }
            return TurnReduction(state: next, effects: effects)
        }
    }

    private static func beginRecording(
        state: TurnFlowState,
        effects: inout [TurnEffect],
        nextId: (String) -> String
    ) -> TurnFlowState {
        let id = nextId("user")
        effects.append(.stopPlayback)
        effects.append(.startCapture(turnId: id))
        var next = state
        next.phase = .recording(userTurnId: id)
        next.cancelArmed = false
        next.createdEchoTurnId = nil
        return next
    }

    private static func launchUserTurn(
        state: TurnFlowState,
        userTurnId: String,
        text: String,
        audioPath: String?,
        durationMs: Int64,
        effects: inout [TurnEffect],
        nextId: (String) -> String
    ) -> TurnFlowState {
        let userTurn = Turn(
            id: userTurnId,
            speaker: .user,
            text: text,
            audioPath: audioPath,
            analysis: .pending,
            durationMs: durationMs
        )
        let echoId = nextId("echo")
        effects.append(.persist(turn: userTurn, isNew: true))
        effects.append(.analyze(turnId: userTurnId, text: text))
        effects.append(.requestReply(userTurnId: userTurnId, echoTurnId: echoId))
        var next = state
        next.phase = .responding(userTurnId: userTurnId, echoTurnId: echoId)
        next.turns = state.turns + [userTurn]
        next.cancelArmed = false
        next.failedReplyTurnId = nil
        next.createdEchoTurnId = nil
        return next
    }

    private static func interruptResponding(
        state: TurnFlowState,
        echoTurnId: String,
        effects: inout [TurnEffect]
    ) -> TurnFlowState {
        effects.append(.cancelInFlight)
        effects.append(.stopPlayback)
        var next = state
        next.phase = .idle
        next.cancelArmed = false
        next.createdEchoTurnId = nil
        if let echo = state.turns.first(where: { $0.id == echoTurnId }), !echo.text.isBlank {
            effects.append(.persist(turn: echo, isNew: true))
        } else {
            next.turns = state.turns.filter { $0.id != echoTurnId }
        }
        return next
    }

    private static func markTurn(
        state: TurnFlowState,
        turnId: String,
        effects: inout [TurnEffect],
        transform: (Turn) -> Turn
    ) -> TurnFlowState {
        guard let turn = state.turns.first(where: { $0.id == turnId }) else { return state }
        let updated = transform(turn)
        effects.append(.persist(turn: updated, isNew: false))
        var next = state
        next.turns = state.turns.map { $0.id == turnId ? updated : $0 }
        return next
    }
}
