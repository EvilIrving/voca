import Foundation

public let MaxRecallChunks = 3

/// 已主动掌握的语块至少隔三天再进入自由对练的间隔回收。
public let MasteredCooldownMs: Int64 = 3 * 24 * 60 * 60 * 1_000

/// 显式语块盲测的内部开场触发句，不写入用户气泡，仅用于让陪练抛出第一道盲测场景。
public let BlindTestOpeningPrompt =
    "Please begin the blind recall practice now with the first natural everyday scenario. Do not reveal any target chunk."

/// 自由对练的静默回流挑选：从待复习池按掌握度、复现次数与旧日期升序取最多 limit 条。
public func selectRecallChunks(
    cards: [VocabCard],
    todayStart: Int64,
    limit: Int = MaxRecallChunks
) -> [VocabCard] {
    guard limit > 0 else { return [] }
    let cooldownCutoff = todayStart - MasteredCooldownMs
    return Array(
        cards
            .filter { $0.lastSeenAt < todayStart && $0.repeats > 0 }
            .filter { !($0.mastery == .mastered && $0.lastSeenAt >= cooldownCutoff) }
            .sorted(by: recallOrder)
            .prefix(limit)
    )
}

/// 生词库显式发起语块盲测时的挑选：优先待复习池，不足时从其余词条补齐。
public func selectBlindTestChunks(
    cards: [VocabCard],
    todayStart: Int64,
    limit: Int = MaxRecallChunks
) -> [VocabCard] {
    guard limit > 0, !cards.isEmpty else { return [] }
    let due = cards
        .filter { $0.lastSeenAt < todayStart && $0.repeats > 0 }
        .sorted(by: recallOrder)
    if due.count >= limit { return Array(due.prefix(limit)) }

    let pickedKeys = Set(due.map { $0.word.lowercased() })
    let supplement = cards
        .filter { !pickedKeys.contains($0.word.lowercased()) }
        .sorted(by: recallOrder)
    return Array((due + supplement).prefix(limit))
}

/// 拼装运行时语块回收提示段：blindTest 为真走严格盲测协议，为假走自由对练自然引导。
public func recallPromptBlock(chunks: [VocabCard], blindTest: Bool) -> String {
    guard !chunks.isEmpty else { return "" }
    let list = chunks.map { card -> String in
        let gloss = card.meaning.trimmingCharacters(in: .whitespacesAndNewlines)
        let regRaw = card.register.trimmingCharacters(in: .whitespacesAndNewlines)
        let reg = regRaw.isEmpty ? "" : "（\(regRaw)）"
        return gloss.isEmpty ? "- \(card.word)\(reg)" : "- \(card.word)\(reg)：\(gloss)"
    }.joined(separator: "\n")

    if blindTest {
        return "本场为语块盲测复习，围绕下面这些待回收语块用纯口语英语逐个出题：\n\(list)\n"
            + "规则：不要提前念出、展示或暗示目标语块，按打乱顺序每次只抛出一个真实生活场景让对方作答；"
            + "等对方说完后再反馈；若对方卡住或没用出目标语块，依次按「补充情境线索 → 给出语块开头首词 → 给出完整表达并邀对方用自己的话重说」三阶递进提示；"
            + "未主动用出的语块不要当场重考原题，间隔三至五轮后换一个新场景再次测试；全程纯口语无 Markdown。"
    } else {
        return "以下最多三条是对方近期待回收的语块，作为你的内部教学目标，不要直接念清单也不要强行塞进同一轮：\n\(list)\n"
            + "在对话中自然制造适合这些语块的真实生活情境，让对方有机会自己主动说出来；若对方表达接近但没用到，可自然重述示范一次；话题不契合时顺其自然，绝不生硬打断对话。"
    }
}

/// 检测用户本轮发言是否用出目标语块，并依据此前助手回复区分主动掌握与提示后用出。
public func detectRecalledChunks(
    userText: String,
    targetChunks: [VocabCard],
    priorAssistantTurns: [String]
) -> [String: VocabMastery] {
    guard !userText.isBlank, !targetChunks.isEmpty else { return [:] }
    var result: [String: VocabMastery] = [:]
    for chunk in targetChunks {
        guard containsChunk(text: userText, chunk: chunk.word) else { continue }
        let hinted = priorAssistantTurns.contains { containsChunk(text: $0, chunk: chunk.word) }
        result[chunk.word] = hinted ? .prompted : .mastered
    }
    return result
}

/// 词边界短语匹配：忽略大小写与标点，兼容英文常见规则屈折变化，避免子串误伤。
public func containsChunk(text: String, chunk: String) -> Bool {
    let needle = tokenizeEnglish(chunk.replacingOccurrences(of: "...", with: " "))
    guard !needle.isEmpty else { return false }
    let haystack = tokenizeEnglish(text)
    guard haystack.count >= needle.count else { return false }

    let lastStart = haystack.count - needle.count
    for start in 0...lastStart {
        var matched = true
        for offset in 0..<needle.count {
            if !matchesToken(spoken: haystack[start + offset], target: needle[offset]) {
                matched = false
                break
            }
        }
        if matched { return true }
    }
    return false
}

private func recallOrder(_ a: VocabCard, _ b: VocabCard) -> Bool {
    if a.mastery.code != b.mastery.code { return a.mastery.code < b.mastery.code }
    if a.repeats != b.repeats { return a.repeats < b.repeats }
    if a.lastSeenAt != b.lastSeenAt { return a.lastSeenAt < b.lastSeenAt }
    return a.word.lowercased() < b.word.lowercased()
}

private let recallWordTokenRegex = try! NSRegularExpression(pattern: #"[a-z0-9]+(?:'[a-z0-9]+)*"#)

private func tokenizeEnglish(_ raw: String) -> [String] {
    let lower = raw.lowercased()
    let ns = lower as NSString
    let matches = recallWordTokenRegex.matches(in: lower, range: NSRange(location: 0, length: ns.length))
    return matches.map { ns.substring(with: $0.range) }
}

private func matchesToken(spoken: String, target: String) -> Bool {
    if spoken == target { return true }
    guard target.count >= 4 else { return false }
    if spoken == "\(target)s" || spoken == "\(target)es" || spoken == "\(target)ed"
        || spoken == "\(target)d" || spoken == "\(target)ing" {
        return true
    }
    if target.hasSuffix("e") {
        let stem = String(target.dropLast())
        if spoken == "\(stem)ing" || spoken == "\(stem)ed" { return true }
    }
    if target.hasSuffix("y") && target.count >= 4 {
        let stem = String(target.dropLast())
        if spoken == "\(stem)ies" || spoken == "\(stem)ied" { return true }
    }
    if let last = target.last, last >= "a" && last <= "z", !"aeiouwxy".contains(last) {
        let doubled = "\(target)\(last)"
        if spoken == "\(doubled)ed" || spoken == "\(doubled)ing" { return true }
    }
    return false
}
