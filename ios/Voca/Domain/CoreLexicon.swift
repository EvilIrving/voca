import Foundation

public let CoreLexiconAssetName = "lexicon"
public let MinProfileTokens = 30
public let MinProfileActiveWords = 15

public enum CefrLevel: Int, CaseIterable, Codable, Hashable, Sendable {
    case a1 = 1
    case a2 = 2
    case b1 = 3
    case b2 = 4

    public var code: Int { rawValue }

    public var label: String {
        switch self {
        case .a1: return "A1"
        case .a2: return "A2"
        case .b1: return "B1"
        case .b2: return "B2"
        }
    }

    public var next: CefrLevel {
        switch self {
        case .a1: return .a2
        case .a2: return .b1
        case .b1: return .b2
        case .b2: return .b2
        }
    }

    public static func parse(_ raw: String?) -> CefrLevel? {
        switch raw?.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
        case "A1": return .a1
        case "A2": return .a2
        case "B1": return .b1
        case "B2": return .b2
        default: return nil
        }
    }
}

public struct LexiconEntry: Hashable, Sendable {
    public let word: String
    public let cefr: CefrLevel?
    public let spoken: Int
    public let written: Int
    public let awl: Int
    public let forms: [String]

    public init(
        word: String,
        cefr: CefrLevel? = nil,
        spoken: Int = 0,
        written: Int = 0,
        awl: Int = 0,
        forms: [String] = []
    ) {
        self.word = word
        self.cefr = cefr
        self.spoken = spoken
        self.written = written
        self.awl = awl
        self.forms = forms
    }

    public var isSpoken: Bool { (1...3).contains(spoken) }
    public var isWrittenOnly: Bool { spoken == 0 && (1...3).contains(written) }
    public var isAcademic: Bool { (1...10).contains(awl) }
    public var isMultiWord: Bool { word.contains(" ") }

    public func tagSummary() -> String {
        var tags: [String] = []
        if let cefr { tags.append(cefr.label) }
        if isSpoken { tags.append("S\(spoken)") }
        if isAcademic { tags.append("AWL-\(awl)") }
        return tags.joined(separator: "/")
    }
}

public struct LexiconProfile: Hashable, Sendable {
    public static let empty = LexiconProfile()

    public let totalSpokenTokens: Int
    public let activeWords: Set<String>
    public let activeAwlFamilies: Set<String>
    public let cefrCounts: [CefrLevel: Int]
    public let spokenBandCounts: [Int: Int]
    public let currentLevel: CefrLevel
    public let nextTargetLevel: CefrLevel
    public let nextSpokenBand: Int
    public let enoughData: Bool

    public var awlCount: Int { activeAwlFamilies.count }

    public init(
        totalSpokenTokens: Int = 0,
        activeWords: Set<String> = [],
        activeAwlFamilies: Set<String> = [],
        cefrCounts: [CefrLevel: Int] = [:],
        spokenBandCounts: [Int: Int] = [:],
        currentLevel: CefrLevel = .a1,
        nextTargetLevel: CefrLevel = .a2,
        nextSpokenBand: Int = 1,
        enoughData: Bool = false
    ) {
        self.totalSpokenTokens = totalSpokenTokens
        self.activeWords = activeWords
        self.activeAwlFamilies = activeAwlFamilies
        self.cefrCounts = cefrCounts
        self.spokenBandCounts = spokenBandCounts
        self.currentLevel = currentLevel
        self.nextTargetLevel = nextTargetLevel
        self.nextSpokenBand = nextSpokenBand
        self.enoughData = enoughData
    }
}

private struct RawLexiconDoc: Decodable {
    let entries: [RawLexiconEntry]?
}

private struct RawLexiconEntry: Decodable {
    let w: String
    let c: String?
    let s: Int?
    let r: Int?
    let a: Int?
    let f: [String]?
}

/// 端侧离线核心词库引擎（合并牛津 3000、朗文 3000 与 AWL 570 词族）：
/// 零 token 消耗完成词汇画像诊断、i+1 扩词挑选与异步分析生词排序。
public final class CoreLexicon: Sendable {
    public static let empty = CoreLexicon(entries: [])

