import Foundation

/// 多供应商语音识别自动回退：空语音（`.empty`）表示未说清，不触发回退；服务故障时切到下一家。
public final class FallbackSpeechTranscriber: SpeechTranscriber, @unchecked Sendable {
    private let candidates: [(label: String, transcriber: SpeechTranscriber)]

    public init(candidates: [(String, SpeechTranscriber)]) {
        self.candidates = candidates.map { (label: $0.0, transcriber: $0.1) }
    }

    public func transcribe(_ audio: RecordedAudio) async -> TranscribeOutcome {
        guard !candidates.isEmpty else { return .failed(ProviderFault.asrFailed) }
        var lastFailure: TranscribeOutcome?
        for (index, item) in candidates.enumerated() {
            if Task.isCancelled { return .failed(ProviderFault.asrInterrupted) }
            let outcome = await item.transcriber.transcribe(audio)
            switch outcome {
            case .done, .empty:
                return outcome
            case .failed(let notice):
                lastFailure = outcome
                if index + 1 < candidates.count {
                    let next = candidates[index + 1]
                    DiagLog.w("ASR", "fallback from=\(item.label) to=\(next.label) notice=\(notice)")
                }
            }
        }
        return lastFailure ?? .failed(ProviderFault.asrFailed)
    }
}

/// 多供应商文本引擎自动回退：
/// 流式回复一旦吐出首个增量字符即锁定当前供应商，避免半句切换导致文本错乱；
/// 吐字前的失败以及分析、译文、取名、记忆任务均按顺序回退。
public final class FallbackTurnAnalyzer: TurnAnalyzer, @unchecked Sendable {
    private static let unconfiguredNotice = "未配置文本模型"
    private let candidates: [(label: String, analyzer: TurnAnalyzer)]

    public init(candidates: [(String, TurnAnalyzer)]) {
        self.candidates = candidates.map { (label: $0.0, analyzer: $0.1) }
    }

    public func streamReply(
        systemPrompt: String,
        history: [DialogueMessage],
        onDelta: @escaping @Sendable (String) async -> Void
    ) async -> DialogueOutcome {
        guard !candidates.isEmpty else { return .failed(Self.unconfiguredNotice) }
        var lastFailure: DialogueOutcome?
        for (index, item) in candidates.enumerated() {
            if Task.isCancelled { return .failed("") }
            let emittedFlag = LockedBool()
            let outcome = await item.analyzer.streamReply(systemPrompt: systemPrompt, history: history) { delta in
                if !delta.isEmpty { emittedFlag.setTrue() }
                await onDelta(delta)
            }
            switch outcome {
            case .done:
                return outcome
            case .failed(let notice):
                if emittedFlag.value { return outcome }
                lastFailure = outcome
                if index + 1 < candidates.count {
                    let next = candidates[index + 1]
                    DiagLog.w("LLM", "fallback op=streamReply from=\(item.label) to=\(next.label) notice=\(notice)")
                }
            }
        }
        return lastFailure ?? .failed(Self.unconfiguredNotice)
    }

    public func analyzeOutcome(text: String, turnId: String, context: String?) async -> AnalysisOutcome {
        guard !text.isBlank, !candidates.isEmpty else { return .failed("") }
        var lastFailure: AnalysisOutcome?
        for (index, item) in candidates.enumerated() {
            if Task.isCancelled { return .failed("") }
            let outcome = await item.analyzer.analyzeOutcome(text: text, turnId: turnId, context: context)
            switch outcome {
            case .done:
                return outcome
            case .failed(let notice):
                lastFailure = outcome
                if index + 1 < candidates.count {
                    let next = candidates[index + 1]
                    DiagLog.w("LLM", "fallback op=analyze from=\(item.label) to=\(next.label) notice=\(notice)")
                }
            }
        }
        return lastFailure ?? .failed("")
    }

    public func translate(text: String) async -> String? {
        guard !text.isBlank else { return nil }
        return await tryNonEmpty(op: "translate") { await $0.translate(text: text) }
    }

    public func name(transcript: String) async -> String? {
        guard !transcript.isBlank else { return nil }
        return await tryNonEmpty(op: "name") { await $0.name(transcript: transcript) }
    }

    public func memorize(memory: String, material: String) async -> String? {
        guard !material.isBlank else { return nil }
        return await tryNonEmpty(op: "memorize") { await $0.memorize(memory: memory, material: material) }
    }

    private func tryNonEmpty(op: String, call: (TurnAnalyzer) async -> String?) async -> String? {
        for (index, item) in candidates.enumerated() {
            if Task.isCancelled { return nil }
            if let result = await call(item.analyzer), !result.isBlank {
                return result
            }
            if index + 1 < candidates.count {
                let next = candidates[index + 1]
                DiagLog.w("LLM", "fallback op=\(op) from=\(item.label) to=\(next.label)")
            }
        }
        return nil
    }
}

/// 多供应商语音合成自动回退：
/// 尚未吐出任何音频块前缓存在途文本，若主路失败则无感切换到下一家整段补播；一旦吐出首块音频即锁定当次音色。
public final class FallbackSpeechSynthesizer: SpeechSynthesizer, @unchecked Sendable {
    private let candidates: [(label: String, synthesizer: SpeechSynthesizer)]

    public init(candidates: [(String, SpeechSynthesizer)]) {
        self.candidates = candidates.map { (label: $0.0, synthesizer: $0.1) }
    }

