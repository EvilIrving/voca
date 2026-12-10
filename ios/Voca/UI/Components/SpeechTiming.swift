import Foundation
import SwiftUI

/// 朗读时间权重模型：依据中英文字符与标点停顿估算字符级进度，
/// 避免流式语音刚到达前几秒就把整段正文高亮推进到末尾。
public enum SpeechTiming {
    public static let msPerUnit: Float = 58.0
    public static let minDurationMs: Int64 = 300
    public static let maxIlluminatedWordLen: Int = 18

    public static func cumulativeWeights(_ text: String) -> [Float] {
        let chars = Array(text)
        var out = Array(repeating: Float(0), count: chars.count + 1)
        var sum: Float = 0
        for index in chars.indices {
            sum += charWeight(chars[index])
            out[index + 1] = sum
        }
        return out
    }

    public static func estimateDurationMs(totalWeight: Float) -> Int64 {
        max(minDurationMs, Int64(totalWeight * msPerUnit))
    }

    public static func cursorFor(
        cumulative: [Float],
        playedMs: Int64,
        enqueuedMs: Int64,
        audioStreaming: Bool
    ) -> Float {
        let textLen = cumulative.count - 1
        guard textLen > 0 else { return 0 }
        let totalWeight = cumulative[textLen]
        guard totalWeight > 0, playedMs > 0 else { return 0 }

        let effectiveTotalMs: Int64
        if audioStreaming {
            effectiveTotalMs = max(estimateDurationMs(totalWeight: totalWeight), enqueuedMs, 1)
        } else {
            effectiveTotalMs = max(enqueuedMs, 1)
        }

        let fraction = max(0, min(1, Float(playedMs) / Float(effectiveTotalMs)))
        if fraction <= 0 { return 0 }
        if fraction >= 1 { return Float(textLen) }

        let target = fraction * totalWeight
        var lo = 0
        var hi = textLen
        while lo + 1 < hi {
            let mid = (lo + hi) >> 1
            if cumulative[mid] <= target {
                lo = mid
            } else {
                hi = mid
            }
        }
        let segStart = cumulative[lo]
        let segSpan = cumulative[lo + 1] - segStart
        let within: Float = segSpan > 0 ? max(0, min(1, (target - segStart) / segSpan)) : 0
        return max(0, min(Float(textLen), Float(lo) + within))
    }

    /// 半字一格量化，降低高频重排次数，同时保证逐词推进平滑。
    public static func quantizeCursor(_ raw: Float) -> Float {
        floor(raw * 2.0) / 2.0
    }

    public static func charWeight(_ ch: Character) -> Float {
        if let scalar = ch.unicodeScalars.first {
            let v = scalar.value
            if (0x4E00...0x9FFF).contains(v)
                || (0x3400...0x4DBF).contains(v)
                || (0xF900...0xFAFF).contains(v) {
                return 3.6
            }
        }
        switch ch {
        case ".", "!", "?", "。", "！", "？", "\n":
            return 6.2
        case ",", ";", ":", "，", "、", "；", "：", "—", "-":
            return 3.0
        case " ", "\t":
            return 0.35
        default:
            if ch.isLetter || ch.isNumber {
                return 1.0
            }
            return 0.1
        }
    }

    /// 夜光朗读点亮：读过的词停在亮白 text1，当前词青柠半粗加下划线，未读到的词呈弱灰 text4。
    public static func litProseAttributed(
        text: String,
        head: Float,
        baseStyle: VocaFontStyle = VocaType.nightChat
    ) -> AttributedString {
        let chars = Array(text)
        guard !chars.isEmpty else { return AttributedString("") }

        let idx = max(0, min(chars.count - 1, Int(head)))
        let (wordStart, wordEnd) = currentWordRange(chars, index: idx)
        let boldFont = Font(VocaFonts.inter(size: baseStyle.size, weight: 600, opsz: 16))

        var result = AttributedString()
        if wordStart > 0 {
            var before = AttributedString(String(chars[0..<wordStart]))
            before.foregroundColor = Palette.text1
            before.font = baseStyle.font
            result.append(before)
        }
        if wordEnd > wordStart {
            var current = AttributedString(String(chars[wordStart..<wordEnd]))
            current.foregroundColor = Palette.lime
            current.font = boldFont
            current.underlineStyle = .single
            result.append(current)
        }
        if wordEnd < chars.count {
            var after = AttributedString(String(chars[wordEnd..<chars.count]))
            after.foregroundColor = Palette.text4
            after.font = baseStyle.font
            result.append(after)
        }
        return result
    }

    private static func currentWordRange(_ chars: [Character], index: Int) -> (Int, Int) {
        var anchor = index
        if !isWordChar(chars[anchor]) {
            var back = anchor - 1
            while back >= 0 && anchor - back <= 2 && !isWordChar(chars[back]) {
                back -= 1
            }
            if back >= 0 && isWordChar(chars[back]) {
                anchor = back
            } else {
                return (index, min(index + 1, chars.count))
            }
        }
        var start = anchor
        while start > 0 && isWordChar(chars[start - 1]) {
            start -= 1
        }
        var end = anchor + 1
        while end < chars.count && isWordChar(chars[end]) {
            end += 1
        }
        if end - start <= maxIlluminatedWordLen {
            return (start, end)
        }
        return (index, min(index + 1, chars.count))
    }

    private static func isWordChar(_ ch: Character) -> Bool {
        ch.isLetter || ch.isNumber || ch == "'" || ch == "’" || ch == "-"
    }
}
