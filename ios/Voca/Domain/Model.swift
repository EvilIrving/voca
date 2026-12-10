import Foundation

public enum Speaker: String, Codable, Hashable, Sendable {
    case echo = "Echo"
    case user = "User"
}

public struct PhonemeIssue: Codable, Hashable, Sendable {
    public let word: String
    public let phonetic: String
    public let note: String

    public init(word: String, phonetic: String, note: String) {
        self.word = word
        self.phonetic = phonetic
        self.note = note
    }
}

public struct WordScore: Codable, Hashable, Sendable {
    public let word: String
    public let score: Int

    public init(word: String, score: Int) {
        self.word = word
        self.score = score
    }
}

public struct GrammarFix: Codable, Hashable, Sendable {
    public let original: String
    public let fixed: String
    public let reason: String

    public init(original: String, fixed: String, reason: String) {
        self.original = original
        self.fixed = fixed
        self.reason = reason
    }
}

public struct PronunciationReview: Codable, Hashable, Sendable {
    public let score: Int
    public let note: String
    public let phonemes: [PhonemeIssue]
    public let accuracy: Int?
    public let fluency: Int?
    public let prosody: Int?
    public let words: [WordScore]

    public init(
        score: Int,
        note: String,
        phonemes: [PhonemeIssue] = [],
        accuracy: Int? = nil,
        fluency: Int? = nil,
        prosody: Int? = nil,
        words: [WordScore] = []
    ) {
        self.score = score
        self.note = note
        self.phonemes = phonemes
        self.accuracy = accuracy
        self.fluency = fluency
        self.prosody = prosody
        self.words = words
    }
}

public struct GrammarReview: Codable, Hashable, Sendable {
    public let score: Int
    public let note: String
    public let issues: [GrammarFix]

    public init(score: Int, note: String, issues: [GrammarFix] = []) {
        self.score = score
        self.note = note
        self.issues = issues
    }
}

public enum Register: String, Codable, CaseIterable, Hashable, Sendable {
    case idiomatic = "Idiomatic"
    case advanced = "Advanced"

    public var label: String {
        switch self {
        case .idiomatic: return "地道表达"
        case .advanced: return "高级表达"
        }
    }
}

public struct Rewrite: Codable, Hashable, Sendable {
    public let register: Register
    public let text: String
    public let gloss: String

    public init(register: Register, text: String, gloss: String) {
        self.register = register
        self.text = text
        self.gloss = gloss
    }
}

public struct Review: Codable, Hashable, Sendable {
    public let original: String
    public let grammar: GrammarReview
    public let pronunciation: PronunciationReview?
    public let rewrites: [Rewrite]
    public let chunks: [String]

    public init(
        original: String,
        grammar: GrammarReview,
        pronunciation: PronunciationReview?,
        rewrites: [Rewrite],
        chunks: [String] = []
    ) {
        self.original = original
        self.grammar = grammar
        self.pronunciation = pronunciation
        self.rewrites = rewrites
        self.chunks = chunks
    }

    /// 综合分给气泡角标使用：发音与语法取算术平均四舍五入，无发音分则退回语法分。
    public var overallScore: Int {
        guard let pron = pronunciation else { return grammar.score }
        return Int((Double(pron.score + grammar.score) / 2.0).rounded())
    }
}

public enum AnalysisStatus: String, Codable, Hashable, Sendable {
    case none = "None"
    case pending = "Pending"
    case ready = "Ready"
    case failed = "Failed"
}

public struct Turn: Identifiable, Codable, Hashable, Sendable {
    public let id: String
    public let speaker: Speaker
    public let text: String
    public let review: Review?
    public let audioPath: String?
    public let analysis: AnalysisStatus
    public let saved: Bool
    public let translation: String?
    public let sessionId: String?
    public let durationMs: Int64
    public let seq: Int64

