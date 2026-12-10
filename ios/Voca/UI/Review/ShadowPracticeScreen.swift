import SwiftUI

private let ShadowWaveBarCount = 36
private let IdleShadowWaveBars = Array(repeating: Float(0.12), count: ShadowWaveBarCount)

private struct ConfettiDotSpec {
    let nx: CGFloat
    let ny: CGFloat
    let color: Color
    let diameter: CGFloat
}

private struct ConfettiSquareSpec {
    let nx: CGFloat
    let ny: CGFloat
    let color: Color
    let size: CGFloat
    let radius: CGFloat
    let degrees: Double
}

private let ShadowResultDots: [ConfettiDotSpec] = [
    ConfettiDotSpec(nx: 0.17, ny: 0.22, color: Palette.lime, diameter: 10),
    ConfettiDotSpec(nx: 0.82, ny: 0.28, color: Palette.pink, diameter: 12),
    ConfettiDotSpec(nx: 0.22, ny: 0.78, color: Palette.lavender, diameter: 8),
    ConfettiDotSpec(nx: 0.79, ny: 0.78, color: Palette.amber, diameter: 9),
    ConfettiDotSpec(nx: 0.11, ny: 0.52, color: Palette.pink, diameter: 6),
    ConfettiDotSpec(nx: 0.89, ny: 0.56, color: Palette.lime, diameter: 6),
]

private let ShadowResultSquares: [ConfettiSquareSpec] = [
    ConfettiSquareSpec(nx: 0.34, ny: 0.14, color: Palette.lavender, size: 18, radius: 4, degrees: 30),
    ConfettiSquareSpec(nx: 0.70, ny: 0.88, color: Palette.lime, size: 14, radius: 3, degrees: -20),
]

/// D3/D4 全屏跟读舞台：活跃收音/评测态与彩屑庆祝结果态。
public struct ShadowPracticeScreen: View {
    public let targetText: String
    public let baseline: PronunciationReview?
    public let shadowState: ShadowState
    public let elapsedMs: Int64
    public let levels: [Float]
    public let levelFrame: Int64
    public let onDismiss: () -> Void
    public let onStart: (String) -> Void
    public let onStop: () -> Void
    public let onRetry: () -> Void
    public let onSpeak: (String) -> Void

    public init(
        targetText: String,
        baseline: PronunciationReview?,
        shadowState: ShadowState,
        elapsedMs: Int64,
        levels: [Float],
        levelFrame: Int64,
        onDismiss: @escaping () -> Void,
        onStart: @escaping (String) -> Void,
        onStop: @escaping () -> Void,
        onRetry: @escaping () -> Void,
        onSpeak: @escaping (String) -> Void
    ) {
        self.targetText = targetText
        self.baseline = baseline
        self.shadowState = shadowState
        self.elapsedMs = elapsedMs
        self.levels = levels
        self.levelFrame = levelFrame
        self.onDismiss = onDismiss
        self.onStart = onStart
        self.onStop = onStop
        self.onRetry = onRetry
        self.onSpeak = onSpeak
    }

    public var body: some View {
        switch shadowState {
        case .result(_, let review):
            ShadowResultView(
                result: review,
                baseline: baseline,
                onDismiss: onDismiss,
                onRetry: onRetry,
                onSpeak: onSpeak
            )
        case .idle, .recording, .assessing:
            ShadowActiveView(
                targetText: targetText,
                shadowState: shadowState,
                elapsedMs: elapsedMs,
                levels: levels,
                onDismiss: onDismiss,
                onStart: onStart,
                onStop: onStop,
                onSpeak: onSpeak
            )
        }
    }
}

// MARK: - D3 跟读收音与评测态

private struct ShadowActiveView: View {
    let targetText: String
    let shadowState: ShadowState
    let elapsedMs: Int64
    let levels: [Float]
    let onDismiss: () -> Void
    let onStart: (String) -> Void
    let onStop: () -> Void
    let onSpeak: (String) -> Void

    private var isRecording: Bool {
        if case .recording = shadowState { return true }
        return false
    }

