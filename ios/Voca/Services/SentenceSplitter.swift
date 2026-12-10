import Foundation

/// 朗读文本清洗：去掉偶发混入的 Markdown 符号，避免合成引擎念出星号、反引号或分隔线。
public enum SpeechSanitizer {
    private static let horizontalRule = try! NSRegularExpression(pattern: #"(?m)^\s*([-*_])\1{2,}\s*$"#)
    private static let headingPrefix = try! NSRegularExpression(pattern: #"(?m)^\s*#{1,6}\s+"#)
    private static let bulletPrefix = try! NSRegularExpression(pattern: #"(?m)^\s*[-*•]\s+"#)
    private static let inlineMarkers = try! NSRegularExpression(pattern: #"[*_`~]+"#)
    private static let multiSpace = try! NSRegularExpression(pattern: #"[ \t]{2,}"#)

    public static func cleanSentence(_ text: String) -> String {
        var s = replace(horizontalRule, in: text, with: "")
        s = replace(headingPrefix, in: s, with: "")
        s = replace(bulletPrefix, in: s, with: "")
        s = replace(inlineMarkers, in: s, with: "")
        s = s.replacingOccurrences(of: "\n", with: " ")
        s = replace(multiSpace, in: s, with: " ")
        return s.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public static func cleanDelta(_ delta: String) -> String {
        var s = replace(inlineMarkers, in: delta, with: "")
        s = s.replacingOccurrences(of: "#", with: "")
        s = s.replacingOccurrences(of: "\r", with: " ")
        s = s.replacingOccurrences(of: "\n", with: " ")
        return s
    }

    private static func replace(_ regex: NSRegularExpression, in text: String, with template: String) -> String {
        let range = NSRange(location: 0, length: (text as NSString).length)
        return regex.stringByReplacingMatches(in: text, range: range, withTemplate: template)
    }
}

/// 流式分句器（与 Android `SentenceSplitter.kt` 1:1 对齐）：
/// 规避小数点（6.5）、省略号（...）与常见英文缩写（Mr.、Dr.、e.g.、U.S.），
/// 超过 `clauseFlushChars` 时在逗号或冒号提前切出以压低首包语音延迟。
public final class SentenceSplitter {
    public static let defaultClauseFlushChars: Int = 64

    private static let hardBreaks: Set<Character> = [".", "!", "?", "。", "！", "？", ";", "；"]
    private static let clauseBreaks: Set<Character> = [",", "，", ":", "：", "—"]
    private static let asciiClauseBreaks: Set<Character> = [",", ":"]
    private static let closingChars: Set<Character> = ["\"", "'", "”", "’", ")", "）", "」", "』"]
    private static let abbreviations: Set<String> = [
        "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st",
        "vs", "etc", "fig", "no", "vol", "e.g", "i.e", "u.s", "u.k", "a.m", "p.m",
    ]

    private let clauseFlushChars: Int
    private var chars: [Character] = []

    public init(clauseFlushChars: Int = SentenceSplitter.defaultClauseFlushChars) {
        self.clauseFlushChars = clauseFlushChars
    }

    public func push(_ delta: String) -> [String] {
        guard !delta.isEmpty else { return [] }
        chars.append(contentsOf: delta)
        var out: [String] = []
        while true {
            let cut = findBreak(chars)
            if cut < 0 { break }
            let raw = String(chars[0..<cut])
            chars.removeFirst(cut)
            let segment = SpeechSanitizer.cleanSentence(raw)
            if !segment.isEmpty {
                out.append(segment)
            }
        }
        return out
    }

    public func flush() -> String? {
        guard !chars.isEmpty else { return nil }
        let raw = String(chars)
        chars.removeAll(keepingCapacity: false)
        let tail = SpeechSanitizer.cleanSentence(raw)
        return tail.isEmpty ? nil : tail
    }

    private func findBreak(_ text: [Character]) -> Int {
        let len = text.count
        for i in 0..<len {
            let ch = text[i]
            if ch == "\n" {
                return i + 1
            } else if Self.hardBreaks.contains(ch) {
                let end = consumeClosing(text, from: i + 1)
                if ch == "." && end == len { return -1 }
                if ch == "." && !isSentencePeriod(text, dotIndex: i) { continue }
                if ch == "." && i + 1 < len && text[i + 1] == "." { continue }
                if end < len && Self.hardBreaks.contains(text[end]) { continue }
                return end
            } else if Self.clauseBreaks.contains(ch) && i + 1 >= clauseFlushChars {
                let end = consumeClosing(text, from: i + 1)
                if (end < len && text[end] == " ") || !Self.asciiClauseBreaks.contains(ch) {
                    return end
                }
            }
        }
        return -1
    }

    private func consumeClosing(_ text: [Character], from: Int) -> Int {
        var cursor = from
        while cursor < text.count && Self.closingChars.contains(text[cursor]) {
            cursor += 1
        }
        return cursor
    }

    private func isSentencePeriod(_ text: [Character], dotIndex: Int) -> Bool {
        if dotIndex > 0 && dotIndex + 1 < text.count,
           text[dotIndex - 1].isNumber && text[dotIndex + 1].isNumber {
            return false
        }
        if dotIndex > 0 && text[dotIndex - 1] == "." {
            let next: Character? = (dotIndex + 1 < text.count) ? text[dotIndex + 1] : nil
            return next != "." && (next == nil || next!.isWhitespace)
        }
        if dotIndex + 1 < text.count {
            let next = text[dotIndex + 1]
            if next.isLetter || next.isNumber { return false }
        }
        let token = trailingWordBefore(text, dotIndex: dotIndex).lowercased()
        if Self.abbreviations.contains(token) { return false }
        if token.count == 1, let first = token.first, first.isLetter { return false }
        return true
    }

    private func trailingWordBefore(_ text: [Character], dotIndex: Int) -> String {
        var start = dotIndex
        while start > 0 && (text[start - 1].isLetter || text[start - 1] == ".") {
            start -= 1
        }
        return String(text[start..<dotIndex])
    }
}
