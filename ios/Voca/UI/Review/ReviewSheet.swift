import SwiftUI

private let StaticWave28: [Float] = (0..<28).map { i in
    let d = Double(i)
    return Float(0.25 + 0.75 * abs(sin(d * 0.9) * cos(d * 0.37 + 1.0)))
}

private let WordExtractRegex = try! NSRegularExpression(pattern: #"[A-Za-z]+(?:['’\-][A-Za-z]+)*"#)

/// D1/D2 本轮评测抽屉：原文复听波形 + 差异高亮、双色环形评分表、分项进度条、词级发音热力图、语法改写卡与地道/高级改写跟读。
public struct ReviewSheet: View {
    public let turn: Turn
    public let roundNumber: Int
    public let shadowState: ShadowState
    public let isReplaying: Bool
    public let onDismiss: () -> Void
    public let onSaveToVocab: () -> Void
    public let onContinue: () -> Void
    public let onReplay: () -> Void
    public let onSpeak: (String) -> Void
    public let onOpenShadow: (_ targetText: String, _ baseline: PronunciationReview?) -> Void
    public let onStartShadow: (String) -> Void
    public let onStopShadow: () -> Void
    public let onCancelShadow: () -> Void

    @State private var register: Register = .idiomatic

    public init(
        turn: Turn,
        roundNumber: Int = 1,
        shadowState: ShadowState = .idle,
        isReplaying: Bool = false,
        onDismiss: @escaping () -> Void,
        onSaveToVocab: @escaping () -> Void,
        onContinue: @escaping () -> Void,
        onReplay: @escaping () -> Void = {},
        onSpeak: @escaping (String) -> Void = { _ in },
        onOpenShadow: @escaping (_ targetText: String, _ baseline: PronunciationReview?) -> Void = { _, _ in },
        onStartShadow: @escaping (String) -> Void = { _ in },
        onStopShadow: @escaping () -> Void = {},
        onCancelShadow: @escaping () -> Void = {}
    ) {
        self.turn = turn
        self.roundNumber = roundNumber
        self.shadowState = shadowState
        self.isReplaying = isReplaying
        self.onDismiss = onDismiss
        self.onSaveToVocab = onSaveToVocab
        self.onContinue = onContinue
        self.onReplay = onReplay
        self.onSpeak = onSpeak
        self.onOpenShadow = onOpenShadow
        self.onStartShadow = onStartShadow
        self.onStopShadow = onStopShadow
        self.onCancelShadow = onCancelShadow
    }

    public var body: some View {
        if let review = turn.review {
            sheetBody(review: review)
                .onDisappear { onCancelShadow() }
        }
    }

    @ViewBuilder
    private func sheetBody(review: Review) -> some View {
        let rewrite = review.rewrites.first(where: { $0.register == register }) ?? review.rewrites.first
        let diff = rewrite.map { diffSentence(original: review.original, rewrite: $0.text) }
        let originalAttr = diffAttributed(
            spans: diff?.hasDiff == true ? (diff?.original ?? []) : [DiffSpan(text: review.original, mark: .same)],
            baseColor: Palette.text2,
            changedColor: Palette.danger,
            baseSize: 15,
            baseWeight: 500,
            changedWeight: 500
        )
        let rewriteAttr = diffAttributed(
            spans: diff?.hasDiff == true ? (diff?.rewrite ?? []) : [DiffSpan(text: rewrite?.text ?? "", mark: .same)],
            baseColor: Palette.text1,
            changedColor: Palette.lime,
            baseSize: 17,
            baseWeight: 500,
            changedWeight: 700
        )
        let grammarNote = review.grammar.note.trimmingCharacters(in: .whitespacesAndNewlines)
        let pronunciation = review.pronunciation
        let wordScores = pronunciation.map { deriveWordScores(pronunciation: $0, original: review.original) } ?? []
        let sheetTitle = roundNumber > 0 ? "第 \(roundNumber) 回合" : "本轮评测"
        let sheetShape = UnevenRoundedRectangle(
            topLeadingRadius: Radius.sheet,
            bottomLeadingRadius: 0,
            bottomTrailingRadius: 0,
            topTrailingRadius: Radius.sheet,
            style: .continuous
        )

        VStack(spacing: 0) {
            NightSheetHeader(title: sheetTitle, onClose: onDismiss)
                .padding(.horizontal, 20)
                .padding(.top, 12)
                .padding(.bottom, 10)

            ScrollView(showsIndicators: false) {
                        VStack(spacing: 14) {
                            OriginalReplayCard(
                                originalText: originalAttr,
                                durationMs: turn.durationMs,
                                isReplaying: isReplaying,
                                onReplay: onReplay
                            )

                            DualGaugeRow(
                                pronunciationScore: pronunciation?.score,
                                grammarScore: review.grammar.score
                            )

                            if let pron = pronunciation,
                               (pron.accuracy != nil || pron.fluency != nil || pron.prosody != nil) {
                                NightCard(fill: Palette.s1, borderColor: nil, radius: 22, padding: 16) {
                                    VStack(spacing: 10) {
                                        if let acc = pron.accuracy {
                                            NightMetricBar(label: "准确", value: acc)
                                        }
                                        if let flu = pron.fluency {
                                            NightMetricBar(label: "流利", value: flu)
                                        }
                                        if let pro = pron.prosody {
                                            NightMetricBar(label: "韵律", value: pro)
                                        }
                                    }
                                }
                            }

                            if let pron = pronunciation, (!wordScores.isEmpty || !pron.phonemes.isEmpty) {
                                WordHeatmapCard(
                                    words: wordScores,
                                    phonemes: pron.phonemes,
                                    onSpeak: onSpeak
                                )
                            }

                            GrammarCard(issues: review.grammar.issues, note: grammarNote)

                            if let rewrite {
                                NightSegmented(
                                    leftLabel: Register.idiomatic.label,
                                    rightLabel: Register.advanced.label,
                                    leftSelected: register == .idiomatic,
                                    onSelectLeft: {
                                        if register != .idiomatic {
                                            onCancelShadow()
                                            register = .idiomatic
                                        }
                                    },
                                    onSelectRight: {
                                        if register != .advanced {
                                            onCancelShadow()
                                            register = .advanced
                                        }
                                    }
                                )

                                RewriteCard(
                                    rewriteText: rewriteAttr,
                                    gloss: rewrite.gloss,
                                    onSpeak: { onSpeak(rewrite.text) },
                                    onOpenShadow: { onOpenShadow(rewrite.text, pronunciation) }
                                )
                            }

                            Spacer().frame(height: 6)
                        }
                        .padding(.horizontal, 20)
                    }

            PinnedSheetFooter(
                onContinue: onContinue,
                onSaveToVocab: onSaveToVocab
            )
        }
        .background {
            GeometryReader { bgGeo in
                ZStack(alignment: .topTrailing) {
                    Palette.bg
                    RadialGradient(
                        colors: [
                            Palette.pink.opacity(0.16),
                            Palette.pink.opacity(0.05),
                            .clear,
                        ],
                        center: UnitPoint(x: 0.88, y: 0.0),
                        startRadius: 0,
                        endRadius: bgGeo.size.width * 0.62
                    )
                }
            }
        }
        .clipShape(sheetShape)
        .overlay(sheetShape.strokeBorder(Palette.strokeSubtle, lineWidth: 1))
    }
}

// MARK: - 公共分项进度条（D1/D2 与 D4 跟读结果共用）

/// 发音分项条（MetricBar）：左标签、粉进度条、等宽分值，跟读对比时追加青柠/红涨幅。
public struct NightMetricBar: View {
    public let label: String
    public let value: Int
    public let delta: Int?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var animatedFraction: CGFloat = 0

    public init(label: String, value: Int, delta: Int? = nil) {
        self.label = label
        self.value = value
        self.delta = delta
    }

    public var body: some View {
        let clamped = max(0, min(100, value))

        HStack(spacing: 10) {
            Text(label)
                .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                .foregroundStyle(Palette.text3)
                .frame(width: 32, alignment: .leading)
                .lineLimit(1)

            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    RoundedRectangle(cornerRadius: 4, style: .continuous)
                        .fill(Palette.text1.opacity(0.07))
                    RoundedRectangle(cornerRadius: 4, style: .continuous)
                        .fill(Palette.pink)
                        .frame(width: max(0, geo.size.width * animatedFraction))
                }
            }
            .frame(height: 8)

            Text("\(clamped)")
                .font(Font(VocaFonts.mono(size: 13, weight: 700, tabularNumbers: true)))
                .foregroundStyle(Palette.text1)
                .frame(minWidth: 24, alignment: .trailing)
                .lineLimit(1)

            if let delta {
                let deltaText = delta > 0 ? "+\(delta)" : "\(delta)"
                let deltaColor: Color = delta > 0 ? Palette.lime : (delta < 0 ? Palette.danger : Palette.text3)
                Text(deltaText)
                    .font(Font(VocaFonts.inter(size: 12, weight: 700, opsz: 16)))
                    .foregroundStyle(deltaColor)
                    .frame(minWidth: 26, alignment: .trailing)
                    .lineLimit(1)
            }
        }
        .onAppear {
            VocaMotion.withMotion(.easeInOut(duration: 0.55), reducedMotion: reduceMotion) {
                animatedFraction = CGFloat(clamped) / 100.0
            }
        }
        .onChange(of: clamped) { _, next in
            VocaMotion.withMotion(.easeInOut(duration: 0.55), reducedMotion: reduceMotion) {
                animatedFraction = CGFloat(next) / 100.0
            }
        }
    }
}