    private var isAssessing: Bool {
        if case .assessing = shadowState { return true }
        return false
    }

    var body: some View {
        let displayText = targetText.trimmingCharacters(in: .whitespacesAndNewlines)
        let cumulative = SpeechTiming.cumulativeWeights(displayText)
        let totalWeight = cumulative.last ?? 0
        let estimatedMs = max(1_600, Int64(Double(SpeechTiming.estimateDurationMs(totalWeight: totalWeight)) * 1.25))
        let highlighted = buildProgressiveSentence(
            text: displayText,
            cumulative: cumulative,
            estimatedMs: estimatedMs,
            elapsedMs: elapsedMs,
            isRecording: isRecording
        )

        NightAmbientCanvas(
            topGlowColor: Palette.lime,
            topGlowAlpha: 0.20,
            bottomGlowColor: Palette.lime,
            bottomGlowAlpha: 0.20
        ) {
            VStack(spacing: 0) {
                NightTopBar(kind: .close, title: "跟读", onLeadingClick: onDismiss)

                TimelineView(.animation(paused: !isAssessing)) { timeline in
                    let t = timeline.date.timeIntervalSinceReferenceDate
                    let assessPhase = (t.truncatingRemainder(dividingBy: 1.2) / 1.2) * (2.0 * Double.pi)
                    let assessAlpha = isAssessing ? (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 4.5))) : 1.0
                    let waveLevels: [Float] = {
                        if isRecording {
                            return resampleShadowLevels(levels, count: ShadowWaveBarCount)
                        }
                        if isAssessing {
                            return (0..<ShadowWaveBarCount).map { i in
                                let v = sin(assessPhase + Double(i) * 0.35)
                                return Float(max(0.12, min(0.72, 0.22 + 0.34 * abs(v))))
                            }
                        }
                        return IdleShadowWaveBars
                    }()
                    let waveProgress: Double = {
                        if isRecording {
                            return max(0.12, min(1.0, Double(elapsedMs) / Double(max(1, estimatedMs))))
                        }
                        return isAssessing ? 1.0 : 0.0
                    }()

                    VStack(spacing: 0) {
                        VStack(alignment: .leading, spacing: 0) {
                            Spacer().frame(height: 36)

                            Text(highlighted)
                                .font(Font(VocaFonts.bilingualSerif(size: 28, weight: 500, opsz: 24)))
                                .lineSpacing(max(0, 40 - VocaFonts.bilingualSerif(size: 28, weight: 500, opsz: 24).lineHeight))
                                .frame(maxWidth: .infinity, alignment: .leading)

                            Spacer().frame(height: 18)

                            NightIconButton(
                                icon: FluentIcons.speaker,
                                accessibilityLabel: "朗读示范",
                                kind: .surface,
                                size: 40,
                                iconSize: 20
                            ) {
                                onSpeak(targetText)
                            }

                            Spacer()

                            Group {
                                if isAssessing {
                                    Text("正在评测…")
                                        .font(Font(VocaFonts.inter(size: 16, weight: 600, opsz: 16)))
                                        .foregroundStyle(Palette.lime)
                                        .opacity(assessAlpha)
                                } else {
                                    Text(formatClockShort(isRecording ? elapsedMs : 0))
                                        .font(Font(VocaFonts.mono(size: 18, weight: 500, tabularNumbers: true)))
                                        .foregroundStyle(Palette.text2)
                                }
                            }
                            .frame(maxWidth: .infinity)

                            Spacer().frame(height: 16)

                            NightWaveBars(
                                levels: waveLevels,
                                activeColor: isAssessing ? Palette.lime.opacity(0.55) : Palette.lime,
                                inactiveColor: Palette.text4,
                                progressRatio: waveProgress,
                                barWidth: 4,
                                barGap: 4
                            )
                            .frame(maxWidth: .infinity)
                            .frame(height: 56)

                            Spacer().frame(height: 22)
                        }
                        .padding(.horizontal, 24)
                        .frame(maxHeight: .infinity)

                        ZStack {
                            NightOrb(
                                icon: isRecording ? nil : FluentIcons.mic,
                                size: 104,
                                iconSize: 40,
                                fill: Palette.lime,
                                iconTint: Palette.bg,
                                glowAlpha: isRecording ? 0.65 : 0.48,
                                glowRadius: 27,
                                enabled: !isAssessing,
                                showStopSquare: isRecording,
                                stopSquareSize: 30,
                                stopSquareRadius: 8,
                                accessibilityLabel: isRecording ? "停止跟读" : (isAssessing ? "正在评测" : "开始跟读")
                            ) {
                                if isRecording {
                                    Haptics.success()
                                    onStop()
                                } else if !isAssessing {
                                    Haptics.medium()
                                    onStart(targetText)
                                }
                            }
                            .opacity(isAssessing ? assessAlpha : 1.0)
                        }
                        .frame(width: 120, height: 120)
                        .padding(.bottom, 36)
                    }
                }
            }
        }
    }
}

