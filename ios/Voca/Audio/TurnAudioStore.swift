import Foundation

/// 每轮音频落盘存储（24 kHz 单声道 16 位裸 PCM）：
/// 存于 `Application Support/Voca/turns/<safeId>.pcm`，标记 `isExcludedFromBackup = true`，
/// 由 Swift actor 串行保障同一轮的追加、覆盖、读取、删除与配额淘汰互不踩踏。
public actor TurnAudioStore {
    public static let keepDays: Int = 7
    public static let defaultMaxBytes: Int64 = 128 * 1024 * 1024 // 128 MiB
    private static let directoryName = "turns"
    private static let dayMs: Int64 = 24 * 60 * 60 * 1_000
    private static let tag = "TurnAudioStore"

    private let root: URL
    private let now: @Sendable () -> Int64

    public init(
        root: URL? = nil,
        now: @escaping @Sendable () -> Int64 = { SessionStore.nowMs() }
    ) {
        self.root = root ?? VocaDatabase.applicationSupportDirectory().appendingPathComponent(Self.directoryName, isDirectory: true)
        self.now = now
        Self.ensureDirectoryExcludedFromBackup(self.root)
    }

    /// 按到达顺序追加流式下行 24 kHz PCM 数据块。
    public func append(turnId: String, pcm: Data) {
        guard !pcm.isEmpty else { return }
        Self.ensureDirectoryExcludedFromBackup(root)
        let target = fileURL(for: turnId)
        do {
            if FileManager.default.fileExists(atPath: target.path) {
                let handle = try FileHandle(forWritingTo: target)
                defer { try? handle.close() }
                _ = try handle.seekToEnd()
                try handle.write(contentsOf: pcm)
            } else {
                try pcm.write(to: target, options: .atomic)
                Self.excludeFromBackup(target)
            }
        } catch {
            DiagLog.w(Self.tag, "append failed", fields: ["turn": turnId], error: error)
        }
    }

    /// 整段覆盖写入单轮 24 kHz PCM（常用于用户录音升采样后落盘复听）。
    @discardableResult
    public func write(turnId: String, pcm: Data) -> String? {
        guard !pcm.isEmpty else { return nil }
        Self.ensureDirectoryExcludedFromBackup(root)
        let target = fileURL(for: turnId)
        do {
            try pcm.write(to: target, options: .atomic)
            Self.excludeFromBackup(target)
            return target.path
        } catch {
            DiagLog.w(Self.tag, "write failed", fields: ["turn": turnId], error: error)
            return nil
        }
    }

    public nonisolated func path(for turnId: String) -> String {
        fileURL(for: turnId).path
    }

    public func read(turnId: String) -> Data? {
        let target = fileURL(for: turnId)
        guard FileManager.default.fileExists(atPath: target.path),
              let data = try? Data(contentsOf: target),
              !data.isEmpty else {
            return nil
        }
        return data
    }

    public func delete(turnId: String) {
        try? FileManager.default.removeItem(at: fileURL(for: turnId))
    }

    /// 先按修改时间清理超出 `keepDays` 的文件，若 `.pcm` 总占用仍超 `maxBytes` 再按最旧优先淘汰。
    public func prune(keepDays: Int = TurnAudioStore.keepDays, maxBytes: Int64 = TurnAudioStore.defaultMaxBytes) {
        let fm = FileManager.default
        guard let urls = try? fm.contentsOfDirectory(
            at: root,
            includingPropertiesForKeys: [.isRegularFileKey, .contentModificationDateKey, .fileSizeKey],
            options: [.skipsHiddenFiles]
        ) else {
            return
        }

        let cutoffSec = Double(now() - Int64(max(0, keepDays)) * Self.dayMs) / 1000.0
        var survivors: [(url: URL, modTime: TimeInterval, size: Int64)] = []

        for url in urls {
            let vals = try? url.resourceValues(forKeys: [.isRegularFileKey, .contentModificationDateKey, .fileSizeKey])
            guard vals?.isRegularFile == true else { continue }
            let modTime = vals?.contentModificationDate?.timeIntervalSince1970 ?? 0
            let size = Int64(vals?.fileSize ?? 0)
            if modTime < cutoffSec {
                try? fm.removeItem(at: url)
            } else {
                survivors.append((url, modTime, size))
            }
        }

        let quota = max(0, maxBytes)
        let pcmFiles = survivors.filter { $0.url.pathExtension.lowercased() == "pcm" }
        var totalBytes = pcmFiles.reduce(Int64(0)) { $0 + $1.size }
        guard totalBytes > quota else { return }

        let ordered = pcmFiles.sorted { a, b in
            if a.modTime != b.modTime { return a.modTime < b.modTime }
            return a.url.lastPathComponent < b.url.lastPathComponent
        }
        var evicted = 0
        for item in ordered {
            if totalBytes <= quota { break }
            if (try? fm.removeItem(at: item.url)) != nil {
                totalBytes -= item.size
                evicted += 1
            }
        }
        if evicted > 0 {
            DiagLog.i(Self.tag, "pruned audio quota", fields: ["evicted": evicted, "remainingBytes": totalBytes])
        }
    }

    private nonisolated func fileURL(for turnId: String) -> URL {
        root.appendingPathComponent("\(Self.safeName(turnId)).pcm")
    }

    private nonisolated static func safeName(_ turnId: String) -> String {
        turnId.replacingOccurrences(of: #"[^A-Za-z0-9_-]"#, with: "_", options: .regularExpression)
    }

    private nonisolated static func ensureDirectoryExcludedFromBackup(_ dir: URL) {
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        excludeFromBackup(dir)
    }

    private nonisolated static func excludeFromBackup(_ url: URL) {
        var mutable = url
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? mutable.setResourceValues(values)
    }
}
