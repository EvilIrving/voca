import Foundation

/// 记忆正文字数上限。再往上说明模型在抄对话原文。
public let MemoryMaxChars = 4_000

/// 每日自动记忆刷新汇总材料预算上限。
public let DailyMemoryMaterialChars = 8_000

public let TodayLabel = "今天"
public let WeekLabel = "7天内"
public let EarlierLabel = "更早"

/// 系统提示拼法：角色提示词在前，记忆在中，运行时语块回收与轻量 i+1 扩词提示接在末尾。
public func systemPromptOf(
    rolePrompt: String,
    memory: String,
    recallBlock: String = "",
    expansionBlock: String = ""
) -> String {
    let parts = [
        rolePrompt.trimmingCharacters(in: .whitespacesAndNewlines),
        memoryBlock(memory),
        recallBlock.trimmingCharacters(in: .whitespacesAndNewlines),
        expansionBlock.trimmingCharacters(in: .whitespacesAndNewlines),
    ].filter { !$0.isEmpty }
    return parts.joined(separator: "\n\n")
}

private func memoryBlock(_ memory: String) -> String {
    let text = memory.trimmingCharacters(in: .whitespacesAndNewlines)
    return text.isEmpty ? "" : "以下是这场对话已经记住的事，当作你自己的记忆，不要向对方复述：\n\(text)"
}

/// 自动记忆改写准入：空文本、超长文本或与当前一致的直接退回。
public func admitMemory(current: String, candidate: String?) -> String? {
    let next = candidate?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    if next.isEmpty || next == current.trimmingCharacters(in: .whitespacesAndNewlines) { return nil }
    if next.count > MemoryMaxChars { return nil }
    return next
}

/// 对话流水的一行：供会话自动命名与每日记忆共用。
public func transcriptLine(_ turn: Turn) -> String {
    "\(turn.speaker == .user ? "学生" : "助教")：\(turn.text)"
}

/// 每日记忆的单行材料：用户轮次附带语法点评、地道改写与声学发音偏误。
public func memoryLine(_ turn: Turn) -> String {
    let base = transcriptLine(turn)
    guard turn.speaker == .user, let review = turn.review else { return base }

    let note = review.grammar.note.trimmingCharacters(in: .whitespacesAndNewlines)
    let trimmedText = turn.text.trimmingCharacters(in: .whitespacesAndNewlines)
    let idiomatic: String? = review.rewrites
        .first { $0.register == .idiomatic }
        .map { $0.text.trimmingCharacters(in: .whitespacesAndNewlines) }
        .flatMap { candidate in
            (!candidate.isEmpty && candidate.caseInsensitiveCompare(trimmedText) != .orderedSame) ? candidate : nil
        }
    let pron = review.pronunciation

    if note.isEmpty && idiomatic == nil && pron == nil { return base }

    var segments: [String] = []
    if !note.isEmpty || idiomatic != nil {
        var seg = "语法\(review.grammar.score)分"
        if !note.isEmpty { seg += "：\(note)" }
        segments.append(seg)
    }
    if let idiomatic {
        segments.append("地道说法：\(idiomatic)")
    }
    if let pron {
        let issues = pron.phonemes.prefix(2).compactMap { issue -> String? in
            let word = issue.word.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !word.isEmpty else { return nil }
            let ipa = issue.phonetic.trimmingCharacters(in: .whitespacesAndNewlines)
            return ipa.isEmpty ? word : "\(word) \(ipa)"
        }
        if issues.isEmpty {
            segments.append("发音\(pron.score)分")
        } else {
            segments.append("发音\(pron.score)分，易错音素：\(issues.joined(separator: "、"))")
        }
    }
    return "\(base)（\(segments.joined(separator: "；"))）"
}

/// 每日一次记忆刷新准入：上次更新早于今日零点才触发。
public func shouldRefreshDailyMemory(lastUpdatedAt: Int64, todayStart: Int64) -> Bool {
    lastUpdatedAt < todayStart
}

