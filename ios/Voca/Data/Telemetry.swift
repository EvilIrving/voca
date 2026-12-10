import Foundation

public struct TelemetryEvent: Codable, Hashable, Sendable {
    public let tsMs: Int64
    public let name: String
    public let attrs: [String: String]

    public init(tsMs: Int64, name: String, attrs: [String: String]) {
        self.tsMs = tsMs
        self.name = name
        self.attrs = attrs
    }
}

public protocol TelemetryTransport: Sendable {
    func send(installId: String, events: [TelemetryEvent]) async -> Bool
}

/// 本地优先的轻量指标与事件环：最多保留 256 条写入 `Application Support/Voca/telemetry.json`，
/// 仅在托管模式下由调用方显式触发 `flush(transport:)` 时批量上报。
public final class Telemetry: @unchecked Sendable {
    public static let shared = Telemetry()

    public static let maxEvents = 256
    public static let installIdFileName = "install_id.txt"
    public static let eventsFileName = "telemetry.json"

    private struct Entry {
        let seq: Int64
        let event: TelemetryEvent
    }

    private let lock = NSLock()
    private var ring: [Entry] = []
    private var nextSeq: Int64 = 0
    private var storageDir: URL
    private var cachedInstallId: String?
    private var maxCapacity: Int = Telemetry.maxEvents
    private var clock: () -> Int64 = { SessionStore.nowMs() }
    private var isFlushing = false

    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    public init(
        directory: URL = VocaDatabase.applicationSupportDirectory(),
        maxEvents: Int = Telemetry.maxEvents
    ) {
        self.storageDir = directory
        self.maxCapacity = max(1, maxEvents)
        loadFromDiskLocked()
    }

    public func configure(
        directory: URL,
        maxEvents: Int = Telemetry.maxEvents,
        clock: @escaping () -> Int64 = { SessionStore.nowMs() }
    ) {
        lock.lock()
        defer { lock.unlock() }
        self.storageDir = directory
        self.maxCapacity = max(1, maxEvents)
        self.clock = clock
        self.cachedInstallId = nil
        self.ring.removeAll()
        self.nextSeq = 0
        loadFromDiskLocked()
    }

    public func installId() -> String {
        lock.lock()
        defer { lock.unlock() }
        return loadOrCreateInstallIdLocked()
    }

    public static func record(_ name: String, attrs: [String: Any?] = [:]) {
        shared.record(name, attrs: attrs)
    }

    public static func recordTiming(
        stage: String,
        durationMs: Int64,
        ok: Bool,
        vendor: String? = nil,
        errorKind: String? = nil
    ) {
        shared.recordTiming(stage: stage, durationMs: durationMs, ok: ok, vendor: vendor, errorKind: errorKind)
    }

    public func record(_ name: String, attrs: [String: Any?] = [:]) {
        let cleanName = DiagLog.sanitizeSecrets(name).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanName.isEmpty else { return }

        var cleanAttrs: [String: String] = [:]
        for (rawKey, rawVal) in attrs {
            guard let unwrapped = rawVal else { continue }
            let key = DiagLog.sanitizeSecrets(rawKey).trimmingCharacters(in: .whitespacesAndNewlines)
            let text = String(describing: unwrapped)
            if key.isEmpty || text.isBlank { continue }
            let sanitized = DiagLog.sanitizeFieldValue(key: key, rawValue: text)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            if !sanitized.isEmpty {
                cleanAttrs[key] = sanitized
            }
        }

        lock.lock()
        let event = TelemetryEvent(tsMs: clock(), name: cleanName, attrs: cleanAttrs)
        enqueueLocked(event)
        persistLocked()
        lock.unlock()
    }

    public func recordTiming(
        stage: String,
        durationMs: Int64,
        ok: Bool,
        vendor: String? = nil,
        errorKind: String? = nil
    ) {
        record(
            "timing",
            attrs: [
                "stage": stage,
                "duration_ms": max(0, durationMs),
                "ok": ok ? "true" : "false",
                "vendor": vendor,
                "error_kind": errorKind,
            ]
        )
    }

    public func snapshot(limit: Int = 100) -> [TelemetryEvent] {
        guard limit > 0 else { return [] }
        lock.lock()
        defer { lock.unlock() }
        return Array(ring.suffix(limit).map(\.event))
    }

    private func beginFlushLocked() -> (id: String, entries: [Entry])? {
        lock.withLock {
            guard !isFlushing, !ring.isEmpty else { return nil }
            isFlushing = true
            let id = loadOrCreateInstallIdLocked()
            return (id, ring)
        }
    }

    private func endFlushLocked(trimUpTo maxSentSeq: Int64?) {
        lock.withLock {
            if let maxSentSeq {
                ring.removeAll { $0.seq <= maxSentSeq }
                persistLocked()
            }
            isFlushing = false
        }
    }

    @discardableResult
    public func flush(transport: TelemetryTransport) async -> Int {
        guard let batchData = beginFlushLocked() else { return 0 }
        let accepted = await transport.send(installId: batchData.id, events: batchData.entries.map(\.event))
        if accepted, let maxSentSeq = batchData.entries.last?.seq {
            endFlushLocked(trimUpTo: maxSentSeq)
            return batchData.entries.count
        }
        endFlushLocked(trimUpTo: nil)
        return 0
    }

    // MARK: - Private helpers (lock held)

    private func enqueueLocked(_ event: TelemetryEvent) {
        nextSeq += 1
        ring.append(Entry(seq: nextSeq, event: event))
        if ring.count > maxCapacity {
            ring.removeFirst(ring.count - maxCapacity)
        }
    }

    private func loadOrCreateInstallIdLocked() -> String {
        if let cached = cachedInstallId { return cached }
        let file = storageDir.appendingPathComponent(Self.installIdFileName)
        if let existing = try? String(contentsOf: file, encoding: .utf8).trimmingCharacters(in: .whitespacesAndNewlines),
           UUID(uuidString: existing) != nil {
            cachedInstallId = existing
            return existing
        }
        let generated = UUID().uuidString.lowercased()
        try? FileManager.default.createDirectory(at: storageDir, withIntermediateDirectories: true)
        try? generated.write(to: file, atomically: true, encoding: .utf8)
        cachedInstallId = generated
        return generated
    }

    private func loadFromDiskLocked() {
        let file = storageDir.appendingPathComponent(Self.eventsFileName)
        guard let data = try? Data(contentsOf: file),
              let events = try? decoder.decode([TelemetryEvent].self, from: data) else {
            return
        }
        for event in events.suffix(maxCapacity) {
            enqueueLocked(event)
        }
    }

    private func persistLocked() {
        try? FileManager.default.createDirectory(at: storageDir, withIntermediateDirectories: true)
        let file = storageDir.appendingPathComponent(Self.eventsFileName)
        let events = ring.map(\.event)
        if let data = try? encoder.encode(events) {
            try? data.write(to: file, options: .atomic)
        }
    }
}
