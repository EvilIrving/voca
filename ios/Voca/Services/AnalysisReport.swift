import Foundation

/// 分析返回体的纯函数解析层：提示词 schema 与此处字段名保持唯一约定。
public enum AnalysisReportParser {
    /// 从响应体抠出正文：兼容 OpenAI (`choices`) 与 Gemini (`candidates`)。
    public static func replyText(_ raw: String) -> String? {
        guard let root = VocaNet.parseJsonObject(raw) else { return nil }
        if let choices = root.arrayField("choices"),
           let first = choices.first as? [String: Any] {
            if let message = first.objField("message"),
               let content = extractMessageContent(message) {
                return content
            }
            if let text = first.nonBlankStringField("text") {
                return text
            }
        }
        if let candidates = root.arrayField("candidates"),
           let first = candidates.first as? [String: Any],
           let parts = first.objField("content")?.arrayField("parts") {
            for item in parts {
                guard let part = item as? [String: Any] else { continue }
                if part.boolField("thought") == true { continue }
                if let text = part.nonBlankStringField("text") {
                    return text
                }
            }
        }
        return nil
    }

    private static func extractMessageContent(_ message: [String: Any]) -> String? {
        if let str = message["content"] as? String {
            return str
        }
        if let parts = message["content"] as? [Any] {
            let joined = parts.compactMap { ($0 as? [String: Any])?.nonBlankStringField("text") }.joined()
            return joined.isBlank ? nil : joined
        }
        return nil
    }

    /// 解析单轮文本分析报告；`score` 缺失则整份作废。
    public static func parseAnalysisReport(raw: String, original: String, turnId: String) -> TurnAnalysis? {
        guard let report = objectOf(raw),
              let score = extractScore(report) else {
            return nil
        }
        var rewrites: [Rewrite] = []
        if let idiomatic = report.objField("idiomatic"),
           let rw = rewriteOf(
               register: .idiomatic,
               text: idiomatic.nonBlankStringField("text"),
               gloss: idiomatic.nonBlankStringField("gloss")
           ) {
            rewrites.append(rw)
        }
        if let advanced = report.objField("advanced"),
           let rw = rewriteOf(
               register: .advanced,
               text: advanced.nonBlankStringField("text"),
               gloss: advanced.nonBlankStringField("gloss")
           ) {
            rewrites.append(rw)
        }
        let issues = grammarFixes(report.arrayField("fixes"))
        let review = reviewOf(
            original: original,
            score: score,
            note: report.nonBlankStringField("note") ?? "",
            rewrites: rewrites,
            issues: issues
        )
        let vocab = vocabCards(report.arrayField("vocab"), turnId: turnId)
        return TurnAnalysis(review: review, vocab: vocab)
    }

    public static func grammarFixes(_ items: [Any]?) -> [GrammarFix] {
        guard let items else { return [] }
        return items.compactMap { elem in
            guard let item = elem as? [String: Any],
                  let original = item.nonBlankStringField("original"),
                  let fixed = item.nonBlankStringField("fixed") else {
                return nil
            }
            return GrammarFix(
                original: original,
                fixed: fixed,
                reason: item.nonBlankStringField("reason") ?? ""
            )
        }
    }

    public static func parseMemory(_ raw: String) -> String? {
        let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if text.hasPrefix("{"), let obj = objectOf(text) {
            for key in ["memory", "text", "content"] {
                if let val = obj.nonBlankStringField(key) {
                    return val
                }
            }
        }
        return text.isEmpty ? nil : text
    }

    public static func vocabCards(_ items: [Any]?, turnId: String) -> [VocabCard] {
        guard let items else { return [] }
        var seen = Set<String>()
        var out: [VocabCard] = []
        for elem in items {
            guard let item = elem as? [String: Any],
                  let word = item.nonBlankStringField("word") else {
                continue
            }
            let key = word.lowercased()
            guard seen.insert(key).inserted else { continue }
            let example = item.nonBlankStringField("example") ?? ""
            let card = VocabCard(
                id: "\(turnId)-\(word)",
                word: word,
                phonetic: item.nonBlankStringField("phonetic") ?? "",
                meaning: (item.nonBlankStringField("meaning") ?? "").withoutAnnotation(),
                example: example,
                highlight: highlightOf(item.nonBlankStringField("highlight"), word: word, example: example),
                repeats: 1,
                register: normalizeRegister(item.nonBlankStringField("register"))
            )
            out.append(card)
        }
        return out
    }

    public static func highlightOf(_ highlight: String?, word: String, example: String) -> String {
        let candidates = [highlight, word].compactMap { $0 }.filter { !$0.isBlank }
        if let matched = candidates.first(where: { example.localizedCaseInsensitiveContains($0) }) {
            return matched
        }
        if let hl = highlight, !hl.isBlank { return hl }
        return word
    }

    private static func normalizeRegister(_ raw: String?) -> String {
        let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        switch trimmed {
        case "口语", "中性", "正式": return trimmed
        default: return ""
        }
    }

    /// 截取第一个 `{` 到最后一个 `}`，剥离模型偶发的围栏或前后客套语。
    private static func objectOf(_ raw: String) -> [String: Any]? {
        guard let start = raw.firstIndex(of: "{"),
              let end = raw.lastIndex(of: "}"),
              start < end else {
            return nil
        }
        return VocaNet.parseJsonObject(String(raw[start...end]))
    }

    private static func extractScore(_ obj: [String: Any]) -> Int? {
        if let direct = scoreValue(obj["score"]) { return direct }
        if let grammar = obj.objField("grammar"),
           let nested = scoreValue(grammar["score"]) {
            return nested
        }
        return nil
    }

    private static func scoreValue(_ value: Any?) -> Int? {
        if let num = value as? NSNumber, CFGetTypeID(num) != CFBooleanGetTypeID() {
            return Int(num.doubleValue)
        }
        if let str = value as? String, let dbl = Double(str.trimmingCharacters(in: .whitespacesAndNewlines)) {
            return Int(dbl)
        }
        return nil
    }
}
