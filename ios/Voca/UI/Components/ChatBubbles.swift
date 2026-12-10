import SwiftUI

// MARK: - 气泡几何轮廓

/// 陪练气泡轮廓：左上 22、右上 22、右下 22、左下尾角 6。
public struct CoachBubbleShape: InsettableShape {
    private var insetAmount: CGFloat = 0

    public init() {}

    public func inset(by amount: CGFloat) -> CoachBubbleShape {
        var copy = self
        copy.insetAmount += amount
        return copy
    }

    public func path(in rect: CGRect) -> Path {
        let insetRect = rect.insetBy(dx: insetAmount, dy: insetAmount)
        return UnevenRoundedRectangle(
            topLeadingRadius: max(0, Radius.bubble - insetAmount),
            bottomLeadingRadius: max(0, Radius.bubbleTail - insetAmount),
            bottomTrailingRadius: max(0, Radius.bubble - insetAmount),
            topTrailingRadius: max(0, Radius.bubble - insetAmount),
            style: .continuous
        ).path(in: insetRect)
    }
}

/// 用户气泡轮廓：左上 22、右上 22、左下 22、右下尾角 6。
public struct UserBubbleShape: InsettableShape {
    private var insetAmount: CGFloat = 0

    public init() {}

    public func inset(by amount: CGFloat) -> UserBubbleShape {
        var copy = self
        copy.insetAmount += amount
        return copy
    }

    public func path(in rect: CGRect) -> Path {
        let insetRect = rect.insetBy(dx: insetAmount, dy: insetAmount)
        return UnevenRoundedRectangle(
            topLeadingRadius: max(0, Radius.bubble - insetAmount),
            bottomLeadingRadius: max(0, Radius.bubble - insetAmount),
            bottomTrailingRadius: max(0, Radius.bubbleTail - insetAmount),
            topTrailingRadius: max(0, Radius.bubble - insetAmount),
            style: .continuous
        ).path(in: insetRect)
    }
}

public let CoachBubbleMaxWidth: CGFloat = 284
public let UserBubbleMaxWidth: CGFloat = 268

// MARK: - 成绩与语块芯片

public enum ScoreChipKind: Sendable {
    case sound
    case grammar
    case retry
    case chunk
}

public struct NightScoreChip: View {
    public let kind: ScoreChipKind
    public let label: String
    public let action: () -> Void

    public init(kind: ScoreChipKind, label: String, action: @escaping () -> Void) {
        self.kind = kind
        self.label = label
        self.action = action
    }

    private var spec: (fill: Color, fg: Color, icon: FluentIcon?) {
        switch kind {
        case .sound: return (Palette.pink, Palette.bg, FluentIcons.sparkle)
        case .grammar: return (Palette.lavender.opacity(0.16), Palette.lavender, nil)
        case .retry: return (Palette.danger.opacity(0.16), Palette.danger, FluentIcons.retry)
        case .chunk: return (Palette.lime.opacity(0.12), Palette.lime, FluentIcons.add)
        }
    }

    public var body: some View {
        let s = spec
        NightPill(
            label: label,
            fill: s.fill,
            contentColor: s.fg,
            height: 28,
            horizontalPadding: 11,
            icon: s.icon,
            iconTint: s.fg,
            iconSize: 13,
            fontSize: 12,
            fontWeight: 600,
            onTap: action
        )
    }
}

// MARK: - 陪练气泡

/// 陪练气泡：深灰 s1、左下尾角；流式出字或朗读时外圈亮起紫光描边与 0.24..0.44 呼吸辉光。
public struct EchoTurnBubble: View {
    public let turn: Turn
    public let translation: String?
    public let expanded: Bool
    public let streaming: Bool
    public let isPlaying: Bool
    public let streamingText: String
    public let playbackSnapshot: (() -> PlaybackSnapshot)?
    public let playbackSessionId: Int64

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var glowHigh = false