// MARK: - D4 跟读结果庆祝页

private struct ShadowResultView: View {
    let result: PronunciationReview
    let baseline: PronunciationReview?
    let onDismiss: () -> Void
    let onRetry: () -> Void
    let onSpeak: (String) -> Void

    var body: some View {
        NightAmbientCanvas(
            topGlowColor: Palette.pink,
            topGlowAlpha: 0.30,
            bottomGlowColor: Palette.lime,
            bottomGlowAlpha: 0.20
        ) {
            VStack(spacing: 0) {
                NightTopBar(kind: .close, title: "跟读", onLeadingClick: onDismiss)

                ScrollView(showsIndicators: false) {
                    VStack(spacing: 12) {
                        ShadowResultHero(score: result.score, baselineScore: baseline?.score)

                        if result.accuracy != nil || result.fluency != nil || result.prosody != nil {
                            NightCard(fill: Palette.s1, borderColor: nil, radius: 22, padding: 16) {
                                VStack(spacing: 10) {
                                    if let acc = result.accuracy {
                                        NightMetricBar(
                                            label: "准确",
                                            value: acc,
                                            delta: baseline?.accuracy.map { acc - $0 }
                                        )
                                    }
                                    if let flu = result.fluency {
                                        NightMetricBar(
                                            label: "流利",
                                            value: flu,
                                            delta: baseline?.fluency.map { flu - $0 }
                                        )
                                    }
                                    if let pro = result.prosody {
                                        NightMetricBar(
                                            label: "韵律",
                                            value: pro,
                                            delta: baseline?.prosody.map { pro - $0 }
                                        )
                                    }
                                }
                            }
                        }

                        if let firstIssue = result.phonemes.first {
                            ShadowPhonemeTipCard(issue: firstIssue) {
                                onSpeak(firstIssue.word)
                            }
                        } else if !result.note.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            NightCard(fill: Palette.s1, borderColor: nil, radius: 20, padding: 14) {
                                Text(result.note)
                                    .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                                    .foregroundStyle(Palette.text2)
                            }
                        }

                        Spacer().frame(height: 8)
                    }
                    .padding(.horizontal, 20)
                }

                HStack(spacing: 10) {
                    NightButton(
                        label: "再来一次",
                        kind: .secondary,
                        size: .large,
                        icon: FluentIcons.retry,
                        fullWidth: true,
                        action: onRetry
                    )
                    NightButton(
                        label: "完成",
                        kind: .primary,
                        size: .large,
                        fullWidth: true,
                        action: onDismiss
                    )
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 16)
            }
        }
    }
}

private struct ShadowResultHero: View {
    let score: Int
    let baselineScore: Int?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var animatedScore: CGFloat = 0
    @State private var scoreScale: CGFloat = 1.0
    @State private var deltaScale: CGFloat = 0.0
    @State private var confettiProgress: CGFloat = 0.0

