import Foundation

/// 全局学习记忆账本：由 Swift actor 串行化读写，支持每日自动增量提炼与用户手工覆盖，
/// 避免并发写回造成新旧记忆互相踩踏。
public actor MemoryLedger {
    private static let tag = "MemoryLedger"

    private let store: SessionStore
    private let now: @Sendable () -> Int64

    private var currentText: String = ""
    private var currentUpdatedAt: Int64 = 0
    private var loaded: Bool = false

    public init(
        store: SessionStore,
        now: @escaping @Sendable () -> Int64 = { SessionStore.nowMs() }
    ) {
        self.store = store
        self.now = now
    }

    /// 首次启动从本地 SQLite 载入全局记忆。
    public func load() async -> MemoryRecord {
        if !loaded {
            if let record = await store.globalMemoryRecord() {
                currentText = record.text
                currentUpdatedAt = record.updatedAt
            } else {
                currentText = ""
                currentUpdatedAt = 0
            }
            loaded = true
        }
        return MemoryRecord(text: currentText, updatedAt: currentUpdatedAt)
    }

    public func current() async -> MemoryRecord {
        if !loaded {
            return await load()
        }
        return MemoryRecord(text: currentText, updatedAt: currentUpdatedAt)
    }

    public func text() async -> String {
        await current().text
    }

    /// 若上次更新早于本地今日零点，则拉取增量对话与评测（附带本机词库画像）让模型刷新全局记忆。
    @discardableResult
    public func refreshDaily(
        analyzer: TurnAnalyzer?,
        lexiconSummary: String? = nil
    ) async -> MemoryRecord? {
        let state = await current()
        let ts = now()
        let todayStart = startOfLocalDay(ts)
        guard shouldRefreshDailyMemory(lastUpdatedAt: state.updatedAt, todayStart: todayStart) else {
            return nil
        }
        guard let analyzer else { return nil }

        let sinceMs = state.updatedAt
        let turns = await store.turnsSince(sinceMs: sinceMs, untilMs: ts)
        guard let material = dailyMemoryMaterial(
            turns: turns,
            budget: DailyMemoryMaterialChars,
            lexiconSummary: lexiconSummary
        ) else {
            return nil
        }

        let candidate = await analyzer.memorize(memory: state.text, material: material)
        guard let admitted = admitMemory(current: state.text, candidate: candidate) else {
            return nil
        }

        let updatedTs = now()
        await store.saveMemory(admitted, updatedAt: updatedTs)
        currentText = admitted
        currentUpdatedAt = updatedTs
        loaded = true
        DiagLog.i(Self.tag, "daily memory refreshed", fields: ["chars": admitted.count])
        return MemoryRecord(text: admitted, updatedAt: updatedTs)
    }

    /// 用户手工编辑或清空全局记忆：不经长度或一致性准入拦截，直接落盘。
    @discardableResult
    public func replace(text: String) async -> MemoryRecord {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let ts = trimmed.isEmpty ? 0 : now()
        await store.saveMemory(trimmed, updatedAt: ts)
        currentText = trimmed
        currentUpdatedAt = ts
        loaded = true
        return MemoryRecord(text: trimmed, updatedAt: ts)
    }
}