    public let entries: [LexiconEntry]
    private let byWord: [String: LexiconEntry]
    private let awlFamilyByForm: [String: String]
    private let multiWordEntries: [([String], LexiconEntry)]

    public init(entries: [LexiconEntry]) {
        self.entries = entries
        var singleMap: [String: LexiconEntry] = Dictionary(minimumCapacity: entries.count)
        var awlMap: [String: String] = Dictionary(minimumCapacity: 3_200)
        var multi: [([String], LexiconEntry)] = []

        for entry in entries {
            let key = entry.word.lowercased()
            if entry.isMultiWord {
                let parts = tokenizeLexiconText(key)
                if parts.count >= 2 { multi.append((parts, entry)) }
            } else {
                singleMap[key] = entry
            }
            if entry.isAcademic {
                awlMap[key] = key
                for form in entry.forms {
                    let norm = form.lowercased()
                    if !norm.isEmpty && awlMap[norm] == nil {
                        awlMap[norm] = key
                    }
                }
            }
        }
        self.byWord = singleMap
        self.awlFamilyByForm = awlMap
        self.multiWordEntries = multi
    }

    public var isEmpty: Bool { entries.isEmpty }

    public func lookup(_ rawWord: String) -> LexiconEntry? {
        resolveSingleWord(rawWord.lowercased().trimmingCharacters(in: .whitespacesAndNewlines))
    }

    public func awlFamilyOf(_ rawWord: String) -> String? {
        let norm = rawWord.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        guard !norm.isEmpty else { return nil }
        if let direct = awlFamilyByForm[norm] { return direct }
        for uk in ukSpellingCandidates(norm) {
            if let hit = awlFamilyByForm[uk] { return hit }
        }
        guard let resolved = resolveSingleWord(norm) else { return nil }
        return resolved.isAcademic ? resolved.word : awlFamilyByForm[resolved.word]
    }

    public func diagnose(_ userTexts: [String]) -> LexiconProfile {
        guard !isEmpty else { return .empty }
        var totalTokens = 0
        var activeWords = Set<String>()
        var activeAwl = Set<String>()
        for text in userTexts {
            totalTokens += collectFromText(text, activeWords: &activeWords, activeAwl: &activeAwl)
        }
        return buildProfile(totalTokens: totalTokens, activeWords: activeWords, activeAwl: activeAwl)
    }

    public func extend(_ current: LexiconProfile, userText: String) -> LexiconProfile {
        guard !isEmpty, !userText.isBlank else { return current }
        var activeWords = current.activeWords
        var activeAwl = current.activeAwlFamilies
        let addedTokens = collectFromText(userText, activeWords: &activeWords, activeAwl: &activeAwl)
        guard addedTokens > 0 else { return current }
        return buildProfile(
            totalTokens: current.totalSpokenTokens + addedTokens,
            activeWords: activeWords,
            activeAwl: activeAwl
        )
    }