    var body: some View {
        let clamped = max(0, min(100, score))
        let delta = baselineScore.map { clamped - $0 }

        ZStack {
            ShadowConfettiCanvas(progress: confettiProgress)

            VStack(spacing: 2) {
                HStack(alignment: .top, spacing: 6) {
                    AnimatedPinkHeroScore(value: animatedScore)
                        .scaleEffect(scoreScale)

                    if let delta {
                        Group {
                            if delta > 0 {
                                NightPill(
                                    label: "+\(delta)",
                                    fill: Palette.lime,
                                    contentColor: Palette.bg,
                                    height: 34,
                                    horizontalPadding: 12,
                                    icon: FluentIcons.up,
                                    iconTint: Palette.bg,
                                    iconSize: 16,
                                    fontSize: 16,
                                    fontWeight: 700
                                )
                            } else if delta < 0 {
                                NightPill(
                                    label: "\(delta)",
                                    fill: Palette.dangerTint,
                                    contentColor: Palette.danger,
                                    height: 30,
                                    horizontalPadding: 12,
                                    fontSize: 14,
                                    fontWeight: 700
                                )
                            } else {
                                NightPill(
                                    label: "持平",
                                    fill: Palette.s2,
                                    contentColor: Palette.text2,
                                    height: 30,
                                    horizontalPadding: 12,
                                    fontSize: 13,
                                    fontWeight: 600
                                )
                            }
                        }
                        .padding(.top, 18)
                        .scaleEffect(deltaScale)
                        .opacity(Double(max(0, min(1, deltaScale))))
                    }
                }

                Text("发音")
                    .font(Font(VocaFonts.inter(size: 15, weight: 600, opsz: 16)))
                    .foregroundStyle(Palette.text3)
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: 236)
        .task(id: clamped) {
            Haptics.success()
            if reduceMotion {
                animatedScore = CGFloat(clamped)
                deltaScale = 1.0
                scoreScale = 1.0
                confettiProgress = 0.0
                return
            }
            withAnimation(.easeInOut(duration: 0.90)) {
                confettiProgress = 1.0
            }
            withAnimation(.easeInOut(duration: 0.60)) {
                animatedScore = CGFloat(clamped)
            }
            try? await Task.sleep(nanoseconds: 460_000_000)
            guard !Task.isCancelled else { return }
            VocaMotion.withMotion(VocaMotion.celebration, reducedMotion: reduceMotion) {
                deltaScale = 1.0
            }
            try? await Task.sleep(nanoseconds: 140_000_000)
            guard !Task.isCancelled else { return }
            VocaMotion.withMotion(VocaMotion.popup, reducedMotion: reduceMotion) {
                scoreScale = 1.08
            }
            try? await Task.sleep(nanoseconds: 110_000_000)
            guard !Task.isCancelled else { return }
            VocaMotion.withMotion(VocaMotion.celebration, reducedMotion: reduceMotion) {
                scoreScale = 1.0
            }
        }
    }
}

private struct AnimatedPinkHeroScore: View, Animatable {
    var value: CGFloat

    var animatableData: CGFloat {
        get { value }
        set { value = newValue }
    }

    var body: some View {
        Text("\(Int(value.rounded()))")
            .font(Font(VocaFonts.inter(size: 116, weight: 800, opsz: 32, tabularNumbers: true)))
            .tracking(-4)
            .foregroundStyle(Palette.pink)
            .lineLimit(1)
    }
}

private struct ShadowConfettiCanvas: View, Animatable {
    var progress: CGFloat

    var animatableData: CGFloat {
        get { progress }
        set { progress = newValue }
    }

