import Foundation

/// 会话、轮次、生词、全局记忆与模型目录缓存的本机存储层，全部留在设备上。
public final class SessionStore: @unchecked Sendable {
    public static let globalMemoryId = "global"
    public static let unnamedWindowMs: Int64 = 24 * 60 * 60 * 1_000

    public let db: VocaDatabase
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()
    private let observerLock = NSLock()
    private var sessionContinuations: [UUID: AsyncStream<[SessionRecord]>.Continuation] = [:]
    private var vocabContinuations: [UUID: AsyncStream<[VocabCard]>.Continuation] = [:]

    public init(db: VocaDatabase) {
        self.db = db
    }

    // MARK: - Turns

    public func loadTurns() async -> [Turn] {
        (try? await db.allTurns().compactMap(Self.toTurn)) ?? []
    }

    public func loadSessionTurns(sessionId: String) async -> [Turn] {
        let bySession = (try? await db.turnsBySession(sessionId).compactMap(Self.toTurn)) ?? []
        if !bySession.isEmpty { return bySession }
        guard let session = try? await db.sessionById(sessionId) else { return [] }
        return (try? await db.turnsBetween(since: session.startedAt, until: session.endedAt).compactMap(Self.toTurn)) ?? []
    }

    public func transcript(sessionId: String) async -> [Turn] {
        await loadSessionTurns(sessionId: sessionId)
    }

    public func loadUserTexts() async -> [String] {
        (try? await db.userTexts()) ?? []
    }

    public func turnsSince(sinceMs: Int64, untilMs: Int64 = SessionStore.nowMs()) async -> [Turn] {
        (try? await db.turnsBetween(since: sinceMs, until: untilMs).compactMap(Self.toTurn)) ?? []
    }

    public func insertTurn(_ turn: Turn, createdAt: Int64 = SessionStore.nowMs()) async {
        let row = toRow(turn, createdAt: createdAt)
        _ = try? await db.insertTurnIfAbsent(row)
    }

    /// 只更新仍在库里的轮次：轮次已删除时返回 false 而不复活。
    @discardableResult
    public func updateTurn(_ turn: Turn) async -> Bool {
        let row = toRow(turn)
        let changed = (try? await db.updateTurn(
            id: row.id,
            speaker: row.speaker,
            text: row.text,
            reviewJson: row.reviewJson,
            audioPath: row.audioPath,
            translation: row.translation,
            sessionId: row.sessionId,
            durationMs: row.durationMs
        )) ?? 0
        return changed > 0
    }

    public func setSaved(turnId: String, saved: Bool) async {
        try? await db.setTurnSaved(id: turnId, saved: saved)
    }

    @discardableResult
    public func saveReview(turnId: String, review: Review) async -> Bool {
        guard let row = try? await db.turnById(turnId) else { return false }
        let reviewJson = encodeReview(review)
        let changed = (try? await db.updateTurn(
            id: row.id,
            speaker: row.speaker,
            text: row.text,
            reviewJson: reviewJson,
            audioPath: row.audioPath,
            translation: row.translation,
            sessionId: row.sessionId,
            durationMs: row.durationMs
        )) ?? 0
        return changed > 0
    }

    public func deleteTurn(turnId: String) async {
        try? await db.deleteTurn(id: turnId)
    }

    // MARK: - Sessions

    public func observeSessions() -> AsyncStream<[SessionRecord]> {
        let id = UUID()
        return AsyncStream { continuation in
            observerLock.lock()
            sessionContinuations[id] = continuation
            observerLock.unlock()

            Task { [weak self] in
                guard let self else { return }
                let initial = await self.loadAllSessionRecords()
                continuation.yield(initial)
            }

            continuation.onTermination = { [weak self] _ in
                guard let self else { return }
                self.observerLock.lock()
                self.sessionContinuations.removeValue(forKey: id)
                self.observerLock.unlock()
            }
        }
    }

    public func loadAllSessionRecords() async -> [SessionRecord] {
        (try? await db.allSessions().map(Self.toRecord)) ?? []
    }

    public func loadSessions(now: Int64 = SessionStore.nowMs()) async -> [SessionGroup] {
        let records = await loadAllSessionRecords()
        return groupSessions(records, now: now)
    }