// MARK: - 评测抽屉卡片组件

private struct OriginalReplayCard: View {
    let originalText: AttributedString
    let durationMs: Int64
    let isReplaying: Bool
    let onReplay: () -> Void

    var body: some View {
        NightCard(fill: Palette.s1, borderColor: nil, radius: 22, padding: 14) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 10) {
                    NightIconButton(
                        icon: isReplaying ? FluentIcons.pause : FluentIcons.play,
                        accessibilityLabel: isReplaying ? "停止复听" : "复听原文",
                        kind: .solid,
                        size: 40,
                        iconSize: 18,
                        action: onReplay
                    )
                    NightWaveBars(
                        levels: StaticWave28,
                        activeColor: Palette.lime,
                        progressRatio: 1.0,
                        barWidth: 3,
                        barGap: 2
                    )
                    .frame(maxWidth: .infinity)
                    .frame(height: 26)

                    Text(formatClockShort(durationMs))
                        .vocaStyle(VocaType.mono.withColor(Palette.text3))
                }

                Text(originalText)
                    .lineSpacing(4)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
    }
}

private struct DualGaugeRow: View {
    let pronunciationScore: Int?
    let grammarScore: Int

    var body: some View {
        HStack(spacing: 12) {
            if let pronScore = pronunciationScore {
                ScoreGaugeCard(label: "发音", score: pronScore, accent: Palette.pink)
                ScoreGaugeCard(label: "语法", score: grammarScore, accent: Palette.lavender)
            } else {
                ScoreGaugeCard(label: "语法", score: grammarScore, accent: Palette.lavender)
            }
        }
    }
}

