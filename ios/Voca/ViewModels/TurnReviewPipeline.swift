import Foundation

/// 异步评测归宿分流：仍在当前屏幕上的轮次走状态机即时更新，已切走会话的轮次直接落库。
public enum AnalysisRoute: Hashable, Sendable {
    case flow
    case store
}

public func analysisRoute(turns: [Turn], turnId: String) -> AnalysisRoute {
    turns.contains(where: { $0.id == turnId }) ? .flow : .store
}

/// 从当前会话轮次提取紧邻在 `userTurnId` 之前的一句助手发言，作为本轮语法与表达改写的上下文。
public func previousAssistantText(turns: [Turn], userTurnId: String) -> String? {
    guard let idx = turns.lastIndex(where: { $0.id == userTurnId }), idx > 0 else { return nil }
    for cursor in stride(from: idx - 1, through: 0, by: -1) {
        let candidate = turns[cursor]
        if candidate.speaker == .echo {
            let trimmed = candidate.text.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? nil : trimmed
        }
    }
    return nil
}

/// 从当前会话轮次构建发给文本模型的对话历史，截至指定 `userTurnId`（含）。
public func dialogueHistoryUpTo(turns: [Turn], userTurnId: String?) -> [DialogueMessage] {
    let slice: ArraySlice<Turn>
    if let userTurnId, let idx = turns.lastIndex(where: { $0.id == userTurnId }) {
        slice = turns[...idx]
    } else {
        slice = turns[...]
    }
    return slice.compactMap { turn in
        let trimmed = turn.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        return DialogueMessage(
            role: turn.speaker == .user ? "user" : "assistant",
            content: trimmed
        )
    }
}

/// 最近若干轮用户 16 kHz 上行音频的内存缓存（供「重新分析」时复评声学发音，避免把大块临时 PCM 写入数据库）。
public final class TurnUplinkCache: @unchecked Sendable {
    private let lock = NSLock()
    private let maxEntries: Int
    private var order: [String] = []
    private var entries: [String: Data] = [:]

    public init(maxEntries: Int = 16) {
        self.maxEntries = max(1, maxEntries)
    }

    public func put(turnId: String, pcm16k: Data) {
        guard !turnId.isBlank, !pcm16k.isEmpty else { return }
        lock.withLock {
            if entries[turnId] == nil {
                order.append(turnId)
            }
            entries[turnId] = pcm16k
            while order.count > maxEntries {
                let oldest = order.removeFirst()
                entries.removeValue(forKey: oldest)
            }
        }
    }

    public func get(turnId: String) -> Data? {
        lock.withLock { entries[turnId] }
    }

    public func remove(turnId: String) {
        lock.withLock {
            entries.removeValue(forKey: turnId)
            order.removeAll { $0 == turnId }
        }
    }

    public func clear() {
        lock.withLock {
            entries.removeAll()
            order.removeAll()
        }
    }
}

public struct PronunciationOutcome: Hashable, Sendable {
    public let review: PronunciationReview?
    public let failure: AssessFailure?

    public init(review: PronunciationReview? = nil, failure: AssessFailure? = nil) {
        self.review = review
        self.failure = failure
    }
}

public struct TurnReviewOutcome: Hashable, Sendable {
    public let review: Review?
    public let vocab: [VocabCard]
    public let analysisFailureNotice: String?
    public let pronunciationFailure: AssessFailure?

    public init(
        review: Review?,
        vocab: [VocabCard],
        analysisFailureNotice: String? = nil,
        pronunciationFailure: AssessFailure? = nil
    ) {
        self.review = review
        self.vocab = vocab
        self.analysisFailureNotice = analysisFailureNotice
        self.pronunciationFailure = pronunciationFailure
    }
}

/// 单轮文本分析与声学发音评测并行流水线：
/// 两路同时起飞，缩短评测抽屉亮起时间；若文本分析失败则立即取消在途发音评测并上报故障；
/// 分析成功后结合本机 `CoreLexicon` 排序推荐生词/语块，合并声学评分输出完整 `Review`。
public enum TurnReviewPipeline {
    private static let tag = "TurnReviewPipeline"
    public static let defaultLocale = "en-US"

