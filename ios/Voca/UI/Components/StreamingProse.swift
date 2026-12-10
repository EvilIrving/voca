import Foundation
import SwiftUI

/// 放字节奏时钟：每秒固定 100 字，按单帧耗时攒出整字，卡顿后最多补 32ms，避免整段一次性砸出。
public final class RevealClock {
    public static let defaultCharsPerSecond: Double = 100.0
    public static let maxStepSeconds: Double = 0.032
    public static let fadeTailChars: Int = 10

    private let charsPerSecond: Double
    private var carry: Double = 0

    public init(charsPerSecond: Double = defaultCharsPerSecond) {
        self.charsPerSecond = charsPerSecond
    }

    public func reset() {
        carry = 0
    }

    public func advance(shown: Int, total: Int, elapsedSeconds: Double) -> Int {
        guard shown < total else {
            carry = 0
            return total
        }
        let clamped = max(0, min(Self.maxStepSeconds, elapsedSeconds))
        carry += clamped * charsPerSecond
        let step = Int(carry)
        guard step > 0 else { return shown }
        let applied = min(step, total - shown)
        carry -= Double(applied)
        return shown + applied
    }
}

/// 气泡流式正文：
/// - 每秒 100 字柔和放出 + 末尾 10 字淡入尾巴；
/// - 朗读期间由 `playbackSnapshot` + `SpeechTiming` 逐词点亮（读过亮白、当前青柠下划线、未读弱灰）；
/// - 高度增长使用 `k = 290, b = 24`（ζ ≈ 0.705）弹簧平滑过渡。
public struct StreamingProse: View {
    public let text: String
    public let style: VocaFontStyle
    public let streaming: Bool
    public let streamingText: String
    public let playbackSnapshot: (() -> PlaybackSnapshot)?
    public let playbackSessionId: Int64

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var shownCount: Int
    @State private var clock = RevealClock()
    @State private var lastTickDate: Date?
    @State private var isLit: Bool
    @State private var lightHead: Float = 0
    @State private var lastSessionId: Int64 = -1
    @State private var seenPlaybackActive = false
    @State private var cachedWeightText: String = ""
    @State private var cachedWeights: [Float] = []

    public init(
        text: String,
        style: VocaFontStyle = VocaType.nightChat,
        streaming: Bool = false,
        streamingText: String = "",
        playbackSnapshot: (() -> PlaybackSnapshot)? = nil,
        playbackSessionId: Int64 = 0
    ) {
        self.text = text
        self.style = style
        self.streaming = streaming
        self.streamingText = streamingText
        self.playbackSnapshot = playbackSnapshot
        self.playbackSessionId = playbackSessionId
        let initialText = (streaming && !streamingText.isEmpty) ? streamingText : text
        self._shownCount = State(initialValue: streaming ? 0 : initialText.count)
        self._isLit = State(initialValue: playbackSnapshot != nil)
    }

    private var activeText: String {
        (streaming && !streamingText.isEmpty) ? streamingText : text
    }

    private var needsFrameLoop: Bool {
        let total = activeText.count
        if shownCount < total { return true }
        if playbackSnapshot != nil && (streaming || isLit || !seenPlaybackActive) { return true }
        return false
    }

