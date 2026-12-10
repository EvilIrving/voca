import Foundation

/// 长对话静默分段时钟口径：连续 30 分钟无新回合且不在录音时，自动切分并封存上一段会话。
public enum IdleCut {
    public static let windowMs: Int64 = 30 * 60_000
    public static let checkMs: Int64 = 30_000
}

/// 一段进行中的会话标识与起止时刻。
public struct Segment: Hashable, Sendable {
    public let id: String
    public let startedAt: Int64

    public init(id: String, startedAt: Int64) {
        self.id = id
        self.startedAt = startedAt
    }
}

/// 当前进行中会话的幂等账本：确保重复关闭只落盘一次，续聊复用原会话标识，空会话直接丢弃。
public final class SessionLedger: @unchecked Sendable {
    private let lock = NSLock()
    private let now: @Sendable () -> Int64
    private let nextId: @Sendable () -> String

    private var open: Segment?
    private var lastActivityAt: Int64 = 0

    public init(
        now: @escaping @Sendable () -> Int64 = { SessionStore.nowMs() },
        nextId: @escaping @Sendable () -> String = { UUID().uuidString.lowercased() }
    ) {
        self.now = now
        self.nextId = nextId
    }

    public var current: Segment? {
        lock.withLock { open }
    }

    public var currentId: String? {
        lock.withLock { open?.id }
    }

    @discardableResult
    public func begin() -> Segment {
        let ts = now()
        let seg = Segment(id: nextId(), startedAt: ts)
        lock.withLock {
            open = seg
            lastActivityAt = ts
        }
        return seg
    }

    /// 续聊旧会话时认领已有会话 ID 与开始时刻，避免新建重复会话记录。
    @discardableResult
    public func adopt(id: String, startedAt: Int64) -> Segment {
        let seg = Segment(id: id, startedAt: startedAt)
        let ts = now()
        lock.withLock {
            open = seg
            lastActivityAt = ts
        }
        return seg
    }

    public func touch() {
        let ts = now()
        lock.withLock {
            if open != nil {
                lastActivityAt = ts
            }
        }
    }

    /// 幂等封存当前会话：首次调用取出并清空，重复调用返回 nil。
    public func closeIfOpen() -> Segment? {
        lock.withLock {
            let ended = open
            open = nil
            lastActivityAt = 0
            return ended
        }
    }

    /// 废弃未产生轮次的空会话。
    public func discard() {
        lock.withLock {
            open = nil
            lastActivityAt = 0
        }
    }

    public func idleDue(recording: Bool) -> Bool {
        if recording { return false }
        let ts = now()
        return lock.withLock {
            guard open != nil, lastActivityAt > 0 else { return false }
            return ts - lastActivityAt >= IdleCut.windowMs
        }
    }
}

public extension Turn {
    /// 生成携带局部字段更新的新 `Turn` 值，保持值语义不可变。
    func updating(
        text: String? = nil,
        review: Review?? = nil,
        audioPath: String?? = nil,
        analysis: AnalysisStatus? = nil,
        saved: Bool? = nil,
        translation: String?? = nil,
        sessionId: String?? = nil,
        durationMs: Int64? = nil,
        seq: Int64? = nil
    ) -> Turn {
        Turn(
            id: id,
            speaker: speaker,
            text: text ?? self.text,
            review: review ?? self.review,
            audioPath: audioPath ?? self.audioPath,
            analysis: analysis ?? self.analysis,
            saved: saved ?? self.saved,
            translation: translation ?? self.translation,
            sessionId: sessionId ?? self.sessionId,
            durationMs: durationMs ?? self.durationMs,
            seq: seq ?? self.seq
        )
    }
}
