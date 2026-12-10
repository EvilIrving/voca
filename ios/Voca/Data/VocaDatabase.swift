import Foundation
import SQLite3

private let SQLITE_TRANSIENT = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

public struct TurnRow: Sendable {
    public let id: String
    public let speaker: String
    public let text: String
    public let reviewJson: String?
    public let createdAt: Int64
    public let audioPath: String?
    public let saved: Bool
    public let translation: String?
    public let sessionId: String?
    public let durationMs: Int64
    public let seq: Int64
}

public struct VocabRow: Sendable {
    public let word: String
    public let phonetic: String
    public let meaning: String
    public let example: String
    public let highlight: String
    public let repeats: Int
    public let firstSeenAt: Int64
    public let lastSeenAt: Int64
    public let mastery: Int
    public let register: String
}

public struct SessionRow: Sendable {
    public let id: String
    public let name: String
    public let startedAt: Int64
    public let endedAt: Int64
    public let rounds: Int
    public let pronunciationAvg: Int?
    public let grammarAvg: Int?
    public let newWordCount: Int
    public let manualName: Bool
    public let mode: String
}

public struct ModelCatalogRow: Sendable {
    public let providerId: String
    public let modelsJson: String
    public let fetchedAt: Int64
    public let keyTag: String
}

public struct MemoryRow: Sendable {
    public let id: String
    public let text: String
    public let updatedAt: Int64
}

public struct TurnPracticeRow: Sendable {
    public let sessionId: String
    public let createdAt: Int64
    public let durationMs: Int64
}

public enum VocaDatabaseError: Error, Sendable {
    case openFailed(String)
    case statementFailed(String)
}