/// 将上次更新后的对话与评测压成单份材料；超预算保留最新段，可附带本机词库离线画像于开头。
public func dailyMemoryMaterial(
    turns: [Turn],
    budget: Int = DailyMemoryMaterialChars,
    lexiconSummary: String? = nil
) -> String? {
    let lines = turns.filter { !$0.text.isBlank }.map(memoryLine)
    guard !lines.isEmpty else { return nil }

    let summary = lexiconSummary?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
    let summaryCost = summary.map { $0.count + 1 } ?? 0
    let dialogueBudget = (summary != nil && budget > summaryCost) ? (budget - summaryCost) : budget

    var kept: [String] = []
    var remaining = dialogueBudget
    for line in lines.reversed() {
        let cost = line.count + (kept.isEmpty ? 0 : 1)
        if cost > remaining { break }
        kept.insert(line, at: 0)
        remaining -= cost
    }
    if let summary, budget > summaryCost, !kept.isEmpty {
        kept.insert(summary, at: 0)
    }
    let joined = kept.joined(separator: "\n")
    return joined.isBlank ? nil : joined
}

/// 一次已结束会话在时间线上的存档。
public struct SessionRecord: Identifiable, Codable, Hashable, Sendable {
    public let id: String
    public let name: String
    public let startedAt: Int64
    public let endedAt: Int64
    public let rounds: Int
    public let pronunciationAvg: Int?
    public let grammarAvg: Int?
    public let newWordCount: Int
    public let manualName: Bool
    public let mode: PracticeMode

    public init(
        id: String,
        name: String,
        startedAt: Int64,
        endedAt: Int64,
        rounds: Int,
        pronunciationAvg: Int?,
        grammarAvg: Int?,
        newWordCount: Int,
        manualName: Bool,
        mode: PracticeMode = .free
    ) {
        self.id = id
        self.name = name
        self.startedAt = startedAt
        self.endedAt = endedAt
        self.rounds = rounds
        self.pronunciationAvg = pronunciationAvg
        self.grammarAvg = grammarAvg
        self.newWordCount = newWordCount
        self.manualName = manualName
        self.mode = mode
    }
}

public struct SessionGroup: Identifiable, Hashable, Sendable {
    public let label: String
    public let sessions: [SessionRecord]

    public var id: String { label }

    public init(label: String, sessions: [SessionRecord]) {
        self.label = label
        self.sessions = sessions
    }
}

/// 本地时区的当日零点毫秒时间戳。
public func startOfLocalDay(_ nowMs: Int64, timeZone: TimeZone = .current) -> Int64 {
    LocalDay.from(epochMs: nowMs, timeZone: timeZone).startOfDayMs(timeZone: timeZone)
}

/// 三段切分：今天、7天内（前六天）、更早。同段内保持传入顺序。
public func groupSessions(
    _ records: [SessionRecord],
    now: Int64,
    timeZone: TimeZone = .current
) -> [SessionGroup] {
    let today = LocalDay.from(epochMs: now, timeZone: timeZone)
    let todayStart = today.startOfDayMs(timeZone: timeZone)
    let weekStart = today.addingDays(-6, timeZone: timeZone).startOfDayMs(timeZone: timeZone)

    let fresh = records.filter { $0.startedAt >= todayStart }
    let week = records.filter { $0.startedAt >= weekStart && $0.startedAt < todayStart }
    let older = records.filter { $0.startedAt < weekStart }

    var result: [SessionGroup] = []
    if !fresh.isEmpty { result.append(SessionGroup(label: TodayLabel, sessions: fresh)) }
    if !week.isEmpty { result.append(SessionGroup(label: WeekLabel, sessions: week)) }
    if !older.isEmpty { result.append(SessionGroup(label: EarlierLabel, sessions: older)) }
    return result
}

/// 带上次更新时刻的全局记忆记录。
public struct MemoryRecord: Hashable, Sendable {
    public let text: String
    public let updatedAt: Int64

    public init(text: String, updatedAt: Int64) {
        self.text = text
        self.updatedAt = updatedAt
    }
}

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