    public init(
        turn: Turn,
        translation: String? = nil,
        expanded: Bool = false,
        streaming: Bool = false,
        isPlaying: Bool = false,
        streamingText: String = "",
        playbackSnapshot: (() -> PlaybackSnapshot)? = nil,
        playbackSessionId: Int64 = 0
    ) {
        self.turn = turn
        self.translation = translation
        self.expanded = expanded
        self.streaming = streaming
        self.isPlaying = isPlaying
        self.streamingText = streamingText
        self.playbackSnapshot = playbackSnapshot
        self.playbackSessionId = playbackSessionId
    }

    private var isLive: Bool { streaming || isPlaying }

    public var body: some View {
        let glowAlpha = isLive ? (glowHigh ? 0.44 : 0.24) : 0.0

        VStack(alignment: .leading, spacing: 0) {
            StreamingProse(
                text: turn.text,
                style: VocaType.nightChat,
                streaming: streaming,
                streamingText: streamingText,
                playbackSnapshot: playbackSnapshot,
                playbackSessionId: playbackSessionId
            )
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .background(CoachBubbleShape().fill(Palette.s1))
            .overlay {
                if isLive {
                    CoachBubbleShape()
                        .strokeBorder(Palette.violet.opacity(0.70), lineWidth: 1.5)
                }
            }
            .clipShape(CoachBubbleShape())
            .modifier(LiveCoachGlow(active: isLive, alpha: glowAlpha))
            .frame(maxWidth: CoachBubbleMaxWidth, alignment: .leading)

            if expanded, let translation, !translation.isEmpty {
                Spacer().frame(height: Spacing.iconText)
                Text(translation)
                    .vocaStyle(VocaType.nightChatCn.copy(size: 14, lineHeight: 22, color: Palette.text2))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 8)
                    .background(
                        RoundedRectangle(cornerRadius: Radius.chip, style: .continuous)
                            .fill(Palette.s2)
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: Radius.chip, style: .continuous)
                            .strokeBorder(Palette.strokeSubtle, lineWidth: 1)
                    )
                    .frame(maxWidth: CoachBubbleMaxWidth, alignment: .leading)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onAppear { updatePulse(isLive) }
        .onChange(of: isLive) { _, live in updatePulse(live) }
    }

    private func updatePulse(_ live: Bool) {
        if live && !reduceMotion {
            withAnimation(.easeInOut(duration: 0.90).repeatForever(autoreverses: true)) {
                glowHigh = true
            }
        } else {
            VocaMotion.withMotion(.easeOut(duration: 0.20), reducedMotion: reduceMotion) {
                glowHigh = false
            }
        }
    }
}

private struct LiveCoachGlow: ViewModifier {
    let active: Bool
    let alpha: Double

    func body(content: Content) -> some View {
        if active {
            content.nightGlow(color: Palette.violet, alpha: alpha, radius: 24)
        } else {
            content
        }
    }
}

// MARK: - 用户气泡与就地重述卡

/// 用户气泡：右对齐青柠实底、深黑中粗字；下沿紧跟发音/语法成绩芯片、就地重述卡与重试回复键。
public struct UserTurnBubble: View {
    public let turn: Turn
    public let replyFailed: Bool
    public let onOpenReview: () -> Void
    public let onRetryAnalysis: () -> Void
    public let onRetryReply: () -> Void
    public let onShadowRewrite: ((String) -> Void)?

    public init(
        turn: Turn,
        replyFailed: Bool = false,
        onOpenReview: @escaping () -> Void,
        onRetryAnalysis: @escaping () -> Void,
        onRetryReply: @escaping () -> Void = {},
        onShadowRewrite: ((String) -> Void)? = nil
    ) {
        self.turn = turn
        self.replyFailed = replyFailed
        self.onOpenReview = onOpenReview
        self.onRetryAnalysis = onRetryAnalysis
        self.onRetryReply = onRetryReply
        self.onShadowRewrite = onShadowRewrite
    }

    private var topRewrite: Rewrite? {
        guard let first = turn.review?.rewrites.first else { return nil }
        let cleaned = first.text.trimmingCharacters(in: .whitespacesAndNewlines)
        let orig = turn.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty, cleaned.caseInsensitiveCompare(orig) != .orderedSame else { return nil }
        return first
    }