/// 线程安全的本机 SQLite3 封装（actor 串行访问，WAL 模式），结构与 Android Room v11 表一一对应。
public actor VocaDatabase {
    public static let fileName = "voca.db"

    private var db: OpaquePointer?

    public init(path: String? = nil) throws {
        let resolvedPath: String
        if let path {
            resolvedPath = path
        } else {
            let dir = Self.applicationSupportDirectory()
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            resolvedPath = dir.appendingPathComponent(Self.fileName).path
        }

        var handle: OpaquePointer?
        let flags = SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE | SQLITE_OPEN_FULLMUTEX
        let rc = sqlite3_open_v2(resolvedPath, &handle, flags, nil)
        guard rc == SQLITE_OK, let opened = handle else {
            let msg = handle.flatMap { String(cString: sqlite3_errmsg($0)) } ?? "sqlite3_open_v2 rc=\(rc)"
            if let handle { sqlite3_close(handle) }
            throw VocaDatabaseError.openFailed(msg)
        }
        self.db = opened

        try Self.configureAndCreateSchema(opened)
    }

    deinit {
        if let db {
            sqlite3_close(db)
        }
    }

    public static func applicationSupportDirectory() -> URL {
        let fm = FileManager.default
        if let base = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first {
            return base.appendingPathComponent("Voca", isDirectory: true)
        }
        return fm.temporaryDirectory.appendingPathComponent("Voca", isDirectory: true)
    }

    private static func configureAndCreateSchema(_ db: OpaquePointer) throws {
        let statements = [
            "PRAGMA journal_mode = WAL;",
            "PRAGMA synchronous = NORMAL;",
            "PRAGMA foreign_keys = ON;",
            "PRAGMA busy_timeout = 5000;",
            """
            CREATE TABLE IF NOT EXISTS turn (
                id TEXT NOT NULL PRIMARY KEY,
                speaker TEXT NOT NULL,
                text TEXT NOT NULL,
                reviewJson TEXT,
                createdAt INTEGER NOT NULL,
                audioPath TEXT,
                saved INTEGER NOT NULL DEFAULT 0,
                translation TEXT,
                sessionId TEXT,
                durationMs INTEGER NOT NULL DEFAULT 0,
                seq INTEGER NOT NULL DEFAULT 0
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS vocab (
                word TEXT NOT NULL COLLATE NOCASE PRIMARY KEY,
                phonetic TEXT NOT NULL,
                meaning TEXT NOT NULL,
                example TEXT NOT NULL,
                highlight TEXT NOT NULL,
                repeats INTEGER NOT NULL,
                firstSeenAt INTEGER NOT NULL,
                lastSeenAt INTEGER NOT NULL,
                mastery INTEGER NOT NULL DEFAULT 0,
                register TEXT NOT NULL DEFAULT ''
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS session (
                id TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                startedAt INTEGER NOT NULL,
                endedAt INTEGER NOT NULL,
                rounds INTEGER NOT NULL,
                pronunciationAvg INTEGER,
                grammarAvg INTEGER,
                newWordCount INTEGER NOT NULL,
                manualName INTEGER NOT NULL,
                mode TEXT NOT NULL DEFAULT 'free'
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS model_catalog (
                providerId TEXT NOT NULL PRIMARY KEY,
                modelsJson TEXT NOT NULL,
                fetchedAt INTEGER NOT NULL,
                keyTag TEXT NOT NULL
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS memory (
                id TEXT NOT NULL PRIMARY KEY,
                text TEXT NOT NULL,
                updatedAt INTEGER NOT NULL
            );
            """,
            "CREATE INDEX IF NOT EXISTS idx_turn_session ON turn(sessionId, seq, createdAt);",
            "CREATE INDEX IF NOT EXISTS idx_turn_created ON turn(createdAt);",
            "CREATE INDEX IF NOT EXISTS idx_vocab_last_seen ON vocab(lastSeenAt DESC);",
            "CREATE INDEX IF NOT EXISTS idx_session_started ON session(startedAt DESC);",
        ]

        for sql in statements {
            var errMsg: UnsafeMutablePointer<CChar>?
            let rc = sqlite3_exec(db, sql, nil, nil, &errMsg)
            if rc != SQLITE_OK {
                let msg = errMsg.map { String(cString: $0) } ?? "sqlite3_exec rc=\(rc)"
                if let errMsg { sqlite3_free(errMsg) }
                throw VocaDatabaseError.statementFailed(msg)
            }
        }
    }

    // MARK: - Low-level SQL helpers

    private enum BindValue {
        case text(String)
        case int64(Int64)
        case null
    }

    private func prepare(_ sql: String) throws -> OpaquePointer {
        guard let db else { throw VocaDatabaseError.statementFailed("database closed") }
        var stmt: OpaquePointer?
        let rc = sqlite3_prepare_v2(db, sql, -1, &stmt, nil)
        guard rc == SQLITE_OK, let prepared = stmt else {
            let msg = String(cString: sqlite3_errmsg(db))
            throw VocaDatabaseError.statementFailed(msg)
        }
        return prepared
    }

    private func bind(_ stmt: OpaquePointer, _ values: [BindValue]) {
        for (idx, val) in values.enumerated() {
            let col = Int32(idx + 1)
            switch val {
            case .text(let s):
                sqlite3_bind_text(stmt, col, s, -1, SQLITE_TRANSIENT)
            case .int64(let n):
                sqlite3_bind_int64(stmt, col, n)
            case .null:
                sqlite3_bind_null(stmt, col)
            }
        }
    }

    @discardableResult
    private func execute(_ sql: String, _ values: [BindValue] = []) throws -> Int {
        guard let db else { throw VocaDatabaseError.statementFailed("database closed") }
        let stmt = try prepare(sql)
        defer { sqlite3_finalize(stmt) }
        bind(stmt, values)
        let rc = sqlite3_step(stmt)
        guard rc == SQLITE_DONE || rc == SQLITE_ROW else {
            let msg = String(cString: sqlite3_errmsg(db))
            throw VocaDatabaseError.statementFailed(msg)
        }
        return Int(sqlite3_changes(db))
    }

    private func query<T>(_ sql: String, _ values: [BindValue] = [], map: (OpaquePointer) -> T) throws -> [T] {
        guard let db else { throw VocaDatabaseError.statementFailed("database closed") }
        let stmt = try prepare(sql)
        defer { sqlite3_finalize(stmt) }
        bind(stmt, values)
        var rows: [T] = []
        while true {
            let rc = sqlite3_step(stmt)
            if rc == SQLITE_ROW {
                rows.append(map(stmt))
            } else if rc == SQLITE_DONE {
                break
            } else {
                let msg = String(cString: sqlite3_errmsg(db))
                throw VocaDatabaseError.statementFailed(msg)
            }
        }
        return rows
    }

    private func colText(_ stmt: OpaquePointer, _ index: Int32) -> String {
        guard let ptr = sqlite3_column_text(stmt, index) else { return "" }
        return String(cString: ptr)
    }

    private func colOptionalText(_ stmt: OpaquePointer, _ index: Int32) -> String? {
        guard sqlite3_column_type(stmt, index) != SQLITE_NULL,
              let ptr = sqlite3_column_text(stmt, index) else {
            return nil
        }
        return String(cString: ptr)
    }

    private func colInt64(_ stmt: OpaquePointer, _ index: Int32) -> Int64 {
        sqlite3_column_int64(stmt, index)
    }

    private func colOptionalInt(_ stmt: OpaquePointer, _ index: Int32) -> Int? {
        guard sqlite3_column_type(stmt, index) != SQLITE_NULL else { return nil }
        return Int(sqlite3_column_int64(stmt, index))
    }

    private func optText(_ value: String?) -> BindValue {
        value.map(BindValue.text) ?? .null
    }

    private func optInt(_ value: Int?) -> BindValue {
        value.map { .int64(Int64($0)) } ?? .null
    }

    // MARK: - Turn table

    private func mapTurn(_ stmt: OpaquePointer) -> TurnRow {
        TurnRow(
            id: colText(stmt, 0),
            speaker: colText(stmt, 1),
            text: colText(stmt, 2),
            reviewJson: colOptionalText(stmt, 3),
            createdAt: colInt64(stmt, 4),
            audioPath: colOptionalText(stmt, 5),
            saved: colInt64(stmt, 6) != 0,
            translation: colOptionalText(stmt, 7),
            sessionId: colOptionalText(stmt, 8),
            durationMs: colInt64(stmt, 9),
            seq: colInt64(stmt, 10)
        )
    }

    public func allTurns() throws -> [TurnRow] {
        try query(
            "SELECT id, speaker, text, reviewJson, createdAt, audioPath, saved, translation, sessionId, durationMs, seq FROM turn ORDER BY seq ASC, createdAt ASC",
            map: mapTurn
        )
    }

    public func turnById(_ id: String) throws -> TurnRow? {
        try query(
            "SELECT id, speaker, text, reviewJson, createdAt, audioPath, saved, translation, sessionId, durationMs, seq FROM turn WHERE id = ? LIMIT 1",
            [.text(id)],
            map: mapTurn
        ).first
    }

    public func turnsBetween(since: Int64, until: Int64) throws -> [TurnRow] {
        try query(
            "SELECT id, speaker, text, reviewJson, createdAt, audioPath, saved, translation, sessionId, durationMs, seq FROM turn WHERE createdAt BETWEEN ? AND ? ORDER BY seq ASC, createdAt ASC",
            [.int64(since), .int64(until)],
            map: mapTurn
        )
    }

    public func turnsBySession(_ sessionId: String) throws -> [TurnRow] {
        try query(
            "SELECT id, speaker, text, reviewJson, createdAt, audioPath, saved, translation, sessionId, durationMs, seq FROM turn WHERE sessionId = ? ORDER BY seq ASC, createdAt ASC",
            [.text(sessionId)],
            map: mapTurn
        )
    }

    public func userTexts() throws -> [String] {
        try query(
            "SELECT text FROM turn WHERE speaker = 'User' AND text != '' ORDER BY seq ASC, createdAt ASC"
        ) { stmt in
            self.colText(stmt, 0)
        }
    }

    public func practiceTurnsSince(_ since: Int64) throws -> [TurnPracticeRow] {
        try query(
            "SELECT sessionId, createdAt, durationMs FROM turn WHERE speaker = 'User' AND sessionId IS NOT NULL AND sessionId != '' AND createdAt >= ? ORDER BY createdAt ASC",
            [.int64(since)]
        ) { stmt in
            TurnPracticeRow(
                sessionId: self.colText(stmt, 0),
                createdAt: self.colInt64(stmt, 1),
                durationMs: self.colInt64(stmt, 2)
            )
        }
    }

    public func bindSession(_ sessionId: String, startedAt: Int64, endedAt: Int64) throws {
        try execute(
            "UPDATE turn SET sessionId = ? WHERE (sessionId IS NULL OR sessionId = '') AND createdAt BETWEEN ? AND ?",
            [.text(sessionId), .int64(startedAt), .int64(endedAt)]
        )
    }

    @discardableResult
    public func insertTurnIfAbsent(_ row: TurnRow) throws -> Bool {
        let changed = try execute(
            "INSERT OR IGNORE INTO turn (id, speaker, text, reviewJson, createdAt, audioPath, saved, translation, sessionId, durationMs, seq) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            [
                .text(row.id),
                .text(row.speaker),
                .text(row.text),
                optText(row.reviewJson),
                .int64(row.createdAt),
                optText(row.audioPath),
                .int64(row.saved ? 1 : 0),
                optText(row.translation),
                optText(row.sessionId),
                .int64(row.durationMs),
                .int64(row.seq),
            ]
        )
        return changed > 0
    }

    /// 非复活更新：目标行已被删除时影响行数为 0，返回 0。
    public func updateTurn(
        id: String,
        speaker: String,
        text: String,
        reviewJson: String?,
        audioPath: String?,
        translation: String?,
        sessionId: String?,
        durationMs: Int64
    ) throws -> Int {
        try execute(
            """
            UPDATE turn SET
                speaker = ?,
                text = ?,
                reviewJson = ?,
                audioPath = COALESCE(?, audioPath),
                translation = COALESCE(?, translation),
                sessionId = COALESCE(?, sessionId),
                durationMs = CASE WHEN ? > 0 THEN ? ELSE durationMs END
            WHERE id = ?
            """,
            [
                .text(speaker),
                .text(text),
                optText(reviewJson),
                optText(audioPath),
                optText(translation),
                optText(sessionId),
                .int64(durationMs),
                .int64(durationMs),
                .text(id),
            ]
        )
    }

    public func setTurnSaved(id: String, saved: Bool) throws {
        try execute("UPDATE turn SET saved = ? WHERE id = ?", [.int64(saved ? 1 : 0), .text(id)])
    }

    public func deleteTurn(id: String) throws {
        try execute("DELETE FROM turn WHERE id = ?", [.text(id)])
    }

    public func deleteTurnsBySession(_ sessionId: String) throws {
        try execute("DELETE FROM turn WHERE sessionId = ?", [.text(sessionId)])
    }

    // MARK: - Vocab table

    private func mapVocab(_ stmt: OpaquePointer) -> VocabRow {
        VocabRow(
            word: colText(stmt, 0),
            phonetic: colText(stmt, 1),
            meaning: colText(stmt, 2),
            example: colText(stmt, 3),
            highlight: colText(stmt, 4),
            repeats: Int(colInt64(stmt, 5)),
            firstSeenAt: colInt64(stmt, 6),
            lastSeenAt: colInt64(stmt, 7),
            mastery: Int(colInt64(stmt, 8)),
            register: colText(stmt, 9)
        )
    }

    public func allVocab() throws -> [VocabRow] {
        try query(
            "SELECT word, phonetic, meaning, example, highlight, repeats, firstSeenAt, lastSeenAt, mastery, register FROM vocab ORDER BY lastSeenAt DESC",
            map: mapVocab
        )
    }

    @discardableResult
    public func insertVocabIfAbsent(_ row: VocabRow) throws -> Bool {
        let changed = try execute(
            "INSERT OR IGNORE INTO vocab (word, phonetic, meaning, example, highlight, repeats, firstSeenAt, lastSeenAt, mastery, register) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            [
                .text(row.word),
                .text(row.phonetic),
                .text(row.meaning),
                .text(row.example),
                .text(row.highlight),
                .int64(Int64(row.repeats)),
                .int64(row.firstSeenAt),
                .int64(row.lastSeenAt),
                .int64(Int64(row.mastery)),
                .text(row.register),
            ]
        )
        return changed > 0
    }

    public func refreshVocab(
        word: String,
        phonetic: String,
        meaning: String,
        example: String,
        highlight: String,
        register: String,
        now: Int64
    ) throws {
        try execute(
            """
            UPDATE vocab SET
                phonetic = ?,
                meaning = ?,
                example = ?,
                highlight = ?,
                register = CASE WHEN ? != '' THEN ? ELSE register END,
                repeats = repeats + 1,
                lastSeenAt = ?
            WHERE word = ? COLLATE NOCASE
            """,
            [
                .text(phonetic),
                .text(meaning),
                .text(example),
                .text(highlight),
                .text(register),
                .text(register),
                .int64(now),
                .text(word),
            ]
        )
    }

    public func recordVocabRecall(word: String, mastery: Int, now: Int64) throws {
        try execute(
            """
            UPDATE vocab SET
                mastery = CASE WHEN ? > mastery THEN ? ELSE mastery END,
                repeats = repeats + 1,
                lastSeenAt = ?
            WHERE word = ? COLLATE NOCASE
            """,
            [.int64(Int64(mastery)), .int64(Int64(mastery)), .int64(now), .text(word)]
        )
    }

    public func countVocabFirstSeenSince(_ since: Int64) throws -> Int {
        let rows = try query("SELECT COUNT(*) FROM vocab WHERE firstSeenAt >= ?", [.int64(since)]) { stmt in
            Int(self.colInt64(stmt, 0))
        }
        return rows.first ?? 0
    }

    public func deleteVocab(word: String) throws {
        try execute("DELETE FROM vocab WHERE word = ? COLLATE NOCASE", [.text(word)])
    }

    public func restoreVocab(_ row: VocabRow) throws {
        try execute(
            "INSERT OR REPLACE INTO vocab (word, phonetic, meaning, example, highlight, repeats, firstSeenAt, lastSeenAt, mastery, register) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            [
                .text(row.word),
                .text(row.phonetic),
                .text(row.meaning),
                .text(row.example),
                .text(row.highlight),
                .int64(Int64(row.repeats)),
                .int64(row.firstSeenAt),
                .int64(row.lastSeenAt),
                .int64(Int64(row.mastery)),
                .text(row.register),
            ]
        )
    }

    // MARK: - Session table

    private func mapSession(_ stmt: OpaquePointer) -> SessionRow {
        SessionRow(
            id: colText(stmt, 0),
            name: colText(stmt, 1),
            startedAt: colInt64(stmt, 2),
            endedAt: colInt64(stmt, 3),
            rounds: Int(colInt64(stmt, 4)),
            pronunciationAvg: colOptionalInt(stmt, 5),
            grammarAvg: colOptionalInt(stmt, 6),
            newWordCount: Int(colInt64(stmt, 7)),
            manualName: colInt64(stmt, 8) != 0,
            mode: colText(stmt, 9)
        )
    }

    public func allSessions() throws -> [SessionRow] {
        try query(
            "SELECT id, name, startedAt, endedAt, rounds, pronunciationAvg, grammarAvg, newWordCount, manualName, mode FROM session ORDER BY startedAt DESC",
            map: mapSession
        )
    }

    public func sessionById(_ id: String) throws -> SessionRow? {
        try query(
            "SELECT id, name, startedAt, endedAt, rounds, pronunciationAvg, grammarAvg, newWordCount, manualName, mode FROM session WHERE id = ? LIMIT 1",
            [.text(id)],
            map: mapSession
        ).first
    }

    @discardableResult
    public func insertSessionIfAbsent(_ row: SessionRow) throws -> Bool {
        let changed = try execute(
            "INSERT OR IGNORE INTO session (id, name, startedAt, endedAt, rounds, pronunciationAvg, grammarAvg, newWordCount, manualName, mode) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            [
                .text(row.id),
                .text(row.name),
                .int64(row.startedAt),
                .int64(row.endedAt),
                .int64(Int64(row.rounds)),
                optInt(row.pronunciationAvg),
                optInt(row.grammarAvg),
                .int64(Int64(row.newWordCount)),
                .int64(row.manualName ? 1 : 0),
                .text(row.mode),
            ]
        )
        return changed > 0
    }

    public func updateSessionStats(
        id: String,
        endedAt: Int64,
        rounds: Int,
        pronunciationAvg: Int?,
        grammarAvg: Int?,
        newWordCount: Int
    ) throws {
        try execute(
            "UPDATE session SET endedAt = ?, rounds = ?, pronunciationAvg = ?, grammarAvg = ?, newWordCount = ? WHERE id = ?",
            [
                .int64(endedAt),
                .int64(Int64(rounds)),
                optInt(pronunciationAvg),
                optInt(grammarAvg),
                .int64(Int64(newWordCount)),
                .text(id),
            ]
        )
    }

    public func unnamedSessionsSince(_ since: Int64, limit: Int) throws -> [SessionRow] {
        try query(
            "SELECT id, name, startedAt, endedAt, rounds, pronunciationAvg, grammarAvg, newWordCount, manualName, mode FROM session WHERE name = '' AND endedAt >= ? ORDER BY endedAt DESC LIMIT ?",
            [.int64(since), .int64(Int64(limit))],
            map: mapSession
        )
    }

    public func renameSession(id: String, name: String, manual: Bool) throws {
        try execute(
            "UPDATE session SET name = ?, manualName = ? WHERE id = ? AND (manualName = 0 OR ? = 1)",
            [.text(name), .int64(manual ? 1 : 0), .text(id), .int64(manual ? 1 : 0)]
        )
    }

    public func deleteSession(id: String) throws {
        try execute("DELETE FROM session WHERE id = ?", [.text(id)])
    }

    // MARK: - ModelCatalog table

    public func modelCatalogByProvider(_ providerId: String) throws -> ModelCatalogRow? {
        try query(
            "SELECT providerId, modelsJson, fetchedAt, keyTag FROM model_catalog WHERE providerId = ? LIMIT 1",
            [.text(providerId)]
        ) { stmt in
            ModelCatalogRow(
                providerId: self.colText(stmt, 0),
                modelsJson: self.colText(stmt, 1),
                fetchedAt: self.colInt64(stmt, 2),
                keyTag: self.colText(stmt, 3)
            )
        }.first
    }

    public func putModelCatalog(_ row: ModelCatalogRow) throws {
        try execute(
            "INSERT OR REPLACE INTO model_catalog (providerId, modelsJson, fetchedAt, keyTag) VALUES (?, ?, ?, ?)",
            [.text(row.providerId), .text(row.modelsJson), .int64(row.fetchedAt), .text(row.keyTag)]
        )
    }

    public func deleteModelCatalog(providerId: String) throws {
        try execute("DELETE FROM model_catalog WHERE providerId = ?", [.text(providerId)])
    }

    // MARK: - Memory table

    public func memoryById(_ id: String) throws -> MemoryRow? {
        try query(
            "SELECT id, text, updatedAt FROM memory WHERE id = ? LIMIT 1",
            [.text(id)]
        ) { stmt in
            MemoryRow(
                id: self.colText(stmt, 0),
                text: self.colText(stmt, 1),
                updatedAt: self.colInt64(stmt, 2)
            )
        }.first
    }

    public func putMemory(_ row: MemoryRow) throws {
        try execute(
            "INSERT OR REPLACE INTO memory (id, text, updatedAt) VALUES (?, ?, ?)",
            [.text(row.id), .text(row.text), .int64(row.updatedAt)]
        )
    }
}
