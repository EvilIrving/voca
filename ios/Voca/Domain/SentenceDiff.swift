import Foundation

public enum DiffMark: Hashable, Sendable {
    case same
    case changed
}

public struct DiffSpan: Hashable, Sendable {
    public let text: String
    public let mark: DiffMark

    public init(text: String, mark: DiffMark) {
        self.text = text
        self.mark = mark
    }
}

public struct SentenceDiff: Hashable, Sendable {
    public let original: [DiffSpan]
    public let rewrite: [DiffSpan]
    public let hasDiff: Bool

    public init(original: [DiffSpan], rewrite: [DiffSpan], hasDiff: Bool) {
        self.original = original
        self.rewrite = rewrite
        self.hasDiff = hasDiff
    }
}

private let maxDiffCells = 40_000
private let diffWordRegex = try! NSRegularExpression(
    pattern: #"[A-Za-z]+(?:['’\-][A-Za-z]+)*|[0-9]+(?:\.[0-9]+)?|[\u4E00-\u9FFF]"#
)

private struct RawToken {
    let text: String
    let key: String?
}

/// 对比用户原句与改写句的逐词差异（LCS 词级对齐，保留原始空格与标点）。
public func diffSentence(original: String, rewrite: String) -> SentenceDiff {
    let origTokens = tokenizeDiff(original)
    let rewTokens = tokenizeDiff(rewrite)
    let origWords = origTokens.enumerated().filter { $0.element.key != nil }
    let rewWords = rewTokens.enumerated().filter { $0.element.key != nil }

    if origWords.isEmpty || rewWords.isEmpty || origWords.count * rewWords.count > maxDiffCells {
        return plainDiff(original: original, rewrite: rewrite)
    }

    let m = origWords.count
    let n = rewWords.count
    var dp = Array(repeating: Array(repeating: 0, count: n + 1), count: m + 1)
    for i in stride(from: m - 1, through: 0, by: -1) {
        let ok = origWords[i].element.key
        for j in stride(from: n - 1, through: 0, by: -1) {
            if ok == rewWords[j].element.key {
                dp[i][j] = dp[i + 1][j + 1] + 1
            } else {
                dp[i][j] = max(dp[i + 1][j], dp[i][j + 1])
            }
        }
    }

    let matched = dp[0][0]
    if matched == 0 || (matched == m && matched == n) {
        return plainDiff(original: original, rewrite: rewrite)
    }

    var matchedOrig = Array(repeating: false, count: origTokens.count)
    var matchedRew = Array(repeating: false, count: rewTokens.count)
    var i = 0
    var j = 0
    while i < m && j < n {
        if origWords[i].element.key == rewWords[j].element.key {
            matchedOrig[origWords[i].offset] = true
            matchedRew[rewWords[j].offset] = true
            i += 1
            j += 1
        } else if dp[i + 1][j] >= dp[i][j + 1] {
            i += 1
        } else {
            j += 1
        }
    }

    return SentenceDiff(
        original: buildSpans(tokens: origTokens, matched: matchedOrig),
        rewrite: buildSpans(tokens: rewTokens, matched: matchedRew),
        hasDiff: true
    )
}

private func plainDiff(original: String, rewrite: String) -> SentenceDiff {
    SentenceDiff(
        original: original.isEmpty ? [] : [DiffSpan(text: original, mark: .same)],
        rewrite: rewrite.isEmpty ? [] : [DiffSpan(text: rewrite, mark: .same)],
        hasDiff: false
    )
}

private func tokenizeDiff(_ text: String) -> [RawToken] {
    guard !text.isEmpty else { return [] }
    let ns = text as NSString
    let matches = diffWordRegex.matches(in: text, range: NSRange(location: 0, length: ns.length))
    var tokens: [RawToken] = []
    var cursor = 0
    for match in matches {
        let loc = match.range.location
        if loc > cursor {
            tokens.append(RawToken(text: ns.substring(with: NSRange(location: cursor, length: loc - cursor)), key: nil))
        }
        let word = ns.substring(with: match.range)
        let key = word.replacingOccurrences(of: "’", with: "'").lowercased()
        tokens.append(RawToken(text: word, key: key))
        cursor = loc + match.range.length
    }
    if cursor < ns.length {
        tokens.append(RawToken(text: ns.substring(from: cursor), key: nil))
    }
    return tokens
}

private func buildSpans(tokens: [RawToken], matched: [Bool]) -> [DiffSpan] {
    guard !tokens.isEmpty else { return [] }
    var marks: [DiffMark] = tokens.indices.map { idx in
        (tokens[idx].key == nil || matched[idx]) ? .same : .changed
    }
    if tokens.count >= 3 {
        for k in 1..<(tokens.count - 1) {
            if tokens[k].key == nil && tokens[k].text.isBlank && marks[k - 1] == .changed && marks[k + 1] == .changed {
                marks[k] = .changed
            }
        }
    }
    var spans: [DiffSpan] = []
    var currentMark = marks[0]
    var buffer = tokens[0].text
    for k in 1..<tokens.count {
        if marks[k] == currentMark {
            buffer += tokens[k].text
        } else {
            spans.append(DiffSpan(text: buffer, mark: currentMark))
            buffer = tokens[k].text
            currentMark = marks[k]
        }
    }
    spans.append(DiffSpan(text: buffer, mark: currentMark))
    return spans
}