private struct ScoreGaugeCard: View {
    let label: String
    let score: Int
    let accent: Color

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var animatedFraction: CGFloat = 0

    var body: some View {
        let clamped = max(0, min(100, score))
        let shape = RoundedRectangle(cornerRadius: 26, style: .continuous)

        VStack(spacing: 6) {
            ZStack {
                Circle()
                    .stroke(Palette.text1.opacity(0.07), lineWidth: 8)
                    .padding(4)

                Circle()
                    .trim(from: 0, to: animatedFraction)
                    .stroke(accent, style: StrokeStyle(lineWidth: 8, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                    .padding(4)

                AnimatedGaugeNumber(progress: animatedFraction)
            }
            .frame(width: 96, height: 96)

            Text(label)
                .font(Font(VocaFonts.inter(size: 13, weight: 600, opsz: 16)))
                .foregroundStyle(accent)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 16)
        .frame(maxWidth: .infinity)
        .background(shape.fill(Palette.s1))
        .onAppear {
            VocaMotion.withMotion(.easeInOut(duration: 0.65), reducedMotion: reduceMotion) {
                animatedFraction = CGFloat(clamped) / 100.0
            }
        }
        .onChange(of: clamped) { _, next in
            VocaMotion.withMotion(.easeInOut(duration: 0.65), reducedMotion: reduceMotion) {
                animatedFraction = CGFloat(next) / 100.0
            }
        }
    }
}

private struct AnimatedGaugeNumber: View, Animatable {
    var progress: CGFloat

    var animatableData: CGFloat {
        get { progress }
        set { progress = newValue }
    }

    var body: some View {
        Text("\(Int((progress * 100).rounded()))")
            .vocaStyle(
                VocaType.nightMetric.copy(size: 34, lineHeight: 38, tracking: -0.68, color: Palette.text1)
            )
    }
}

private struct WordHeatmapCard: View {
    let words: [WordScore]
    let phonemes: [PhonemeIssue]
    let onSpeak: (String) -> Void

    var body: some View {
        NightCard(fill: Palette.s1, borderColor: nil, radius: 22, padding: 16) {
            VStack(alignment: .leading, spacing: 10) {
                if !words.isEmpty {
                    FlowLayout(horizontalSpacing: 6, verticalSpacing: 6) {
                        ForEach(Array(words.enumerated()), id: \.offset) { _, item in
                            WordHeatChip(word: item.word, score: item.score) {
                                onSpeak(item.word)
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }

                ForEach(Array(phonemes.enumerated()), id: \.offset) { _, issue in
                    PhonemeTipRow(issue: issue) {
                        onSpeak(issue.word)
                    }
                }
            }
        }
    }
}

private struct WordHeatChip: View {
    let word: String
    let score: Int
    let onTap: () -> Void

    var body: some View {
        let (fill, fg): (Color, Color) = {
            if score < 65 { return (Palette.pink, Palette.bg) }
            if score < 75 { return (Palette.pink.opacity(0.35), Palette.text1) }
            return (Palette.s3, Palette.text2)
        }()

        Button(action: onTap) {
            Text(word)
                .font(Font(VocaFonts.inter(size: 14, weight: 500, opsz: 16)))
                .foregroundStyle(fg)
                .lineLimit(1)
                .padding(.horizontal, 12)
                .frame(height: 30)
                .background(Capsule().fill(fill))
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }
}

private struct PhonemeTipRow: View {
    let issue: PhonemeIssue
    let onSpeak: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        HStack(spacing: 10) {
            if !issue.phonetic.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Text(issue.phonetic)
                    .vocaStyle(VocaType.nightIpa)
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
        .padding(.horizontal, 12)
        .padding(.vertical, 10)
        .background(shape.fill(Palette.pink.opacity(0.10)))
    }
}

private struct GrammarCard: View {
    let issues: [GrammarFix]
    let note: String

    var body: some View {
        NightCard(
            fill: Palette.lavender.opacity(0.08),
            borderColor: Palette.lavender.opacity(0.25),
            radius: 22,
            padding: 16
        ) {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Text("语法")
                        .font(Font(VocaFonts.inter(size: 15, weight: 700, opsz: 16)))
                        .foregroundStyle(Palette.lavender)
                    Spacer()
                    NightPill(
                        label: issues.isEmpty ? "✓" : "\(issues.count) 处",
                        fill: Palette.lavender,
                        contentColor: Palette.bg,
                        height: 24,
                        horizontalPadding: 10,
                        fontSize: 12,
                        fontWeight: 600
                    )
                }

                ForEach(Array(issues.enumerated()), id: \.offset) { _, fix in
                    VStack(alignment: .leading, spacing: 4) {
                        Text(grammarFixAttributed(fix))
                            .lineSpacing(3)
                        if !fix.reason.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            Text(fix.reason)
                                .vocaStyle(VocaType.nightBody.copy(size: 13, lineHeight: 19, color: Palette.text3))
                        }
                    }
                }

                if !note.isEmpty {
                    Text(note)
                        .vocaStyle(VocaType.nightBody.copy(size: 13, lineHeight: 19, color: Palette.text2))
                }
            }
        }
    }

    private func grammarFixAttributed(_ fix: GrammarFix) -> AttributedString {
        let boldFont = Font(VocaFonts.inter(size: 15, weight: 600, opsz: 16))
        var a = AttributedString(fix.original)
        a.font = boldFont
        a.foregroundColor = Palette.danger

        var arrow = AttributedString("  →  ")
        arrow.font = boldFont
        arrow.foregroundColor = Palette.text3

        var b = AttributedString(fix.fixed)
        b.font = boldFont
        b.foregroundColor = Palette.lime

        a.append(arrow)
        a.append(b)
        return a
    }
}

private struct RewriteCard: View {
    let rewriteText: AttributedString
    let gloss: String
    let onSpeak: () -> Void
    let onOpenShadow: () -> Void

    var body: some View {
        NightCard(
            fill: Palette.s1,
            borderColor: Palette.lime.opacity(0.30),
            radius: 22,
            padding: 16
        ) {
            VStack(alignment: .leading, spacing: 12) {
                Text(rewriteText)
                    .lineSpacing(5)
                    .frame(maxWidth: .infinity, alignment: .leading)

                if !gloss.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    Text(gloss)
                        .vocaStyle(VocaType.nightBody.copy(size: 13, lineHeight: 19, color: Palette.text3))
                        .frame(maxWidth: .infinity, alignment: .leading)
                }

                HStack(spacing: 10) {
                    NightButton(
                        label: "朗读",
                        kind: .secondary,
                        size: .medium,
                        icon: FluentIcons.speaker,
                        fullWidth: true,
                        action: onSpeak
                    )
                    NightButton(
                        label: "跟读",
                        kind: .tint,
                        size: .medium,
                        icon: FluentIcons.mic,
                        fullWidth: true,
                        action: onOpenShadow
                    )
                }
            }
        }
    }
}

private struct PinnedSheetFooter: View {
    let onContinue: () -> Void
    let onSaveToVocab: () -> Void

    @Environment(\.vocaSheetBottomInset) private var sheetBottomInset

    var body: some View {
        VStack(spacing: 0) {
            LinearGradient(
                colors: [.clear, Palette.bg],
                startPoint: .top,
                endPoint: .bottom
            )
            .frame(height: 12)

            HStack(spacing: 10) {
                NightButton(
                    label: "继续对话",
                    kind: .secondary,
                    size: .large,
                    fullWidth: true,
                    action: onContinue
                )
                NightButton(
                    label: "收进语块",
                    kind: .primary,
                    size: .large,
                    icon: FluentIcons.bookmark,
                    fullWidth: true,
                    action: onSaveToVocab
                )
            }
            .padding(.horizontal, 20)
            .padding(.top, 4)
            .padding(.bottom, 20 + sheetBottomInset)
            .background(Palette.bg)
        }
    }
}

// MARK: - 辅助计算

private func deriveWordScores(
    pronunciation: PronunciationReview,
    original: String
) -> [WordScore] {
    if !pronunciation.words.isEmpty { return pronunciation.words }
    let badWords = Set(
        pronunciation.phonemes
            .map { $0.word.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            .filter { !$0.isEmpty }
    )
    let ns = original as NSString
    let matches = WordExtractRegex.matches(in: original, range: NSRange(location: 0, length: ns.length))
    return matches.map { match in
        let word = ns.substring(with: match.range)
        let score = badWords.contains(word.lowercased()) ? 58 : 85
        return WordScore(word: word, score: score)
    }
}

private func diffAttributed(
    spans: [DiffSpan],
    baseColor: Color,
    changedColor: Color,
    baseSize: CGFloat,
    baseWeight: Int,
    changedWeight: Int
) -> AttributedString {
    let normalFont = Font(VocaFonts.inter(size: baseSize, weight: baseWeight, opsz: 16))
    let changedFont = Font(VocaFonts.inter(size: baseSize, weight: changedWeight, opsz: 16))
    var out = AttributedString()
    for span in spans {
        var piece = AttributedString(span.text)
        if span.mark == .changed {
            piece.foregroundColor = changedColor
            piece.font = changedFont
        } else {
            piece.foregroundColor = baseColor
            piece.font = normalFont
        }
        out.append(piece)
    }
    return out
}