    public init(
        id: String,
        speaker: Speaker,
        text: String,
        review: Review? = nil,
        audioPath: String? = nil,
        analysis: AnalysisStatus = .none,
        saved: Bool = false,
        translation: String? = nil,
        sessionId: String? = nil,
        durationMs: Int64 = 0,
        seq: Int64 = 0
    ) {
        self.id = id
        self.speaker = speaker
        self.text = text
        self.review = review
        self.audioPath = audioPath
        self.analysis = analysis
        self.saved = saved
        self.translation = translation
        self.sessionId = sessionId
        self.durationMs = durationMs
        self.seq = seq
    }
}

/// 语块掌握度：待激活、提示后用出、无提示主动掌握。
public enum VocabMastery: Int, Codable, CaseIterable, Hashable, Sendable {
    case new = 0
    case prompted = 1
    case mastered = 2

    public var code: Int { rawValue }

    public var label: String {
        switch self {
        case .new: return "待激活"
        case .prompted: return "提示后用出"
        case .mastered: return "已主动掌握"
        }
    }

    public static func of(_ code: Int) -> VocabMastery {
        VocabMastery(rawValue: code) ?? .new
    }
}

/// 评测抽屉改写句声学跟读状态：同一时刻只绑定一条改写文本。
public enum ShadowState: Hashable, Sendable {
    case idle
    case recording(targetText: String)
    case assessing(targetText: String)
    case result(targetText: String, review: PronunciationReview)
}

public struct VocabCard: Identifiable, Codable, Hashable, Sendable {
    public let id: String
    public let word: String
    public let phonetic: String
    public let meaning: String
    public let example: String
    public let highlight: String
    public let repeats: Int
    public let lastSeenAt: Int64
    public let mastery: VocabMastery
    public let register: String

    public init(
        id: String,
        word: String,
        phonetic: String,
        meaning: String,
        example: String,
        highlight: String,
        repeats: Int,
        lastSeenAt: Int64 = 0,
        mastery: VocabMastery = .new,
        register: String = ""
    ) {
        self.id = id
        self.word = word
        self.phonetic = phonetic
        self.meaning = meaning
        self.example = example
        self.highlight = highlight
        self.repeats = repeats
        self.lastSeenAt = lastSeenAt
        self.mastery = mastery
        self.register = register
    }

    public var entryType: VocabEntryType {
        word.trimmingCharacters(in: .whitespacesAndNewlines).contains(" ") ? .collocation : .word
    }

    public func tags() -> [VocabTag] {
        [
            VocabTag(text: entryType.label, kind: .type),
            VocabTag(text: "复现 \(repeats) 次", kind: .repeats),
        ]
    }
}