    public static func evaluateTurn(
        text: String,
        turnId: String,
        context: String?,
        pcm16k: Data?,
        analyzer: TurnAnalyzer,
        assessor: SpeechAssessor?,
        locale: String = defaultLocale,
        lexicon: CoreLexicon = .empty,
        academicIntent: Bool = false
    ) async -> TurnReviewOutcome {
        let shouldAssess = (assessor != nil) && (pcm16k?.isEmpty == false)
        let pronTask: Task<PronunciationOutcome, Never>? = shouldAssess ? Task {
            await assessPronunciation(
                pcm16k: pcm16k ?? Data(),
                referenceText: text,
                assessor: assessor,
                locale: locale
            )
        } : nil

        let analysisOutcome = await analyzer.analyzeOutcome(text: text, turnId: turnId, context: context)
        switch analysisOutcome {
        case .failed(let notice):
            pronTask?.cancel()
            return TurnReviewOutcome(
                review: nil,
                vocab: [],
                analysisFailureNotice: notice.isBlank ? nil : notice,
                pronunciationFailure: nil
            )

        case .done(let analysis):
            let pronOutcome = await pronTask?.value ?? PronunciationOutcome()
            let rankedVocab = lexicon.rankAnalysisVocab(analysis.vocab, academicIntent: academicIntent)
            let mergedReview = Review(
                original: analysis.review.original,
                grammar: analysis.review.grammar,
                pronunciation: pronOutcome.review ?? analysis.review.pronunciation,
                rewrites: analysis.review.rewrites,
                chunks: analysis.review.chunks
            )
            return TurnReviewOutcome(
                review: mergedReview,
                vocab: rankedVocab,
                analysisFailureNotice: nil,
                pronunciationFailure: pronOutcome.failure
            )
        }
    }

    /// 独立声学发音评测：同时供主对话评测流水线与抽屉改写句跟读共用。
    public static func assessPronunciation(
        pcm16k: Data,
        referenceText: String?,
        assessor: SpeechAssessor?,
        locale: String = defaultLocale
    ) async -> PronunciationOutcome {
        guard let assessor, !pcm16k.isEmpty else {
            return PronunciationOutcome()
        }
        let trimmedRef = referenceText?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let usableRef: String? = scorableText(trimmedRef) ? trimmedRef : nil
        if assessor.requiresReferenceText && usableRef == nil {
            return PronunciationOutcome()
        }

        let start = Date()
        let outcome = await assessor.assess(
            pcm16k: pcm16k,
            referenceText: usableRef,
            locale: locale.isBlank ? defaultLocale : locale
        )
        let durationMs = max(0, Int64(Date().timeIntervalSince(start) * 1_000))

        switch outcome {
        case .scored(let result):
            Telemetry.recordTiming(stage: "assessor", durationMs: durationMs, ok: true)
            let review = buildPronunciationReview(result)
            return PronunciationOutcome(review: review, failure: nil)

        case .failed(let failure):
            Telemetry.recordTiming(stage: "assessor", durationMs: durationMs, ok: false, errorKind: failure.rawValue)
            DiagLog.w(Self.tag, "assess failed", fields: ["failure": failure.rawValue])
            return PronunciationOutcome(review: nil, failure: failure)
        }
    }

    public static func buildPronunciationReview(_ result: AssessResult) -> PronunciationReview? {
        let rawTotal = result.total ?? result.accuracy
        guard let rawTotal else { return nil }
        let score = max(0, min(100, Int(rawTotal.rounded())))
        let accuracy = result.accuracy.map { max(0, min(100, Int($0.rounded()))) }
        let fluency = result.fluency.map { max(0, min(100, Int($0.rounded()))) }
        let prosody = result.prosody.map { max(0, min(100, Int($0.rounded()))) }

        var parts: [String] = []
        if let accuracy { parts.append("准确 \(accuracy)") }
        if let fluency { parts.append("流利 \(fluency)") }
        if let prosody { parts.append("韵律 \(prosody)") }
        let note = parts.isEmpty ? "发音综合 \(score) 分" : parts.joined(separator: " · ")

        return PronunciationReview(
            score: score,
            note: note,
            phonemes: result.issues,
            accuracy: accuracy,
            fluency: fluency,
            prosody: prosody,
            words: result.words
        )
    }
}