    public func synthesize(
        text: String,
        onAudio: @escaping @Sendable (Data) async -> Void
    ) async -> TtsResult {
        guard !candidates.isEmpty else { return .failed(ProviderFault.ttsFailed) }
        var lastFailure: TtsResult?
        for (index, item) in candidates.enumerated() {
            if Task.isCancelled { return .done }
            let emitted = LockedBool()
            let outcome = await item.synthesizer.synthesize(text: text) { chunk in
                if !chunk.isEmpty { emitted.setTrue() }
                await onAudio(chunk)
            }
            switch outcome {
            case .done:
                return .done
            case .failed(let notice):
                if emitted.value { return outcome }
                lastFailure = outcome
                if index + 1 < candidates.count {
                    let next = candidates[index + 1]
                    DiagLog.w("TTS", "fallback op=synthesize from=\(item.label) to=\(next.label) notice=\(notice)")
                }
            }
        }
        return lastFailure ?? .failed(ProviderFault.ttsFailed)
    }

    public func openStream(onAudio: @escaping @Sendable (Data) async -> Void) -> StreamingTtsSession {
        if candidates.isEmpty {
            return EmptyFailedTtsSession()
        }
        if candidates.count == 1 {
            return candidates[0].synthesizer.openStream(onAudio: onAudio)
        }
        return FallbackStreamingTtsSession(candidates: candidates, onAudio: onAudio)
    }
}

private final class EmptyFailedTtsSession: StreamingTtsSession, @unchecked Sendable {
    func pushText(_ delta: String) async {}
    func finish() async -> TtsResult { .failed(ProviderFault.ttsFailed) }
    func cancel() {}
}

private final class FallbackStreamingTtsSession: StreamingTtsSession, @unchecked Sendable {
    private let candidates: [(label: String, synthesizer: SpeechSynthesizer)]
    private let onAudio: @Sendable (Data) async -> Void
    private let lock = NSLock()

    private var emitted = false
    private var cancelled = false
    private var bufferedText = ""
    private var primarySession: StreamingTtsSession?
    private var activeFallbackTask: Task<TtsResult, Never>?

    init(
        candidates: [(label: String, synthesizer: SpeechSynthesizer)],
        onAudio: @escaping @Sendable (Data) async -> Void
    ) {
        self.candidates = candidates
        self.onAudio = onAudio
        self.primarySession = candidates[0].synthesizer.openStream { [weak self] chunk in
            guard let self else { return }
            let shouldEmit = self.lock.withLock { () -> Bool in
                if self.cancelled { return false }
                if !chunk.isEmpty && !self.emitted {
                    self.emitted = true
                    self.bufferedText.removeAll(keepingCapacity: false)
                }
                return true
            }
            if shouldEmit {
                await onAudio(chunk)
            }
        }
    }

    func pushText(_ delta: String) async {
        let sessionToPush: StreamingTtsSession? = lock.withLock {
            if cancelled { return nil }
            if !emitted && !delta.isEmpty {
                bufferedText += delta
            }
            return primarySession
        }
        await sessionToPush?.pushText(delta)
    }

    func finish() async -> TtsResult {
        let (isCancelled, primary): (Bool, StreamingTtsSession?) = lock.withLock {
            (cancelled, primarySession)
        }
        if isCancelled {
            primary?.cancel()
            return .done
        }

        let primaryOutcome: TtsResult
        if let primary {
            primaryOutcome = await primary.finish()
        } else {
            primaryOutcome = .failed(ProviderFault.ttsFailed)
        }

        let (nowCancelled, alreadyEmitted, snapshot): (Bool, Bool, String) = lock.withLock {
            let text = bufferedText
            bufferedText.removeAll(keepingCapacity: false)
            return (cancelled, emitted, text)
        }
        if nowCancelled { return .done }
        guard case .failed(let initialNotice) = primaryOutcome else { return .done }
        if alreadyEmitted || snapshot.isBlank { return primaryOutcome }

        var prevLabel = candidates[0].label
        var lastFailure: TtsResult = .failed(initialNotice)

        for index in 1..<candidates.count {
            if lock.withLock({ cancelled }) { return .done }
            let next = candidates[index]
            if case .failed(let notice) = lastFailure {
                DiagLog.w("TTS", "fallback op=openStream from=\(prevLabel) to=\(next.label) notice=\(notice)")
            }
            let nextEmitted = LockedBool()
            let task = Task<TtsResult, Never> { [onAudio] in
                await next.synthesizer.synthesize(text: snapshot) { chunk in
                    if self.lock.withLock({ self.cancelled }) { return }
                    if !chunk.isEmpty { nextEmitted.setTrue() }
                    await onAudio(chunk)
                }
            }
            lock.withLock {
                activeFallbackTask = task
                if cancelled { task.cancel() }
            }
            let outcome = await task.value
            lock.withLock { activeFallbackTask = nil }
            if lock.withLock({ cancelled }) { return .done }
            switch outcome {
            case .done:
                return .done
            case .failed:
                if nextEmitted.value { return outcome }
                lastFailure = outcome
                prevLabel = next.label
            }
        }
        return lastFailure
    }

    func cancel() {
        let (primary, fallback): (StreamingTtsSession?, Task<TtsResult, Never>?) = lock.withLock {
            if cancelled { return (nil, nil) }
            cancelled = true
            bufferedText.removeAll(keepingCapacity: false)
            let p = primarySession
            let f = activeFallbackTask
            activeFallbackTask = nil
            return (p, f)
        }
        primary?.cancel()
        fallback?.cancel()
    }
}

private final class LockedBool: @unchecked Sendable {
    private let lock = NSLock()
    private var flag = false

    func setTrue() {
        lock.withLock { flag = true }
    }

    var value: Bool {
        lock.withLock { flag }
    }
}
