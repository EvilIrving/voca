import Foundation

/// 本地日历日（无时分秒，避免夏令时与时区边界误差），与 Java/Android `LocalDate` 对齐。
public struct LocalDay: Hashable, Comparable, Codable, Sendable {
    public let year: Int
    public let month: Int
    public let day: Int

    public init(year: Int, month: Int, day: Int) {
        self.year = year
        self.month = month
        self.day = day
    }

    public static func < (lhs: LocalDay, rhs: LocalDay) -> Bool {
        if lhs.year != rhs.year { return lhs.year < rhs.year }
        if lhs.month != rhs.month { return lhs.month < rhs.month }
        return lhs.day < rhs.day
    }

    public static func from(epochMs: Int64, timeZone: TimeZone = .current) -> LocalDay {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        let date = Date(timeIntervalSince1970: Double(epochMs) / 1000.0)
        let comps = cal.dateComponents([.year, .month, .day], from: date)
        return LocalDay(year: comps.year ?? 1970, month: comps.month ?? 1, day: comps.day ?? 1)
    }

    public func addingDays(_ delta: Int, timeZone: TimeZone = .current) -> LocalDay {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        let base = startOfDayDate(timeZone: timeZone)
        guard let next = cal.date(byAdding: .day, value: delta, to: base) else { return self }
        let comps = cal.dateComponents([.year, .month, .day], from: next)
        return LocalDay(year: comps.year ?? year, month: comps.month ?? month, day: comps.day ?? day)
    }

    /// ISO 星期序号：周一 = 1，周日 = 7。
    public func isoWeekday(timeZone: TimeZone = .current) -> Int {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        let wd = cal.component(.weekday, from: startOfDayDate(timeZone: timeZone))
        // Calendar: 1=Sun, 2=Mon..7=Sat -> ISO: 1=Mon..7=Sun
        return ((wd + 5) % 7) + 1
    }

    public func startOfDayDate(timeZone: TimeZone = .current) -> Date {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        var comps = DateComponents()
        comps.year = year
        comps.month = month
        comps.day = day
        comps.hour = 0
        comps.minute = 0
        comps.second = 0
        return cal.date(from: comps) ?? Date(timeIntervalSince1970: 0)
    }

    public func startOfDayMs(timeZone: TimeZone = .current) -> Int64 {
        Int64((startOfDayDate(timeZone: timeZone).timeIntervalSince1970 * 1000.0).rounded())
    }
}

/// 一天练了多长落哪一档：有练习即点亮，<5m 最浅，5–14m 一档，15–29m 一档，≥30m 最深。
public enum CheckInLevel: Int, CaseIterable, Hashable, Sendable {
    case none = 0
    case light = 1
    case steady = 2
    case solid = 3
    case deep = 4
}

public struct CheckInDay: Identifiable, Hashable, Sendable {
    public let date: LocalDay
    public let activeMs: Int64
    public let level: CheckInLevel

    public var id: LocalDay { date }
    public var minutes: Int { Int(activeMs / 60_000) }

    public init(date: LocalDay, activeMs: Int64, level: CheckInLevel) {
        self.date = date
        self.activeMs = activeMs
        self.level = level
    }

    /// 点中某一格时的读数：日期加当天说过的长度，不足一分钟写秒。
    public func readout() -> String {
        let head = "\(date.month)月\(date.day)日 · "
        if activeMs <= 0 { return "\(head)0 分" }
        if activeMs < 60_000 { return "\(head)\(activeMs / 1_000) 秒" }
        return "\(head)\(minutes) 分"
    }
}

/// 二十六周乘七天的热力图：按列存，每列一周、行首是周一。
public struct CheckInWeeks: Hashable, Sendable {
    public static let columns = 26
    public static let rows = 7
    private static let monthLabelGap = 4

    public let weeks: [[CheckInDay]]
    public let activeDays: Int
    public let totalMs: Int64

    public init(weeks: [[CheckInDay]], activeDays: Int, totalMs: Int64) {
        self.weeks = weeks
        self.activeDays = activeDays
        self.totalMs = totalMs
    }

    public func monthLabels() -> [CheckInMonthLabel] {
        var labels: [CheckInMonthLabel] = []
        var lastMonth = -1
        var lastColumn = -Self.monthLabelGap
        for (column, days) in weeks.enumerated() {
            guard let first = days.first else { continue }
            let month = first.date.month
            if month == lastMonth { continue }
            lastMonth = month
            if column - lastColumn < Self.monthLabelGap { continue }
            labels.append(CheckInMonthLabel(column: column, label: "\(month)月"))
            lastColumn = column
        }
        return labels
    }

    public func summary() -> String {
        let hours = totalMs / 3_600_000
        let minutes = (totalMs % 3_600_000) / 60_000
        let seconds = (totalMs % 60_000) / 1_000
        let body: String
        if hours > 0 {
            body = "\(hours) 时 \(minutes) 分"
        } else if minutes > 0 {
            body = "\(minutes) 分"
        } else {
            body = "\(seconds) 秒"
        }
        return "共 \(activeDays) 天 · \(body)"
    }