public extension String {
    /// 去除释义末尾模型附带的括号场景注释，收词与读库两头统一经过该清洗。
    func withoutAnnotation() -> String {
        let stripped = replacingOccurrences(
            of: #"[（(][^（()）]*[）)]"#,
            with: "",
            options: .regularExpression
        )
        let trimmed = stripped.trimmingCharacters(in: .whitespacesAndNewlines)
        let trailingPunct = CharacterSet(charactersIn: "，,；;、 ")
        var end = trimmed.endIndex
        while end > trimmed.startIndex {
            let prev = trimmed.index(before: end)
            let scalars = trimmed[prev].unicodeScalars
            if scalars.allSatisfy({ trailingPunct.contains($0) }) {
                end = prev
            } else {
                break
            }
        }
        let cleaned = String(trimmed[..<end])
        return cleaned
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

public enum VocabBucket: String, CaseIterable, Hashable, Sendable {
    case today
    case due
    case earlier

    public var label: String {
        switch self {
        case .today: return "今天"
        case .due: return "待复习"
        case .earlier: return "更早"
        }
    }
}

public enum VocabFilter: String, CaseIterable, Hashable, Sendable {
    case today
    case due
    case all

    public var label: String {
        switch self {
        case .today: return "今天"
        case .due: return "待复习"
        case .all: return "全部"
        }
    }

    fileprivate var bucket: VocabBucket? {
        switch self {
        case .today: return .today
        case .due: return .due
        case .all: return nil
        }
    }
}

public enum VocabEntryType: String, Hashable, Sendable {
    case collocation
    case word

    public var label: String {
        switch self {
        case .collocation: return "地道搭配"
        case .word: return "生词"
        }
    }
}

public enum VocabTagKind: Hashable, Sendable {
    case type
    case repeats
}

public struct VocabTag: Hashable, Sendable {
    public let text: String
    public let kind: VocabTagKind

    public init(text: String, kind: VocabTagKind) {
        self.text = text
        self.kind = kind
    }
}

public struct VocabSection: Identifiable, Hashable, Sendable {
    public let bucket: VocabBucket
    public let cards: [VocabCard]

    public var id: VocabBucket { bucket }

    public init(bucket: VocabBucket, cards: [VocabCard]) {
        self.bucket = bucket
        self.cards = cards
    }
}

public struct VocabCounts: Hashable, Sendable {
    public let today: Int
    public let due: Int
    public let all: Int

    public init(today: Int, due: Int, all: Int) {
        self.today = today
        self.due = due
        self.all = all
    }

    public subscript(_ filter: VocabFilter) -> Int {
        switch filter {
        case .today: return today
        case .due: return due
        case .all: return all
        }
    }
}

public struct VocabPage: Hashable, Sendable {
    public let counts: VocabCounts
    public let sections: [VocabSection]

    public init(counts: VocabCounts, sections: [VocabSection]) {
        self.counts = counts
        self.sections = sections
    }
}

/// 生词库分页口径：按复习状态分档、搜索收窄、筛选决定摊开的档位。
public func buildVocabPage(
    cards: [VocabCard],
    todayStart: Int64,
    filter: VocabFilter,
    query: String = ""
) -> VocabPage {
    let needle = query.trimmingCharacters(in: .whitespacesAndNewlines)
    let matchedCards = needle.isEmpty
        ? cards
        : cards.filter { card in
            card.word.localizedCaseInsensitiveContains(needle) ||
                card.phonetic.localizedCaseInsensitiveContains(needle) ||
                card.meaning.localizedCaseInsensitiveContains(needle)
        }

    var grouped: [VocabBucket: [VocabCard]] = [:]
    for card in matchedCards {
        let bucket: VocabBucket
        if card.lastSeenAt >= todayStart {
            bucket = .today
        } else if card.repeats > 0 {
            bucket = .due
        } else {
            bucket = .earlier
        }
        grouped[bucket, default: []].append(card)
    }

    let sections: [VocabSection] = VocabBucket.allCases.compactMap { bucket in
        guard let raw = grouped[bucket], !raw.isEmpty else { return nil }
        let sorted: [VocabCard]
        switch bucket {
        case .due:
            sorted = raw.sorted { a, b in
                if a.mastery.code != b.mastery.code { return a.mastery.code < b.mastery.code }
                if a.repeats != b.repeats { return a.repeats < b.repeats }
                if a.lastSeenAt != b.lastSeenAt { return a.lastSeenAt < b.lastSeenAt }
                return a.word.lowercased() < b.word.lowercased()
            }
        case .today, .earlier:
            sorted = raw.sorted { a, b in
                if a.lastSeenAt != b.lastSeenAt { return a.lastSeenAt > b.lastSeenAt }
                return a.word.lowercased() < b.word.lowercased()
            }
        }
        guard filter == .all || filter.bucket == bucket else { return nil }
        return VocabSection(bucket: bucket, cards: sorted)
    }

    let counts = VocabCounts(
        today: grouped[.today]?.count ?? 0,
        due: grouped[.due]?.count ?? 0,
        all: matchedCards.count
    )
    return VocabPage(counts: counts, sections: sections)
}

/// 设置页四组独立服务：语音识别、对话与分析、语音合成、发音评测。
public enum ProviderGroup: String, CaseIterable, Hashable, Sendable {
    case asr
    case text
    case tts
    case assessor
}

public struct ProviderLine: Identifiable, Hashable, Sendable {
    public let group: ProviderGroup
    public let key: String
    public let name: String
    public let detail: String
    public let configured: Bool
    public let active: Bool

    public var id: String { "\(group.rawValue):\(key)" }

    public init(
        group: ProviderGroup,
        key: String,
        name: String,
        detail: String,
        configured: Bool,
        active: Bool
    ) {
        self.group = group
        self.key = key
        self.name = name
        self.detail = detail
        self.configured = configured
        self.active = active
    }
}
