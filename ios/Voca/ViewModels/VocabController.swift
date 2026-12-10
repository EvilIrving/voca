import Combine
import Foundation

/// 生词与语块本控制器：订阅本地数据库变更并通过串行写队列保证快速点选、撤销与盲测掌握度更新不竞争。
@MainActor
public final class VocabController: ObservableObject {
    @Published public private(set) var vocab: [VocabCard] = []

    private let store: SessionStore
    private let onNotice: @MainActor (String) -> Void

    private var observeTask: Task<Void, Never>?
    private var writeTail: Task<Void, Never>?
    private var turnVocabCache: [String: [VocabCard]] = [:]

    public init(
        store: SessionStore,
        onNotice: @escaping @MainActor (String) -> Void = { _ in }
    ) {
        self.store = store
        self.onNotice = onNotice
        startObserving()
    }

    deinit {
        observeTask?.cancel()
        writeTail?.cancel()
    }

    public func load() {
        enqueueWrite { [weak self] in
            guard let self else { return }
            let cards = await self.store.loadVocab()
            self.vocab = cards
        }
    }

    public func loadNow() async -> [VocabCard] {
        let cards = await store.loadVocab()
        vocab = cards
        return cards
    }

    /// 缓存某轮分析提取出的候选语块卡片，并同步入库供复习回流使用。
    public func addFromTurn(turnId: String, cards: [VocabCard]) {
        let clean = cards.filter { !$0.word.isBlank }
        guard !clean.isEmpty else { return }
        turnVocabCache[turnId] = clean
        record(clean)
    }

    public func cachedCards(forTurn turnId: String) -> [VocabCard] {
        turnVocabCache[turnId] ?? []
    }

    public func record(_ cards: [VocabCard]) {
        let clean = cards.filter { !$0.word.isBlank }
        guard !clean.isEmpty else { return }
        enqueueWrite { [weak self] in
            guard let self else { return }
            await self.store.recordVocab(clean)
        }
    }

    public func save(_ card: VocabCard) {
        guard !card.word.isBlank else { return }
        record([card])
    }

    /// 把用户某轮的评测推荐语块（或整句地道改写）收入生词库。
    public func saveFromTurn(_ turn: Turn) {
        if let cached = turnVocabCache[turn.id], !cached.isEmpty {
            record(cached)
            onNotice("已收进生词本")
            return
        }
        if let review = turn.review {
            let chunkCards = review.chunks
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
                .map { chunk in
                    let example = review.rewrites.first?.text ?? turn.text
                    return VocabCard(
                        id: chunk.lowercased(),
                        word: chunk,
                        phonetic: "",
                        meaning: "",
                        example: example,
                        highlight: AnalysisReportParser.highlightOf(nil, word: chunk, example: example),
                        repeats: 1
                    )
                }
            if !chunkCards.isEmpty {
                record(chunkCards)
                onNotice("已收进生词本")
                return
            }
            if let idiomatic = review.rewrites.first {
                let card = VocabCard(
                    id: idiomatic.text.lowercased(),
                    word: idiomatic.text,
                    phonetic: "",
                    meaning: idiomatic.gloss.withoutAnnotation(),
                    example: idiomatic.text,
                    highlight: idiomatic.text,
                    repeats: 1
                )
                record([card])
                onNotice("已收进生词本")
                return
            }
        }
        let text = turn.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        let card = VocabCard(
            id: text.lowercased(),
            word: text,
            phonetic: "",
            meaning: (turn.translation ?? "").withoutAnnotation(),
            example: text,
            highlight: text,
            repeats: 1
        )
        record([card])
        onNotice("已收进生词本")
    }

    /// 点击气泡动作条上的 `+ chunk` 芯片一键收藏单条语块。
    public func quickSaveChunk(_ chunk: String, from turn: Turn?) {
        let trimmed = chunk.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        if let turnId = turn?.id,
           let matched = turnVocabCache[turnId]?.first(where: { $0.word.caseInsensitiveCompare(trimmed) == .orderedSame }) {
            record([matched])
            onNotice("已收藏「\(matched.word)」")
            return
        }
        let example = turn?.review?.rewrites.first?.text ?? turn?.text ?? trimmed
        let card = VocabCard(
            id: trimmed.lowercased(),
            word: trimmed,
            phonetic: "",
            meaning: "",
            example: example,
            highlight: AnalysisReportParser.highlightOf(nil, word: trimmed, example: example),
            repeats: 1
        )
        record([card])
        onNotice("已收藏「\(trimmed)」")
    }

    public func recordRecall(word: String, mastery: VocabMastery) {
        let trimmed = word.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        enqueueWrite { [weak self] in
            guard let self else { return }
            await self.store.recordVocabRecall(word: trimmed, mastery: mastery)
        }
    }

    public func remove(word: String) {
        let trimmed = word.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        vocab.removeAll { $0.word.caseInsensitiveCompare(trimmed) == .orderedSame }
        enqueueWrite { [weak self] in
            guard let self else { return }
            await self.store.deleteVocab(word: trimmed)
        }
    }

    public func restore(_ card: VocabCard) {
        enqueueWrite { [weak self] in
            guard let self else { return }
            await self.store.restoreVocab(card)
        }
    }

    public func clearTurnCache(turnId: String? = nil) {
        if let turnId {
            turnVocabCache.removeValue(forKey: turnId)
        } else {
            turnVocabCache.removeAll()
        }
    }

    // MARK: - Private Helpers

    private func startObserving() {
        observeTask = Task { [weak self] in
            guard let self else { return }
            let stream = self.store.observeVocab()
            for await snapshot in stream {
                if Task.isCancelled { break }
                self.vocab = snapshot
            }
        }
    }

    private func enqueueWrite(_ operation: @escaping @MainActor () async -> Void) {
        let previous = writeTail
        writeTail = Task { @MainActor in
            await previous?.value
            await operation()
        }
    }
}