    /// 连续打卡天数：今日尚未开口时从昨日起算，避免新一天刚开始就归零。
    public func currentStreakDays(now: Int64, timeZone: TimeZone = .current) -> Int {
        guard !weeks.isEmpty else { return 0 }
        var activeByDate: [LocalDay: Int64] = [:]
        for column in weeks {
            for day in column {
                activeByDate[day.date] = day.activeMs
            }
        }
        let today = LocalDay.from(epochMs: now, timeZone: timeZone)
        var cursor = (activeByDate[today] ?? 0) > 0 ? today : today.addingDays(-1, timeZone: timeZone)
        var streak = 0
        while (activeByDate[cursor] ?? 0) > 0 {
            streak += 1
            cursor = cursor.addingDays(-1, timeZone: timeZone)
        }
        return streak
    }

    public func todayMinutes(now: Int64, timeZone: TimeZone = .current) -> Int {
        let today = LocalDay.from(epochMs: now, timeZone: timeZone)
        for column in weeks {
            if let hit = column.first(where: { $0.date == today }) {
                return hit.minutes
            }
        }
        return 0
    }

    public func totalHoursFormatted() -> String {
        let hours = Double(max(0, totalMs)) / 3_600_000.0
        return String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), hours)
    }
}

public struct SpokenTurn: Hashable, Sendable {
    public let endedAt: Int64
    public let durationMs: Int64

    public init(endedAt: Int64, durationMs: Int64) {
        self.endedAt = endedAt
        self.durationMs = durationMs
    }
}

public struct PracticeBlock: Hashable, Sendable {
    public let from: Int64
    public let to: Int64

    public var durationMs: Int64 { to - from }

    public init(from: Int64, to: Int64) {
        self.from = from
        self.to = to
    }
}

public let IdleGapMs: Int64 = 5 * 60_000

public struct PracticeSession: Hashable, Sendable {
    public let turns: [SpokenTurn]

    public init(turns: [SpokenTurn]) {
        self.turns = turns
    }

    public func practiceBlocks() -> [PracticeBlock] {
        let spans = turns
            .filter { $0.durationMs > 0 }
            .map { ($0.endedAt - $0.durationMs, $0.endedAt) }
            .sorted { $0.0 < $1.0 }
        var blocks: [PracticeBlock] = []
        blocks.reserveCapacity(spans.count)
        for (from, to) in spans {
            if let last = blocks.last, from - last.to <= IdleGapMs {
                blocks[blocks.count - 1] = PracticeBlock(from: last.from, to: max(last.to, to))
            } else {
                blocks.append(PracticeBlock(from: from, to: to))
            }
        }
        return blocks
    }
}

public struct CheckInMonthLabel: Identifiable, Hashable, Sendable {
    public let column: Int
    public let label: String

    public var id: Int { column }

    public init(column: Int, label: String) {
        self.column = column
        self.label = label
    }
}

public func checkInLevel(durationMs: Int64) -> CheckInLevel {
    if durationMs <= 0 { return .none }
    if durationMs < 5 * 60_000 { return .light }
    if durationMs < 15 * 60_000 { return .steady }
    if durationMs < 30 * 60_000 { return .solid }
    return .deep
}

private func firstMonday(now: Int64, timeZone: TimeZone, columns: Int) -> LocalDay {
    let today = LocalDay.from(epochMs: now, timeZone: timeZone)
    let daysSinceMonday = today.isoWeekday(timeZone: timeZone) - 1
    let thisMonday = today.addingDays(-daysSinceMonday, timeZone: timeZone)
    return thisMonday.addingDays(-(columns - 1) * 7, timeZone: timeZone)
}

public func checkInWindowStart(
    now: Int64,
    timeZone: TimeZone = .current,
    columns: Int = CheckInWeeks.columns
) -> Int64 {
    firstMonday(now: now, timeZone: timeZone, columns: columns).startOfDayMs(timeZone: timeZone)
}

public func buildCheckInWeeks(
    sessions: [PracticeSession],
    now: Int64,
    timeZone: TimeZone = .current,
    columns: Int = CheckInWeeks.columns
) -> CheckInWeeks {
    let today = LocalDay.from(epochMs: now, timeZone: timeZone)
    let startMonday = firstMonday(now: now, timeZone: timeZone, columns: columns)
    let windowStart = startMonday.startOfDayMs(timeZone: timeZone)

    var millisByDay: [LocalDay: Int64] = [:]
    for session in sessions {
        for block in session.practiceBlocks() {
            var cursor = max(block.from, windowStart)
            let until = min(block.to, now)
            while cursor < until {
                let day = LocalDay.from(epochMs: cursor, timeZone: timeZone)
                let nextMidnight = day.addingDays(1, timeZone: timeZone).startOfDayMs(timeZone: timeZone)
                let end = min(until, nextMidnight)
                millisByDay[day, default: 0] += (end - cursor)
                cursor = end
            }
        }
    }

    var activeDays = 0
    var totalMs: Int64 = 0
    var weeks: [[CheckInDay]] = []
    weeks.reserveCapacity(columns)

    for col in 0..<columns {
        let monday = startMonday.addingDays(col * 7, timeZone: timeZone)
        var week: [CheckInDay] = []
        week.reserveCapacity(CheckInWeeks.rows)
        for row in 0..<CheckInWeeks.rows {
            let date = monday.addingDays(row, timeZone: timeZone)
            let active: Int64 = (date > today) ? 0 : (millisByDay[date] ?? 0)
            let level = checkInLevel(durationMs: active)
            if level != .none {
                activeDays += 1
                totalMs += active
            }
            week.append(CheckInDay(date: date, activeMs: active, level: level))
        }
        weeks.append(week)
    }

    return CheckInWeeks(weeks: weeks, activeDays: activeDays, totalMs: totalMs)
}