    var body: some View {
        Canvas { context, size in
            guard progress > 0 else { return }
            let origin = CGPoint(x: size.width * 0.5, y: size.height * 0.45)
            let alpha = Double(max(0, min(1, progress * 1.4)))
            let scale = 0.35 + 0.65 * progress

            for dot in ShadowResultDots {
                let target = CGPoint(x: size.width * dot.nx, y: size.height * dot.ny)
                let center = CGPoint(
                    x: origin.x + (target.x - origin.x) * progress,
                    y: origin.y + (target.y - origin.y) * progress
                )
                let radius = (dot.diameter * 0.5) * scale
                let glowR = radius * 2.4
                let glowRect = CGRect(x: center.x - glowR, y: center.y - glowR, width: glowR * 2, height: glowR * 2)
                context.fill(
                    Path(ellipseIn: glowRect),
                    with: .radialGradient(
                        Gradient(colors: [dot.color.opacity(0.45 * alpha), .clear]),
                        center: center,
                        startRadius: 0,
                        endRadius: glowR
                    )
                )
                let dotRect = CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)
                context.fill(Path(ellipseIn: dotRect), with: .color(dot.color.opacity(alpha)))
            }

            for sq in ShadowResultSquares {
                let target = CGPoint(x: size.width * sq.nx, y: size.height * sq.ny)
                let center = CGPoint(
                    x: origin.x + (target.x - origin.x) * progress,
                    y: origin.y + (target.y - origin.y) * progress
                )
                let side = sq.size * scale
                let corner = sq.radius * scale
                let angle = Angle.degrees(sq.degrees * Double(0.4 + 0.6 * progress))

                context.drawLayer { layer in
                    layer.translateBy(x: center.x, y: center.y)
                    layer.rotate(by: angle)
                    let rect = CGRect(x: -side * 0.5, y: -side * 0.5, width: side, height: side)
                    layer.fill(Path(roundedRect: rect, cornerRadius: corner), with: .color(sq.color.opacity(alpha)))
                }
            }
        }
        .allowsHitTesting(false)
    }
}

private struct ShadowPhonemeTipCard: View {
    let issue: PhonemeIssue
    let onSpeak: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        HStack(spacing: 10) {
            if !issue.phonetic.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Text(issue.phonetic)
                    .vocaStyle(VocaType.nightIpa.copy(size: 18, color: Palette.pink))
            }
            Text(issue.note)
                .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                .foregroundStyle(Palette.text2)
                .frame(maxWidth: .infinity, alignment: .leading)
            NightIconButton(
                icon: FluentIcons.speaker,
                accessibilityLabel: "朗读 \(issue.word)",
                size: 32,
                iconSize: 16,
                tintOverride: Palette.pink,
                fillOverride: Palette.pink.opacity(0.18),
                action: onSpeak
            )
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity)
        .background(shape.fill(Palette.s1))
    }
}

// MARK: - 辅助文本着色与重采样

private func buildProgressiveSentence(
    text: String,
    cumulative: [Float],
    estimatedMs: Int64,
    elapsedMs: Int64,
    isRecording: Bool
) -> AttributedString {
    guard !text.isEmpty else { return AttributedString("") }
    if !isRecording {
        var plain = AttributedString(text)
        plain.foregroundColor = Palette.text1
        return plain
    }

    let cursor = SpeechTiming.cursorFor(
        cumulative: cumulative,
        playedMs: elapsedMs,
        enqueuedMs: estimatedMs,
        audioStreaming: false
    )
    let chars = Array(text)
    var out = AttributedString()
    var idx = 0
    while idx < chars.count {
        let isSpace = chars[idx].isWhitespace
        var end = idx + 1
        while end < chars.count && chars[end].isWhitespace == isSpace {
            end += 1
        }
        var piece = AttributedString(String(chars[idx..<end]))
        let color: Color
        if isSpace {
            color = cursor >= Float(end) ? Palette.text1 : Palette.text4
        } else if cursor >= Float(end) {
            color = Palette.text1
        } else if cursor >= Float(idx) {
            color = Palette.lime
        } else {
            color = Palette.text4
        }
        piece.foregroundColor = color
        out.append(piece)
        idx = end
    }
    return out
}

private func resampleShadowLevels(_ levels: [Float], count: Int) -> [Float] {
    guard count > 0 else { return [] }
    guard !levels.isEmpty else { return Array(repeating: 0.12, count: count) }
    let last = levels.count - 1
    return (0..<count).map { i in
        let pos = count == 1 ? Float(0) : Float(i) * Float(last) / Float(count - 1)
        let lo = max(0, min(last, Int(pos)))
        let hi = min(last, lo + 1)
        let frac = pos - Float(lo)
        let raw = levels[lo] * (1 - frac) + levels[hi] * frac
        return max(0.12, min(1.0, 0.14 + max(0, min(1, raw)) * 0.86))
    }
}