    @discardableResult
    public func closeSession(
        id: String,
        startedAt: Int64,
        endedAt: Int64 = SessionStore.nowMs(),
        mode: PracticeMode = .free
    ) async -> SessionRecord? {
        let existing = try? await db.sessionById(id)
        let turnsInSession: [TurnRow]
        if existing != nil {
            turnsInSession = (try? await db.turnsBySession(id)) ?? []
        } else {
            try? await db.bindSession(id, startedAt: startedAt, endedAt: endedAt)
            turnsInSession = (try? await db.turnsBySession(id)) ?? []
        }
        if existing == nil && turnsInSession.isEmpty { return nil }

        let reviews = turnsInSession.compactMap { Self.toTurn($0)?.review }
        let rounds = turnsInSession.filter { $0.speaker == Speaker.user.rawValue }.count
        let pronunciationAvg = Self.mean(reviews.compactMap { $0.pronunciation?.score })
        let grammarAvg = Self.mean(reviews.map { $0.grammar.score })
        let newWordCount = (try? await db.countVocabFirstSeenSince(startedAt)) ?? 0

        let result: SessionRecord
        if let existing {
            try? await db.updateSessionStats(
                id: id,
                endedAt: endedAt,
                rounds: rounds,
                pronunciationAvg: pronunciationAvg,
                grammarAvg: grammarAvg,
                newWordCount: newWordCount
            )
            if let updated = try? await db.sessionById(id) {
                result = Self.toRecord(updated)
            } else {
                result = Self.toRecord(existing)
            }
        } else {
            let row = SessionRow(
                id: id,
                name: "",
                startedAt: startedAt,
                endedAt: endedAt,
                rounds: rounds,
                pronunciationAvg: pronunciationAvg,
                grammarAvg: grammarAvg,
                newWordCount: newWordCount,
                manualName: false,
                mode: mode.wire
            )
            _ = try? await db.insertSessionIfAbsent(row)
            if let persisted = try? await db.sessionById(id) {
                result = Self.toRecord(persisted)
            } else {
                result = Self.toRecord(row)
            }
        }
        await notifySessionsChanged()
        return result
    }

    public func rename(id: String, name: String, manual: Bool) async {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        try? await db.renameSession(id: id, name: trimmed, manual: manual)
        await notifySessionsChanged()
    }

    public func takeUnnamed(limit: Int = 3, now: Int64 = SessionStore.nowMs()) async -> [SessionRecord] {
        let rows = (try? await db.unnamedSessionsSince(now - Self.unnamedWindowMs, limit: limit)) ?? []
        return rows.map(Self.toRecord)
    }

    public func deleteSession(sessionId: String) async {
        let turns = (try? await db.turnsBySession(sessionId)) ?? []
        for turn in turns {
            if let path = turn.audioPath, !path.isEmpty {
                try? FileManager.default.removeItem(atPath: path)
            }
        }
        try? await db.deleteTurnsBySession(sessionId)
        try? await db.deleteSession(id: sessionId)
        await notifySessionsChanged()
    }

    // MARK: - Vocab

    public func observeVocab() -> AsyncStream<[VocabCard]> {
        let id = UUID()
        return AsyncStream { continuation in
            observerLock.lock()
            vocabContinuations[id] = continuation
            observerLock.unlock()

            Task { [weak self] in
                guard let self else { return }
                let initial = await self.loadVocab()
                continuation.yield(initial)
            }

            continuation.onTermination = { [weak self] _ in
                guard let self else { return }
                self.observerLock.lock()
                self.vocabContinuations.removeValue(forKey: id)
                self.observerLock.unlock()
            }
        }
    }

    public func loadVocab() async -> [VocabCard] {
        (try? await db.allVocab().map(Self.toCard)) ?? []
    }

    public func recordVocab(_ cards: [VocabCard], now: Int64 = SessionStore.nowMs()) async {
        guard !cards.isEmpty else { return }
        for card in cards {
            let row = VocabRow(
                word: card.word,
                phonetic: card.phonetic,
                meaning: card.meaning,
                example: card.example,
                highlight: card.highlight,
                repeats: card.repeats,
                firstSeenAt: now,
                lastSeenAt: now,
                mastery: card.mastery.code,
                register: card.register
            )
            let inserted = (try? await db.insertVocabIfAbsent(row)) ?? false
            if !inserted {
                try? await db.refreshVocab(
                    word: card.word,
                    phonetic: card.phonetic,
                    meaning: card.meaning,
                    example: card.example,
                    highlight: card.highlight,
                    register: card.register,
                    now: now
                )
            }
        }
        await notifyVocabChanged()
    }

    public func recordVocabRecall(word: String, mastery: VocabMastery, now: Int64 = SessionStore.nowMs()) async {
        try? await db.recordVocabRecall(word: word, mastery: mastery.code, now: now)
        await notifyVocabChanged()
    }

    public func deleteVocab(word: String) async {
        try? await db.deleteVocab(word: word)
        await notifyVocabChanged()
    }

    public func restoreVocab(_ card: VocabCard) async {
        let row = VocabRow(
            word: card.word,
            phonetic: card.phonetic,
            meaning: card.meaning,
            example: card.example,
            highlight: card.highlight,
            repeats: card.repeats,
            firstSeenAt: card.lastSeenAt,
            lastSeenAt: card.lastSeenAt,
            mastery: card.mastery.code,
            register: card.register
        )
        try? await db.restoreVocab(row)
        await notifyVocabChanged()
    }

    // MARK: - Memory

    public func globalMemory() async -> String? {
        try? await db.memoryById(Self.globalMemoryId)?.text
    }

    public func globalMemoryRecord() async -> MemoryRecord? {
        guard let row = try? await db.memoryById(Self.globalMemoryId) else { return nil }
        return MemoryRecord(text: row.text, updatedAt: row.updatedAt)
    }

    public func saveMemory(_ text: String, updatedAt: Int64 = SessionStore.nowMs()) async {
        let row = MemoryRow(id: Self.globalMemoryId, text: text, updatedAt: updatedAt)
        try? await db.putMemory(row)
    }