    public func selectExpansionWords(
        profile: LexiconProfile,
        savedVocab: [VocabCard],
        recentAssistantTurns: [String],
        academicIntent: Bool,
        limit: Int = MaxRecallChunks,
        seed: Int64 = 0
    ) -> [LexiconEntry] {
        guard !isEmpty, limit > 0 else { return [] }

        var excludedWords = profile.activeWords
        var excludedAwl = profile.activeAwlFamilies
        for card in savedVocab {
            _ = collectFromText(card.word, activeWords: &excludedWords, activeAwl: &excludedAwl)
        }
        for turn in recentAssistantTurns {
            _ = collectFromText(turn, activeWords: &excludedWords, activeAwl: &excludedAwl)
        }

        let eligibleBase = entries.filter { entry in
            !entry.isMultiWord &&
                entry.word.count >= 4 &&
                !FunctionStopwords.contains(entry.word) &&
                !excludedWords.contains(entry.word) &&
                (!entry.isAcademic || !excludedAwl.contains(entry.word))
        }
        guard !eligibleBase.isEmpty else { return [] }

        var picked: [LexiconEntry] = []
        var pickedWords = Set<String>()
        var rng = SeededRNG(seed: UInt64(bitPattern: seed))

        let wantAcademic = academicIntent || (profile.enoughData && profile.currentLevel == .b2)
        if wantAcademic && picked.count < limit {
            let awlPool = eligibleBase.filter(\.isAcademic)
            let awlTier: [LexiconEntry]
            let sLow = awlPool.filter { $0.isSpoken && $0.awl <= 5 }
            if !sLow.isEmpty {
                awlTier = sLow
            } else {
                let sAll = awlPool.filter(\.isSpoken)
                if !sAll.isEmpty {
                    awlTier = sAll
                } else {
                    let low = awlPool.filter { $0.awl <= 5 }
                    awlTier = low.isEmpty ? awlPool : low
                }
            }
            for item in pickDeterministic(pool: awlTier, count: 1, rng: &rng, pickedWords: pickedWords) {
                picked.append(item)
                pickedWords.insert(item.word)
            }
        }

        if picked.count < limit {
            let spokenPool = eligibleBase.filter { $0.isSpoken && !pickedWords.contains($0.word) }
            let targetCefr: CefrLevel = profile.enoughData ? profile.nextTargetLevel : .a2
            let targetBand: Int = profile.enoughData ? profile.nextSpokenBand : 1

            let tiers: [[LexiconEntry]] = [
                spokenPool.filter { $0.cefr == targetCefr && $0.spoken == targetBand },
                spokenPool.filter { $0.cefr == targetCefr },
                spokenPool.filter { $0.spoken == targetBand },
                spokenPool.filter { $0.cefr == profile.currentLevel && $0.spoken <= targetBand + 1 },
                spokenPool,
            ]
            for tier in tiers {
                let need = limit - picked.count
                if need <= 0 { break }
                let fresh = tier.filter { !pickedWords.contains($0.word) }
                for item in pickDeterministic(pool: fresh, count: need, rng: &rng, pickedWords: pickedWords) {
                    picked.append(item)
                    pickedWords.insert(item.word)
                }
            }
        }

        return picked
    }

    public func rankAnalysisVocab(_ cards: [VocabCard], academicIntent: Bool = false) -> [VocabCard] {
        guard !isEmpty, cards.count > 1 else { return cards }
        return cards.enumerated()
            .sorted { a, b in
                let sa = scoreVocabCard(a.element, academicIntent: academicIntent)
                let sb = scoreVocabCard(b.element, academicIntent: academicIntent)
                if sa != sb { return sa > sb }
                return a.offset < b.offset
            }
            .map(\.element)
    }

    public static func parse(_ rawJson: String) -> CoreLexicon {
        let trimmed = rawJson.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty,
              let data = trimmed.data(using: .utf8),
              let doc = try? JSONDecoder().decode(RawLexiconDoc.self, from: data),
              let rawEntries = doc.entries else {
            return .empty
        }
        let parsed: [LexiconEntry] = rawEntries.compactMap { raw in
            let word = raw.w.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard !word.isEmpty else { return nil }
            let s = max(0, min(3, raw.s ?? 0))
            let r = max(0, min(3, raw.r ?? 0))
            let a = max(0, min(10, raw.a ?? 0))
            let forms = (raw.f ?? [])
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
                .filter { !$0.isEmpty }
            return LexiconEntry(
                word: word,
                cefr: CefrLevel.parse(raw.c),
                spoken: s,
                written: r,
                awl: a,
                forms: forms
            )
        }
        return CoreLexicon(entries: parsed)
    }

    public static func loadBundled(bundle: Bundle = .main) -> CoreLexicon {
        let url = bundle.url(forResource: CoreLexiconAssetName, withExtension: "json")
            ?? Bundle(for: CoreLexicon.self).url(forResource: CoreLexiconAssetName, withExtension: "json")
        guard let url, let raw = try? String(contentsOf: url, encoding: .utf8) else {
            return .empty
        }
        return parse(raw)
    }

