import Combine
import Foundation

/// 会话档案与 26 周打卡热力图控制器：负责封存统计、自动补名、手工重命名与批量删除。
@MainActor
public final class SegmentController: ObservableObject {
    private static let tag = "SegmentController"

    @Published public private(set) var sessions: [SessionRecord] = []
    @Published public private(set) var checkIn: CheckInWeeks = buildCheckInWeeks(sessions: [], now: SessionStore.nowMs())

    private let store: SessionStore
    private var observeTask: Task<Void, Never>?
    private var namingTasks: [String: Task<Void, Never>] = [:]

    public init(store: SessionStore) {
        self.store = store
        startObserving()
        Task { [weak self] in
            await self?.refreshCheckIn()
        }
    }

    deinit {
        observeTask?.cancel()
        namingTasks.values.forEach { $0.cancel() }
    }

    public func loadAll() async {
        let loaded = await store.loadAllSessionRecords()
        sessions = loaded
        await refreshCheckIn()
    }

    public func refreshCheckIn() async {
        let now = SessionStore.nowMs()
        let since = checkInWindowStart(now: now)
        let practiced = await store.practiceSessions(since: since)
        checkIn = buildCheckInWeeks(sessions: practiced, now: now)
    }

    /// 封存一段有内容的会话并计算均分与新词数；若尚未人工命名则后台发起一次简短自动命名。
    @discardableResult
    public func closeAndRecord(
        segment: Segment,
        mode: PracticeMode,
        turns: [Turn],
        analyzer: TurnAnalyzer?
    ) async -> SessionRecord? {
        guard !turns.isEmpty else { return nil }
        let record = await store.closeSession(
            id: segment.id,
            startedAt: segment.startedAt,
            endedAt: SessionStore.nowMs(),
            mode: mode
        )
        await refreshCheckIn()
        if let record, !record.manualName, record.name.isBlank, let analyzer {
            scheduleAutoName(sessionId: record.id, turns: turns, analyzer: analyzer)
        }
        return record
    }

    public func renameSession(id: String, name: String) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        namingTasks[id]?.cancel()
        namingTasks.removeValue(forKey: id)
        Task { [weak self] in
            guard let self else { return }
            await self.store.rename(id: id, name: trimmed, manual: true)
        }
    }

    /// 启动后为过去 24 小时内尚未命名的最多 `maxCount` 段会话补做一次自动命名。
    public func backfillUnnamed(analyzer: TurnAnalyzer?, maxCount: Int = 3) {
        guard let analyzer, maxCount > 0 else { return }
        Task { [weak self] in
            guard let self else { return }
            let unnamed = await self.store.takeUnnamed(limit: maxCount)
            for record in unnamed {
                if Task.isCancelled { break }
                if self.namingTasks[record.id] != nil { continue }
                let turns = await self.store.transcript(sessionId: record.id)
                guard !turns.isEmpty else { continue }
                self.scheduleAutoName(sessionId: record.id, turns: turns, analyzer: analyzer)
            }
        }
    }

    public func deleteSession(id: String) {
        deleteSessions(ids: [id])
    }

    public func deleteSessions(ids: [String]) {
        guard !ids.isEmpty else { return }
        for id in ids {
            namingTasks[id]?.cancel()
            namingTasks.removeValue(forKey: id)
        }
        Task { [weak self] in
            guard let self else { return }
            for id in ids {
                await self.store.deleteSession(sessionId: id)
            }
            await self.refreshCheckIn()
        }
    }

    // MARK: - Private Helpers

    private func startObserving() {
        observeTask = Task { [weak self] in
            guard let self else { return }
            let stream = self.store.observeSessions()
            for await snapshot in stream {
                if Task.isCancelled { break }
                self.sessions = snapshot
            }
        }
    }

    private func scheduleAutoName(sessionId: String, turns: [Turn], analyzer: TurnAnalyzer) {
        let transcript = turns
            .filter { !$0.text.isBlank }
            .prefix(12)
            .map(transcriptLine)
            .joined(separator: "\n")
        guard !transcript.isBlank else { return }

        namingTasks[sessionId]?.cancel()
        namingTasks[sessionId] = Task { [weak self] in
            guard let self else { return }
            defer { self.namingTasks.removeValue(forKey: sessionId) }
            guard let title = await analyzer.name(transcript: transcript), !title.isBlank else {
                return
            }
            // 若期间用户已手工命名，则不再覆盖
            if let existing = self.sessions.first(where: { $0.id == sessionId }), existing.manualName {
                return
            }
            await self.store.rename(id: sessionId, name: title, manual: false)
            DiagLog.i(Self.tag, "auto-named session", fields: ["session": sessionId])
        }
    }
}