    public var body: some View {
        let review = turn.review
        let analysisFailed = turn.analysis == .failed

        VStack(alignment: .trailing, spacing: 8) {
            Text(turn.text)
                .font(Font(VocaFonts.inter(size: 16, weight: 500, opsz: 16)))
                .lineSpacing(max(0, 24 - VocaFonts.inter(size: 16, weight: 500, opsz: 16).lineHeight))
                .foregroundStyle(Palette.bg)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .background(UserBubbleShape().fill(Palette.lime))
                .frame(maxWidth: UserBubbleMaxWidth, alignment: .trailing)
                .contentShape(UserBubbleShape())
                .onTapGesture {
                    if review != nil {
                        onOpenReview()
                    }
                }

            if review != nil || analysisFailed {
                HStack(spacing: 8) {
                    if let review {
                        if let pron = review.pronunciation {
                            NightScoreChip(kind: .sound, label: "发音 \(pron.score)", action: onOpenReview)
                        }
                        let issuesCount = review.grammar.issues.count
                        let grammarLabel: String = {
                            if issuesCount > 0 { return "语法 \(issuesCount) 处" }
                            if review.grammar.score >= 90 { return "语法 ✓" }
                            return "语法 \(review.grammar.score)"
                        }()
                        NightScoreChip(kind: .grammar, label: grammarLabel, action: onOpenReview)
                    } else if analysisFailed {
                        NightScoreChip(kind: .retry, label: "重试评测", action: onRetryAnalysis)
                    }
                }
            }

            if let rewrite = topRewrite {
                InlineRecastCard(original: turn.text, rewrite: rewrite.text) {
                    if let onShadowRewrite {
                        onShadowRewrite(rewrite.text)
                    } else {
                        onOpenReview()
                    }
                }
            }

            if replyFailed {
                NightButton(
                    label: "重试回复",
                    kind: .secondary,
                    size: .medium,
                    icon: FluentIcons.retry,
                    action: onRetryReply
                )
            }
        }
        .frame(maxWidth: .infinity, alignment: .trailing)
    }
}

/// 就地重述卡（Recast）：改动处青柠半粗高亮，右侧 30pt 青柠麦克风直达跟读。
private struct InlineRecastCard: View {
    let original: String
    let rewrite: String
    let onShadow: () -> Void

    private var styledRewrite: AttributedString {
        let diff = diffSentence(original: original, rewrite: rewrite)
        let normalFont = VocaType.nightBody.font
        let boldFont = Font(VocaFonts.inter(size: 14, weight: 600, opsz: 16))
        var out = AttributedString()
        for span in diff.rewrite {
            var part = AttributedString(span.text)
            if span.mark == .changed {
                part.foregroundColor = Palette.lime
                part.font = boldFont
            } else {
                part.foregroundColor = Palette.text2
                part.font = normalFont
            }
            out.append(part)
        }
        return out
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        HStack(spacing: 10) {
            Text(styledRewrite)
                .lineSpacing(max(0, VocaType.nightBody.lineHeight - VocaType.nightBody.uiFont.lineHeight))
                .fixedSize(horizontal: false, vertical: true)
            NightIconButton(
                icon: FluentIcons.mic,
                accessibilityLabel: "跟读改写",
                size: 30,
                iconSize: 15,
                tintOverride: Palette.lime,
                fillOverride: Palette.lime.opacity(0.16),
                action: onShadow
            )
        }
        .padding(.leading, 14)
        .padding(.trailing, 12)
        .padding(.vertical, 10)
        .background(shape.fill(Palette.lime.opacity(0.07)))
        .overlay(shape.strokeBorder(Palette.lime.opacity(0.30), lineWidth: 1))
        .frame(maxWidth: 280, alignment: .trailing)
    }
}

// MARK: - 思考与转写占位气泡、提示卡、阶段状态胶囊