    private func scoreVocabCard(_ card: VocabCard, academicIntent: Bool) -> Int {
        let tokens = expandContractedTokens(tokenizeLexiconText(card.word))
        guard !tokens.isEmpty else { return 0 }
        let filtered = tokens.filter { $0.count >= 3 && !FunctionStopwords.contains($0) }
        let contentTokens = filtered.isEmpty ? tokens : filtered
        let isChunk = tokens.count >= 2

        var bestSpokenBonus = 0
        var hasCefr = false
        var bestAwlBonus = 0
        var allWrittenOnly = true

        for token in contentTokens {
            let entry = resolveSingleWord(token)
            let awlFamily = awlFamilyOf(token)
            if let entry {
                if entry.isSpoken {
                    allWrittenOnly = false
                    let spokenScore: Int
                    switch entry.spoken {
                    case 1: spokenScore = 30
                    case 2: spokenScore = 25
                    case 3: spokenScore = 18
                    default: spokenScore = 0
                    }
                    if spokenScore > bestSpokenBonus { bestSpokenBonus = spokenScore }
                } else if !entry.isWrittenOnly {
                    allWrittenOnly = false
                }
                if entry.cefr != nil { hasCefr = true }
                if entry.isAcademic {
                    let awlScore = (academicIntent ? 35 : 14) + (11 - entry.awl)
                    if awlScore > bestAwlBonus { bestAwlBonus = awlScore }
                }
            } else {
                allWrittenOnly = false
            }
            if let awlFamily, bestAwlBonus == 0 {
                let sublist = byWord[awlFamily]?.awl ?? 5
                let awlScore = (academicIntent ? 35 : 14) + (11 - sublist)
                if awlScore > bestAwlBonus { bestAwlBonus = awlScore }
            }
        }

        var score = bestSpokenBonus + bestAwlBonus + (hasCefr ? 10 : 0)
        if isChunk { score += 20 }
        if !isChunk && allWrittenOnly && !(academicIntent && bestAwlBonus > 0) {
            score -= 25
        }
        return score
    }

    private func collectFromText(
        _ text: String,
        activeWords: inout Set<String>,
        activeAwl: inout Set<String>
    ) -> Int {
        let rawTokens = tokenizeLexiconText(text)
        guard !rawTokens.isEmpty else { return 0 }
        let tokens = expandContractedTokens(rawTokens)
        for token in tokens {
            if let entry = resolveSingleWord(token) {
                activeWords.insert(entry.word)
                if entry.isAcademic { activeAwl.insert(entry.word) }
            }
            if let family = awlFamilyOf(token) {
                activeAwl.insert(family)
            }
        }
        if rawTokens.count >= 2 && !multiWordEntries.isEmpty {
            for (parts, entry) in multiWordEntries {
                if containsSequence(haystack: rawTokens, needle: parts) {
                    activeWords.insert(entry.word)
                    if entry.isAcademic { activeAwl.insert(entry.word) }
                }
            }
        }
        return tokens.count
    }

    private func buildProfile(
        totalTokens: Int,
        activeWords: Set<String>,
        activeAwl: Set<String>
    ) -> LexiconProfile {
        var cefrCounts: [CefrLevel: Int] = [.a1: 0, .a2: 0, .b1: 0, .b2: 0]
        var spokenCounts: [Int: Int] = [1: 0, 2: 0, 3: 0]

        for word in activeWords {
            guard let entry = byWord[word] ?? multiWordEntries.first(where: { $0.1.word == word })?.1 else {
                continue
            }
            if let level = entry.cefr {
                cefrCounts[level, default: 0] += 1
            }
            if entry.isSpoken {
                spokenCounts[entry.spoken, default: 0] += 1
            }
        }

        let enoughData = totalTokens >= MinProfileTokens && activeWords.count >= MinProfileActiveWords
        let currentLevel = enoughData ? estimateCefrLevel(cefrCounts) : .a1
        let nextLevel = currentLevel.next
        let s1Count = spokenCounts[1] ?? 0
        let nextSpokenBand: Int
        switch currentLevel {
        case .a1: nextSpokenBand = s1Count < 80 ? 1 : 2
        case .a2: nextSpokenBand = 2
        case .b1: nextSpokenBand = (spokenCounts[2] ?? 0) < 60 ? 2 : 3
        case .b2: nextSpokenBand = 3
        }

        return LexiconProfile(
            totalSpokenTokens: totalTokens,
            activeWords: activeWords,
            activeAwlFamilies: activeAwl,
            cefrCounts: cefrCounts,
            spokenBandCounts: spokenCounts,
            currentLevel: currentLevel,
            nextTargetLevel: nextLevel,
            nextSpokenBand: nextSpokenBand,
            enoughData: enoughData
        )
    }