    // MARK: - Check-in

    public func loadSpokenTurnsForCheckIn(since: Int64) async -> [PracticeSession] {
        let rows = (try? await db.practiceTurnsSince(since)) ?? []
        var bySession: [String: [SpokenTurn]] = [:]
        var order: [String] = []
        for row in rows {
            if bySession[row.sessionId] == nil { order.append(row.sessionId) }
            bySession[row.sessionId, default: []].append(SpokenTurn(endedAt: row.createdAt, durationMs: row.durationMs))
        }
        return order.compactMap { key in
            bySession[key].map(PracticeSession.init)
        }
    }

    public func practiceSessions(since: Int64) async -> [PracticeSession] {
        await loadSpokenTurnsForCheckIn(since: since)
    }

    // MARK: - Model Catalog

    public func loadModels(providerId: String) async -> (models: [TextModel], fetchedAt: Int64, keyTag: String)? {
        guard let row = try? await db.modelCatalogByProvider(providerId),
              let data = row.modelsJson.data(using: .utf8),
              let models = try? decoder.decode([TextModel].self, from: data) else {
            return nil
        }
        return (models, row.fetchedAt, row.keyTag)
    }

    public func saveModels(providerId: String, models: [TextModel], fetchedAt: Int64 = SessionStore.nowMs(), keyTag: String) async {
        guard let data = try? encoder.encode(models),
              let json = String(data: data, encoding: .utf8) else {
            return
        }
        let row = ModelCatalogRow(providerId: providerId, modelsJson: json, fetchedAt: fetchedAt, keyTag: keyTag)
        try? await db.putModelCatalog(row)
    }

    public func deleteModels(providerId: String) async {
        try? await db.deleteModelCatalog(providerId: providerId)
    }

    // MARK: - Mapping & notifications

    private func snapshotSessionContinuations() -> [AsyncStream<[SessionRecord]>.Continuation] {
        observerLock.withLock { Array(sessionContinuations.values) }
    }

    private func snapshotVocabContinuations() -> [AsyncStream<[VocabCard]>.Continuation] {
        observerLock.withLock { Array(vocabContinuations.values) }
    }

    private func notifySessionsChanged() async {
        let targets = snapshotSessionContinuations()
        guard !targets.isEmpty else { return }
        let snapshot = await loadAllSessionRecords()
        for cont in targets { cont.yield(snapshot) }
    }

    private func notifyVocabChanged() async {
        let targets = snapshotVocabContinuations()
        guard !targets.isEmpty else { return }
        let snapshot = await loadVocab()
        for cont in targets { cont.yield(snapshot) }
    }

    private func encodeReview(_ review: Review?) -> String? {
        guard let review, let data = try? encoder.encode(review) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private func toRow(_ turn: Turn, createdAt: Int64 = SessionStore.nowMs()) -> TurnRow {
        TurnRow(
            id: turn.id,
            speaker: turn.speaker.rawValue,
            text: turn.text,
            reviewJson: encodeReview(turn.review),
            createdAt: createdAt,
            audioPath: turn.audioPath,
            saved: turn.saved,
            translation: turn.translation,
            sessionId: turn.sessionId,
            durationMs: turn.durationMs,
            seq: turn.seq
        )
    }

    private static func toTurn(_ row: TurnRow) -> Turn? {
        guard let speaker = Speaker(rawValue: row.speaker) else { return nil }
        let review: Review?
        if let json = row.reviewJson, let data = json.data(using: .utf8) {
            review = try? JSONDecoder().decode(Review.self, from: data)
        } else {
            review = nil
        }
        return Turn(
            id: row.id,
            speaker: speaker,
            text: row.text,
            review: review,
            audioPath: row.audioPath,
            analysis: review != nil ? .ready : .none,
            saved: row.saved,
            translation: row.translation,
            sessionId: row.sessionId,
            durationMs: row.durationMs,
            seq: row.seq
        )
    }

    private static func toCard(_ row: VocabRow) -> VocabCard {
        VocabCard(
            id: row.word,
            word: row.word,
            phonetic: row.phonetic,
            meaning: row.meaning.withoutAnnotation(),
            example: row.example,
            highlight: row.highlight,
            repeats: row.repeats,
            lastSeenAt: row.lastSeenAt,
            mastery: VocabMastery.of(row.mastery),
            register: row.register
        )
    }

    private static func toRecord(_ row: SessionRow) -> SessionRecord {
        SessionRecord(
            id: row.id,
            name: row.name,
            startedAt: row.startedAt,
            endedAt: row.endedAt,
            rounds: row.rounds,
            pronunciationAvg: row.pronunciationAvg,
            grammarAvg: row.grammarAvg,
            newWordCount: row.newWordCount,
            manualName: row.manualName,
            mode: PracticeMode.of(row.mode)
        )
    }

    private static func mean(_ values: [Int]) -> Int? {
        guard !values.isEmpty else { return nil }
        let sum = values.reduce(0, +)
        return Int((Double(sum) / Double(values.count)).rounded())
    }

    public static func nowMs() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1000.0)
    }
}