    public var body: some View {
        let content = activeText
        let total = content.count
        let extraLeading = max(0, style.lineHeight - style.uiFont.lineHeight)

        Group {
            if content.isEmpty {
                Color.clear.frame(width: 1, height: 1)
            } else if !streaming && shownCount >= total && playbackSnapshot == nil {
                Text(content)
                    .vocaStyle(style)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                TimelineView(.animation(paused: !needsFrameLoop)) { timeline in
                    renderedText(content: content)
                        .lineSpacing(extraLeading)
                        .tracking(style.tracking)
                        .fixedSize(horizontal: false, vertical: true)
                        .onChange(of: timeline.date) { _, now in
                            stepFrame(at: now, content: content)
                        }
                }
            }
        }
        .onChange(of: playbackSessionId) { _, newId in
            if newId != lastSessionId {
                lightHead = 0
                seenPlaybackActive = false
                lastSessionId = newId
            }
        }
        .onChange(of: playbackSnapshot == nil) { _, isNil in
            if isNil {
                isLit = false
                lightHead = 0
                lastSessionId = -1
                seenPlaybackActive = false
            } else {
                isLit = true
                if playbackSessionId != lastSessionId {
                    lightHead = 0
                    seenPlaybackActive = false
                    lastSessionId = playbackSessionId
                }
            }
        }
        .onChange(of: activeText) { _, next in
            if reduceMotion {
                shownCount = next.count
            } else if shownCount > next.count {
                shownCount = next.count
            }
        }
    }

    private func renderedText(content: String) -> Text {
        let chars = Array(content)
        let clampedShown = max(0, min(chars.count, shownCount))
        guard clampedShown > 0 else { return Text("") }

        let visibleSlice = String(chars[0..<clampedShown])
        if isLit {
            let lit = SpeechTiming.litProseAttributed(
                text: visibleSlice,
                head: min(lightHead, Float(clampedShown)),
                baseStyle: style
            )
            return Text(lit)
        }

        if clampedShown < chars.count {
            return Text(fadingTailAttributed(chars: chars, shown: clampedShown))
        }

        var plain = AttributedString(visibleSlice)
        plain.font = style.font
        plain.foregroundColor = style.color
        return Text(plain)
    }

    private func fadingTailAttributed(chars: [Character], shown: Int) -> AttributedString {
        let tailStart = max(0, shown - RevealClock.fadeTailChars)
        let span = max(1, shown - tailStart)
        var result = AttributedString()
        if tailStart > 0 {
            var head = AttributedString(String(chars[0..<tailStart]))
            head.font = style.font
            head.foregroundColor = style.color
            result.append(head)
        }
        for idx in tailStart..<shown {
            let share = Double(idx - tailStart + 1) / Double(span)
            var piece = AttributedString(String(chars[idx]))
            piece.font = style.font
            piece.foregroundColor = style.color.opacity(0.4 + 0.6 * share)
            result.append(piece)
        }
        return result
    }

    private func stepFrame(at now: Date, content: String) {
        let total = content.count
        if shownCount < total {
            if reduceMotion {
                shownCount = total
                lastTickDate = nil
            } else if let last = lastTickDate {
                let dt = now.timeIntervalSince(last)
                if dt >= 0.015 {
                    lastTickDate = now
                    shownCount = clock.advance(shown: shownCount, total: total, elapsedSeconds: dt)
                }
            } else {
                lastTickDate = now
            }
        } else {
            lastTickDate = nil
        }

        guard let snapshotProvider = playbackSnapshot else {
            if isLit {
                isLit = false
                lightHead = 0
            }
            return
        }

        if playbackSessionId != lastSessionId {
            lightHead = 0
            seenPlaybackActive = false
            lastSessionId = playbackSessionId
        }

        let snap = snapshotProvider()
        if !snap.active {
            isLit = false
            return
        }
        if !snap.audioStreaming && snap.enqueuedMs > 0 && snap.playedMs >= snap.enqueuedMs {
            isLit = false
            return
        }

        seenPlaybackActive = true
        if cachedWeightText != content {
            cachedWeightText = content
            cachedWeights = SpeechTiming.cumulativeWeights(content)
        }
        let rawCursor = SpeechTiming.cursorFor(
            cumulative: cachedWeights,
            playedMs: snap.playedMs,
            enqueuedMs: snap.enqueuedMs,
            audioStreaming: snap.audioStreaming
        )
        let capped = min(rawCursor, Float(shownCount))
        let quantized = SpeechTiming.quantizeCursor(capped)
        if quantized > lightHead {
            lightHead = quantized
        }
        if !isLit {
            isLit = true
        }
    }
}