    private func estimateCefrLevel(_ counts: [CefrLevel: Int]) -> CefrLevel {
        let a1 = counts[.a1] ?? 0
        let a2 = counts[.a2] ?? 0
        let b1 = counts[.b1] ?? 0
        let b2 = counts[.b2] ?? 0
        let total = a1 + a2 + b1 + b2
        guard total > 0 else { return .a1 }

        let b1Plus = b1 + b2
        let a2Plus = a2 + b1Plus
        let b2Share = Double(b2) / Double(total)
        let b1PlusShare = Double(b1Plus) / Double(total)
        let a2PlusShare = Double(a2Plus) / Double(total)

        if (b2 >= 16 && b2Share >= 0.08) || (b2 >= 28 && b1PlusShare >= 0.18) { return .b2 }
        if (b1Plus >= 18 && b1PlusShare >= 0.12) || (b1Plus >= 35 && b1PlusShare >= 0.09) { return .b1 }
        if (a2Plus >= 12 && a2PlusShare >= 0.16) || a2Plus >= 30 { return .a2 }
        return .a1
    }

    private func resolveSingleWord(_ token: String) -> LexiconEntry? {
        guard !token.isEmpty else { return nil }
        if let direct = byWord[token] { return direct }
        if let lemma = IrregularLemmas[token], let hit = byWord[lemma] { return hit }
        for uk in ukSpellingCandidates(token) {
            if let hit = byWord[uk] { return hit }
        }
        for stem in regularStemCandidates(token) {
            if let hit = byWord[stem] { return hit }
            for uk in ukSpellingCandidates(stem) {
                if let hit = byWord[uk] { return hit }
            }
        }
        return nil
    }
}

public func hasAcademicIntent(rolePrompt: String, memory: String) -> Bool {
    let combined = "\(rolePrompt.lowercased())\n\(memory.lowercased())"
    return AcademicKeywords.contains { combined.contains($0) }
}

public func lexiconProfileSummary(_ profile: LexiconProfile) -> String? {
    guard profile.enoughData else { return nil }
    let a1 = profile.cefrCounts[.a1] ?? 0
    let a2 = profile.cefrCounts[.a2] ?? 0
    let b1 = profile.cefrCounts[.b1] ?? 0
    let b2 = profile.cefrCounts[.b2] ?? 0
    let s1 = profile.spokenBandCounts[1] ?? 0
    let s2 = profile.spokenBandCounts[2] ?? 0
    let s3 = profile.spokenBandCounts[3] ?? 0
    return "本机词库统计：累计主动说出 \(profile.activeWords.count) 个核心词"
        + "（A1 \(a1)、A2 \(a2)、B1 \(b1)、B2 \(b2)；朗文口语 S1 \(s1)、S2 \(s2)、S3 \(s3)；AWL 学术词族 \(profile.awlCount) 个），"
        + "当前主动表达处于 \(profile.currentLevel.label)，下一阶段优先激活 \(profile.nextTargetLevel.label) 与 S\(profile.nextSpokenBand) 高频口语词。"
}

public func expansionPromptBlock(
    words: [LexiconEntry],
    profile: LexiconProfile,
    academicIntent: Bool = false
) -> String {
    guard !words.isEmpty else { return "" }
    let items = words.map { entry -> String in
        let tag = entry.tagSummary()
        return tag.isEmpty ? entry.word : "\(entry.word)（\(tag)）"
    }.joined(separator: "、")
    let levelHint = profile.enoughData
        ? "对方当前主动口语处于 \(profile.currentLevel.label)"
        : "本场为初期探索阶段"
    let styleHint = academicIntent ? "兼顾自然口语与学术表达" : "优先日常现代口语"
    return "\(levelHint)，以下最多三条是尚未被对方主动说出的候选高频词（\(styleHint)）：\(items)。\n"
        + "规则：不要孤立报单词、不要当堂考释义，只在话题自然契合时每轮最多挑选其中一条编织成地道语块或常见搭配融入你的口语回复，话题不贴合就直接跳过。"
}