/// 陪练思考中占位气泡（C2）：s1 叠紫光描边与三颗交替呼吸的薰衣草圆点。
public struct CoachTypingBubble: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    public init() {}

    public var body: some View {
        TimelineView(.animation(paused: reduceMotion)) { timeline in
            let t = timeline.date.timeIntervalSinceReferenceDate
            let phase = (t.truncatingRemainder(dividingBy: 1.05) / 1.05) * 3.0

            HStack(spacing: 6) {
                ForEach(0..<3, id: \.self) { index in
                    let dist = abs(phase - Double(index))
                    let wrapped = min(dist, 3.0 - dist)
                    let dotAlpha = reduceMotion ? 0.72 : max(0.28, min(1.0, 1.0 - wrapped * 0.55))
                    Circle()
                        .fill(Palette.lavender.opacity(dotAlpha))
                        .frame(width: 9, height: 9)
                }
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 16)
            .background(CoachBubbleShape().fill(Palette.s1))
            .overlay(CoachBubbleShape().strokeBorder(Palette.violet.opacity(0.60), lineWidth: 1))
            .nightGlow(color: Palette.violet, alpha: 0.35, radius: 24)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// 用户转写中占位气泡（C1）：右对齐青柠 18% 气泡与两条呼吸骨架条。
public struct YouPendingBubble: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulseHigh = false

    public init() {}

    public var body: some View {
        let pulse = (pulseHigh || reduceMotion) ? 1.0 : 0.45
        VStack(alignment: .leading, spacing: 8) {
            Capsule()
                .fill(Palette.lime.opacity(0.60 * pulse))
                .frame(width: 200, height: 10)
            Capsule()
                .fill(Palette.lime.opacity(0.35 * pulse))
                .frame(width: 130, height: 10)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(UserBubbleShape().fill(Palette.lime.opacity(0.18)))
        .frame(maxWidth: .infinity, alignment: .trailing)
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.easeInOut(duration: 0.85).repeatForever(autoreverses: true)) {
                pulseHigh = true
            }
        }
    }
}

/// 薰衣草浅底提示卡。
public struct HintCard: View {
    public let text: String

    public init(text: String) {
        self.text = text
    }

    public var body: some View {
        let shape = RoundedRectangle(cornerRadius: Radius.card, style: .continuous)
        HStack(spacing: Spacing.iconText) {
            FluentIconView(FluentIcons.lightbulb, size: 16, tint: Palette.lavender)
            Text(text)
                .font(VocaType.proseItalic.copy(size: 14, lineHeight: 22).font)
                .foregroundStyle(Palette.text1)
                .lineLimit(2)
                .truncationMode(.tail)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(shape.fill(Palette.lavenderTint))
        .overlay(shape.strokeBorder(Palette.lavender.opacity(0.25), lineWidth: 1))
    }
}

/// 夜光过场状态胶囊（StatusPill）：转写用青柠灯，思考与播放用紫光灯，右侧竖线隔开取消/停止动作。
public struct NightStatusPill: View {
    public let phase: ChatPhase
    public let onStop: () -> Void

    public init(phase: ChatPhase, onStop: @escaping () -> Void) {
        self.phase = phase
        self.onStop = onStop
    }

    private var config: (label: String, dot: Color, action: String)? {
        switch phase {
        case .transcribing: return ("正在转写", Palette.lime, "取消")
        case .thinking: return ("正在思考", Palette.violet, "停止")
        case .speaking: return ("正在播放", Palette.violet, "停止")
        case .idle, .recording: return nil
        }
    }

    public var body: some View {
        if let cfg = config {
            HStack(spacing: 10) {
                Circle()
                    .fill(cfg.dot)
                    .frame(width: 8, height: 8)
                    .nightGlow(color: cfg.dot, alpha: 0.85, radius: 8)

                Text(cfg.label)
                    .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                    .foregroundStyle(Palette.text2)
                    .lineLimit(1)

                Rectangle()
                    .fill(Palette.text1.opacity(0.15))
                    .frame(width: 1, height: 14)

                Button(action: onStop) {
                    Text(cfg.action)
                        .font(Font(VocaFonts.inter(size: 13, weight: 600, opsz: 16)))
                        .foregroundStyle(Palette.lime)
                        .padding(.vertical, 4)
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 14)
            .frame(height: 36)
            .background(Capsule().fill(Palette.s2))
            .overlay(Capsule().strokeBorder(Palette.strokeSoft, lineWidth: 1))
        }
    }
}