private struct SeededRNG {
    private var state: UInt64

    init(seed: UInt64) {
        self.state = seed == 0 ? 0x9E3779B97F4A7C15 : seed
    }

    mutating func nextInt(upperBound: Int) -> Int {
        guard upperBound > 1 else { return 0 }
        state &+= 0x9E3779B97F4A7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9
        z = (z ^ (z >> 27)) &* 0x94D049BB133111EB
        z = z ^ (z >> 31)
        return Int(z % UInt64(upperBound))
    }
}

private func pickDeterministic(
    pool: [LexiconEntry],
    count: Int,
    rng: inout SeededRNG,
    pickedWords: Set<String>
) -> [LexiconEntry] {
    guard count > 0, !pool.isEmpty else { return [] }
    let candidates = pool.filter { !pickedWords.contains($0.word) }
    if candidates.count <= count { return candidates }
    var mutable = candidates.sorted { $0.word < $1.word }
    for i in 0..<count {
        let j = i + rng.nextInt(upperBound: mutable.count - i)
        mutable.swapAt(i, j)
    }
    return Array(mutable.prefix(count))
}

private let lexiconTokenRegex = try! NSRegularExpression(pattern: #"[a-z]+(?:[-'][a-z]+)*"#)

func tokenizeLexiconText(_ raw: String) -> [String] {
    let lower = raw.lowercased()
    let ns = lower as NSString
    let matches = lexiconTokenRegex.matches(in: lower, range: NSRange(location: 0, length: ns.length))
    return matches.map { ns.substring(with: $0.range) }
}

private func expandContractedTokens(_ tokens: [String]) -> [String] {
    var out: [String] = []
    out.reserveCapacity(tokens.count + 4)
    for token in tokens {
        guard token.contains("'") else {
            out.append(token)
            continue
        }
        if token == "o'clock" {
            out.append(token)
        } else if token == "can't" {
            out.append("can"); out.append("not")
        } else if token == "won't" {
            out.append("will"); out.append("not")
        } else if token == "shan't" {
            out.append("shall"); out.append("not")
        } else if token.hasSuffix("n't") && token.count > 3 {
            out.append(String(token.dropLast(3))); out.append("not")
        } else if token.hasSuffix("'m") && token.count > 2 {
            out.append(String(token.dropLast(2))); out.append("be")
        } else if token.hasSuffix("'re") && token.count > 3 {
            out.append(String(token.dropLast(3))); out.append("be")
        } else if token.hasSuffix("'ve") && token.count > 3 {
            out.append(String(token.dropLast(3))); out.append("have")
        } else if token.hasSuffix("'ll") && token.count > 3 {
            out.append(String(token.dropLast(3))); out.append("will")
        } else if token.hasSuffix("'d") && token.count > 2 {
            out.append(String(token.dropLast(2))); out.append("would")
        } else if token.hasSuffix("'s") && token.count > 2 {
            out.append(String(token.dropLast(2)))
        } else {
            out.append(token)
        }
    }
    return out
}

private func containsSequence(haystack: [String], needle: [String]) -> Bool {
    guard !needle.isEmpty, haystack.count >= needle.count else { return false }
    let lastStart = haystack.count - needle.count
    for start in 0...lastStart {
        var matched = true
        for i in 0..<needle.count {
            if haystack[start + i] != needle[i] {
                matched = false
                break
            }
        }
        if matched { return true }
    }
    return false
}

private func ukSpellingCandidates(_ token: String) -> [String] {
    var out: [String] = []
    if token.hasSuffix("ize") && token.count > 4 { out.append(String(token.dropLast(3)) + "ise") }
    if token.hasSuffix("ized") && token.count > 5 { out.append(String(token.dropLast(4)) + "ised") }
    if token.hasSuffix("izing") && token.count > 6 { out.append(String(token.dropLast(5)) + "ising") }
    if token.hasSuffix("izes") && token.count > 5 { out.append(String(token.dropLast(4)) + "ises") }
    if token.hasSuffix("ization") && token.count > 8 { out.append(String(token.dropLast(7)) + "isation") }
    if token.hasSuffix("yze") && token.count > 4 { out.append(String(token.dropLast(3)) + "yse") }
    if token.hasSuffix("yzed") && token.count > 5 { out.append(String(token.dropLast(4)) + "ysed") }
    if token.hasSuffix("yzing") && token.count > 6 { out.append(String(token.dropLast(5)) + "ysing") }
    if token.hasSuffix("or") && token.count > 4 { out.append(String(token.dropLast(2)) + "our") }
    if token.hasSuffix("ors") && token.count > 5 { out.append(String(token.dropLast(3)) + "ours") }
    if token.hasSuffix("er") && token.count > 4 && UsReWords.contains(token) {
        out.append(String(token.dropLast(2)) + "re")
    }
    return out
}

private func regularStemCandidates(_ token: String) -> [String] {
    guard token.count >= 4 else { return [] }
    var out: [String] = []
    if token.hasSuffix("ies") && token.count > 4 { out.append(String(token.dropLast(3)) + "y") }
    if token.hasSuffix("ied") && token.count > 4 { out.append(String(token.dropLast(3)) + "y") }
    if token.hasSuffix("ing") && token.count > 5 {
        let base = String(token.dropLast(3))
        out.append(base)
        out.append("\(base)e")
        if base.count >= 3, let last = base.last, base[base.index(base.endIndex, offsetBy: -2)] == last {
            out.append(String(base.dropLast()))
        }
    }
    if token.hasSuffix("ed") && token.count > 4 {
        let base = String(token.dropLast(2))
        out.append(base)
        out.append("\(base)e")
        if base.count >= 3, let last = base.last, base[base.index(base.endIndex, offsetBy: -2)] == last {
            out.append(String(base.dropLast()))
        }
    }
    if token.hasSuffix("es") && token.count > 4 {
        out.append(String(token.dropLast(2)))
        out.append(String(token.dropLast(1)))
    } else if token.hasSuffix("s") && token.count > 3 && !token.hasSuffix("ss") {
        out.append(String(token.dropLast(1)))
    }
    if token.hasSuffix("ier") && token.count > 4 { out.append(String(token.dropLast(3)) + "y") }
    if token.hasSuffix("iest") && token.count > 5 { out.append(String(token.dropLast(4)) + "y") }
    if token.hasSuffix("er") && token.count > 4 {
        let base = String(token.dropLast(2))
        out.append(base)
        out.append("\(base)e")
    }
    if token.hasSuffix("est") && token.count > 5 {
        let base = String(token.dropLast(3))
        out.append(base)
        out.append("\(base)e")
    }
    if token.hasSuffix("ily") && token.count > 5 { out.append(String(token.dropLast(3)) + "y") }
    if token.hasSuffix("ly") && token.count > 4 { out.append(String(token.dropLast(2))) }
    return out
}

private let AcademicKeywords: [String] = [
    "ielts", "toefl", "gre", "gmat", "academic", "essay", "thesis", "research",
    "雅思", "托福", "学术", "论文", "考研", "留学",
]

private let UsReWords: Set<String> = ["center", "meter", "theater", "fiber", "liter"]

private let FunctionStopwords: Set<String> = [
    "about", "above", "across", "after", "again", "against", "almost", "along", "already", "also",
    "although", "always", "among", "another", "anybody", "anymore", "anyone", "anything", "anyway",
    "anywhere", "around", "because", "been", "before", "behind", "being", "below", "beside", "between",
    "beyond", "both", "could", "does", "done", "down", "during", "each", "either", "else", "enough",
    "even", "ever", "every", "everybody", "everyone", "everything", "everywhere", "from", "have", "here",
    "hers", "herself", "himself", "however", "into", "itself", "just", "less", "like", "many", "maybe",
    "might", "mine", "more", "most", "much", "must", "myself", "neither", "never", "nobody", "none",
    "nothing", "nowhere", "often", "once", "only", "onto", "other", "others", "ours", "ourselves",
    "over", "perhaps", "please", "probably", "quite", "rather", "really", "same", "several", "shall",
    "should", "since", "some", "somebody", "someone", "something", "somewhere", "still", "such", "than",
    "that", "their", "theirs", "them", "themselves", "then", "there", "these", "they", "this", "those",
    "though", "through", "throughout", "thus", "together", "toward", "towards", "under", "unless",
    "until", "upon", "very", "well", "were", "what", "whatever", "when", "whenever", "where", "wherever",
    "whether", "which", "while", "whom", "whose", "will", "with", "within", "without", "would", "yeah",
    "your", "yours", "yourself", "yourselves",
    "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    "january", "february", "march", "april", "june", "july", "august", "september", "october", "november", "december",
    "zero", "four", "five", "seven", "eight", "nine", "eleven", "twelve", "thirteen", "fourteen",
    "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty", "thirty", "forty", "fifty",
    "sixty", "seventy", "eighty", "ninety", "hundred", "thousand", "million", "billion",
    "first", "second", "third", "fourth", "fifth", "o'clock",
]

private let IrregularLemmas: [String: String] = [
    "am": "be", "is": "be", "are": "be", "was": "be", "were": "be", "been": "be",
    "ate": "eat", "eaten": "eat",
    "became": "become",
    "began": "begin", "begun": "begin",
    "bit": "bite", "bitten": "bite",
    "blew": "blow", "blown": "blow",
    "broke": "break", "broken": "break",
    "brought": "bring",
    "built": "build",
    "burnt": "burn",
    "bought": "buy",
    "caught": "catch",
    "chose": "choose", "chosen": "choose",
    "came": "come",
    "dealt": "deal",
    "did": "do", "done": "do", "does": "do",
    "drew": "draw", "drawn": "draw",
    "dreamt": "dream",
    "drank": "drink", "drunk": "drink",
    "drove": "drive", "driven": "drive",
    "fell": "fall", "fallen": "fall",
    "fed": "feed",
    "felt": "feel",
    "fought": "fight",
    "found": "find",
    "flew": "fly", "flown": "fly",
    "forgot": "forget", "forgotten": "forget",
    "froze": "freeze", "frozen": "freeze",
    "gave": "give", "given": "give",
    "went": "go", "gone": "go",
    "got": "get", "gotten": "get",
    "grew": "grow", "grown": "grow",
    "had": "have", "has": "have",
    "heard": "hear",
    "held": "hold",
    "hid": "hide", "hidden": "hide",
    "hung": "hang",
    "kept": "keep",
    "knew": "know", "known": "know",
    "laid": "lay",
    "led": "lead",
    "left": "leave",
    "lent": "lend",
    "lit": "light",
    "lost": "lose",
    "made": "make",
    "meant": "mean",
    "met": "meet",
    "paid": "pay",
    "proven": "prove",
    "ran": "run",
    "rang": "ring", "rung": "ring",
    "rode": "ride", "ridden": "ride",
    "rose": "rise", "risen": "rise",
    "said": "say",
    "saw": "see", "seen": "see",
    "sold": "sell",
    "sent": "send",
    "shook": "shake", "shaken": "shake",
    "shot": "shoot",
    "shown": "show",
    "sang": "sing", "sung": "sing",
    "sank": "sink", "sunk": "sink",
    "sat": "sit",
    "slept": "sleep",
    "sought": "seek",
    "spoke": "speak", "spoken": "speak",
    "spent": "spend",
    "stood": "stand",
    "stole": "steal", "stolen": "steal",
    "struck": "strike",
    "swore": "swear", "sworn": "swear",
    "swam": "swim", "swum": "swim",
    "took": "take", "taken": "take",
    "taught": "teach",
    "tore": "tear", "torn": "tear",
    "told": "tell",
    "thought": "think",
    "threw": "throw", "thrown": "throw",
    "understood": "understand",
    "woke": "wake", "woken": "wake",
    "wore": "wear", "worn": "wear",
    "won": "win",
    "wrote": "write", "written": "write",
    "children": "child",
    "men": "man",
    "women": "woman",
    "people": "person",
    "feet": "foot",
    "teeth": "tooth",
    "better": "good", "best": "good",
    "worse": "bad", "worst": "bad",
    "further": "far", "furthest": "far",
]
