import SwiftUI

private let BlindHoldThresholdSec: Double = 0.38
private let BlindWaveBarCount = 24

/// E3/E4 语块盲测屏：进度段、紫光场景掩码卡、三阶脚手架、76->84pt 语音圆钮 + 打字输入，以及 E4 结算页。
public struct BlindTestScreen: View {
    public let state: BlindTestState
    public let recording: Bool
    public let transcribing: Bool
    public let elapsedMs: Int64
    public let levels: [Float]
    public let levelFrame: Int64
    public let onDismiss: () -> Void
    public let onRevealScaffold: (ScaffoldStep) -> Void
    public let onStartVoice: () -> Bool
    public let onStopVoice: (_ cancelled: Bool) -> Void
    public let onSubmitText: (String) -> Void
    public let onSkip: () -> Void
    public let onRestart: () -> Void

    public init(
        state: BlindTestState,
        recording: Bool,
        transcribing: Bool,
        elapsedMs: Int64,
        levels: [Float],
        levelFrame: Int64,
        onDismiss: @escaping () -> Void,
        onRevealScaffold: @escaping (ScaffoldStep) -> Void,
        onStartVoice: @escaping () -> Bool,
        onStopVoice: @escaping (_ cancelled: Bool) -> Void,
        onSubmitText: @escaping (String) -> Void,
        onSkip: @escaping () -> Void,
        onRestart: @escaping () -> Void
    ) {
        self.state = state
        self.recording = recording
        self.transcribing = transcribing
        self.elapsedMs = elapsedMs
        self.levels = levels
        self.levelFrame = levelFrame
        self.onDismiss = onDismiss
        self.onRevealScaffold = onRevealScaffold
        self.onStartVoice = onStartVoice
        self.onStopVoice = onStopVoice
        self.onSubmitText = onSubmitText
        self.onSkip = onSkip
        self.onRestart = onRestart
    }

    public var body: some View {
        if state.finished {
            BlindTestResultView(items: state.items, onDismiss: onDismiss, onRestart: onRestart)
        } else if state.loading {
            BlindTestLoadingView(onDismiss: onDismiss)
        } else if state.items.isEmpty {
            BlindTestEmptyView(onDismiss: onDismiss)
        } else {
            BlindTestActiveView(
                state: state,
                recording: recording,
                transcribing: transcribing,
                elapsedMs: elapsedMs,
                levels: levels,
                onDismiss: onDismiss,
                onRevealScaffold: onRevealScaffold,
                onStartVoice: onStartVoice,
                onStopVoice: onStopVoice,
                onSubmitText: onSubmitText,
                onSkip: onSkip
            )
        }
    }
}

private struct BlindTestLoadingView: View {
    let onDismiss: () -> Void

    var body: some View {
        NightAmbientCanvas(topGlowColor: Palette.pink, topGlowAlpha: 0.25) {
            VStack(spacing: 0) {
                NightTopBar(kind: .close, title: "盲测", onLeadingClick: onDismiss)
                Spacer()
                BlindStatusStrip(dotColor: Palette.pink, label: "正在准备场景…")
                Spacer()
            }
        }
    }
}

private struct BlindTestEmptyView: View {
    let onDismiss: () -> Void

    var body: some View {
        NightAmbientCanvas(topGlowColor: Palette.pink, topGlowAlpha: 0.25) {
            VStack(spacing: 0) {
                NightTopBar(kind: .close, title: "盲测", onLeadingClick: onDismiss)
                Spacer()
                VStack(spacing: 18) {
                    Text("还没有可盲测的语块")
                        .vocaStyle(VocaType.nightBody.withColor(Palette.text3))
                    NightButton(label: "返回", kind: .secondary, size: .medium, action: onDismiss)
                }
                .padding(.horizontal, Spacing.screen)
                Spacer()
            }
        }
    }
}

// MARK: - E3 盲测进行中

private struct BlindTestActiveView: View {
    let state: BlindTestState
    let recording: Bool
    let transcribing: Bool
    let elapsedMs: Int64
    let levels: [Float]
    let onDismiss: () -> Void
    let onRevealScaffold: (ScaffoldStep) -> Void
    let onStartVoice: () -> Bool
    let onStopVoice: (_ cancelled: Bool) -> Void
    let onSubmitText: (String) -> Void
    let onSkip: () -> Void

    @State private var textMode = false
    @State private var draft = ""
    @State private var previewStep: ScaffoldStep?

    private var safeIndex: Int {
        max(0, min(state.items.count - 1, state.currentIndex))
    }

    var body: some View {
        let item = state.items[safeIndex]
        let activeHintStep = previewStep ?? item.revealedStep

        NightAmbientCanvas(topGlowColor: Palette.pink, topGlowAlpha: 0.25) {
            VStack(spacing: 0) {
                NightTopBar(
                    kind: .close,
                    title: "盲测 \(safeIndex + 1) / \(max(1, state.items.count))",
                    onLeadingClick: onDismiss
                )

                Spacer().frame(height: 6)

                HStack(spacing: 6) {
                    ForEach(0..<max(1, state.items.count), id: \.self) { index in
                        RoundedRectangle(cornerRadius: 3, style: .continuous)
                            .fill(index <= safeIndex ? Palette.pink : Palette.text1.opacity(0.10))
                            .frame(maxWidth: .infinity)
                            .frame(height: 6)
                    }
                }
                .padding(.horizontal, 24)

                ScrollView(showsIndicators: false) {
                    VStack(alignment: .leading, spacing: 0) {
                        Spacer().frame(height: 24)

                        BlindScenarioCard(item: item)

                        Spacer().frame(height: 24)

                        Text("提示")
                            .vocaStyle(VocaType.sectionLabel)

                        Spacer().frame(height: 10)

                        BlindScaffoldRow(
                            revealedStep: item.revealedStep,
                            onReveal: { step in
                                previewStep = nil
                                Haptics.light()
                                onRevealScaffold(step)
                            },
                            onInspectUsed: { step in
                                previewStep = step
                            }
                        )

                        if let step = activeHintStep {
                            BlindHintCard(text: scaffoldHintText(item: item, step: step))
                                .padding(.top, 14)
                                .transition(.move(edge: .top).combined(with: .opacity))
                        }

                        Spacer().frame(height: 20)
                    }
                    .padding(.horizontal, 24)
                    .animation(VocaMotion.resolve(VocaMotion.popup), value: activeHintStep)
                }

                if recording {
                    BlindLiveRecordingBar(
                        elapsedMs: elapsedMs,
                        levels: levels,
                        onCancel: {
                            Haptics.rigid()
                            onStopVoice(true)
                        }
                    )
                    .padding(.horizontal, 20)
                    .padding(.vertical, 6)
                } else if transcribing {
                    BlindStatusStrip(dotColor: Palette.lime, label: "正在转写…")
                        .padding(.vertical, 8)
                }

                if textMode && !recording {
                    BlindTextAnswerBar(
                        draft: $draft,
                        enabled: !transcribing,
                        onSwitchToVoice: { textMode = false },
                        onSubmit: {
                            let cleaned = draft.trimmingCharacters(in: .whitespacesAndNewlines)
                            guard !cleaned.isEmpty, !transcribing else { return }
                            draft = ""
                            textMode = false
                            onSubmitText(cleaned)
                        }
                    )
                } else {
                    BlindVoiceDock(
                        recording: recording,
                        transcribing: transcribing,
                        onOpenKeyboard: { textMode = true },
                        onStartVoice: onStartVoice,
                        onStopVoice: onStopVoice,
                        onSkip: onSkip
                    )
                }
            }
        }
        .onChange(of: safeIndex) { _, _ in
            previewStep = nil
            draft = ""
        }
        .onChange(of: item.revealedStep) { _, _ in
            previewStep = nil
        }
    }
}

private struct BlindScenarioCard: View {
    let item: BlindTestItem

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 28, style: .continuous)
        let words = item.card.word
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .split(whereSeparator: \.isWhitespace)
            .map(String.init)
        let revealed = item.revealedStep == .full

        VStack(alignment: .leading, spacing: 14) {
            NightPill(
                label: "场景",
                fill: Palette.violet.opacity(0.25),
                contentColor: Palette.lavender,
                height: 26,
                horizontalPadding: 12,
                fontSize: 12,
                fontWeight: 600
            )

            Text(item.scenario)
                .font(Font(VocaFonts.inter(size: 18, weight: 500, opsz: 16)))
                .lineSpacing(max(0, 27 - VocaFonts.inter(size: 18, weight: 500, opsz: 16).lineHeight))
                .foregroundStyle(Palette.text1)

            if !words.isEmpty {
                FlowLayout(horizontalSpacing: 6, verticalSpacing: 6) {
                    ForEach(Array(words.enumerated()), id: \.offset) { _, word in
                        if revealed {
                            Text(word)
                                .font(Font(VocaFonts.inter(size: 13, weight: 600, opsz: 16)))
                                .foregroundStyle(Palette.text1)
                                .padding(.horizontal, 8)
                                .frame(height: 24)
                                .background(
                                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                                        .fill(Palette.pink.opacity(0.25))
                                )
                        } else {
                            let blockWidth = CGFloat(max(36, min(88, word.count * 9 + 18)))
                            RoundedRectangle(cornerRadius: 6, style: .continuous)
                                .fill(Palette.pink.opacity(0.25))
                                .frame(width: blockWidth, height: 22)
                        }
                    }
                }
            }
        }
        .padding(22)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(shape.fill(Palette.s1))
        .overlay(shape.strokeBorder(Palette.violet.opacity(0.50), lineWidth: 1.5))
        .nightGlow(color: Palette.violet, alpha: 0.25, radius: 28)
    }
}

private enum ScaffoldChipState {
    case used
    case next
    case locked
}

private extension ScaffoldStep {
    var orderIndex: Int {
        switch self {
        case .context: return 0
        case .firstWord: return 1
        case .full: return 2
        }
    }
}

private struct BlindScaffoldRow: View {
    let revealedStep: ScaffoldStep?
    let onReveal: (ScaffoldStep) -> Void
    let onInspectUsed: (ScaffoldStep) -> Void

    private let entries: [(ScaffoldStep, String)] = [
        (.context, "情境"),
        (.firstWord, "首词"),
        (.full, "完整"),
    ]

    var body: some View {
        let revealedOrdinal = revealedStep?.orderIndex ?? -1
        HStack(spacing: 8) {
            ForEach(entries, id: \.0) { step, label in
                let chipState: ScaffoldChipState = {
                    if step.orderIndex <= revealedOrdinal { return .used }
                    if step.orderIndex == revealedOrdinal + 1 { return .next }
                    return .locked
                }()
                BlindScaffoldChip(label: label, state: chipState) {
                    switch chipState {
                    case .next: onReveal(step)
                    case .used: onInspectUsed(step)
                    case .locked: break
                    }
                }
            }
        }
    }
}

private struct BlindScaffoldChip: View {
    let label: String
    let state: ScaffoldChipState
    let onTap: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        let fill: Color = (state == .used) ? Palette.lavender.opacity(0.16) : Palette.s2
        let tint: Color = (state == .locked) ? Palette.text3 : Palette.lavender
        let icon: FluentIcon = {
            switch state {
            case .used: return FluentIcons.check
            case .next: return FluentIcons.lightbulb
            case .locked: return FluentIcons.lock
            }
        }()

        Button(action: onTap) {
            HStack(spacing: 8) {
                FluentIconView(icon, size: 16, tint: tint)
                Text(label)
                    .font(Font(VocaFonts.inter(size: 13, weight: 600, opsz: 16)))
                    .foregroundStyle(tint)
                    .lineLimit(1)
            }
            .padding(.horizontal, 14)
            .frame(height: 40)
            .background(shape.fill(fill))
            .overlay {
                if state == .next {
                    shape.strokeBorder(Palette.lavender.opacity(0.60), lineWidth: 1)
                }
            }
            .opacity(state == .locked ? 0.40 : 1.0)
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .disabled(state == .locked)
    }
}

private struct BlindHintCard: View {
    let text: String

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
        HStack(spacing: 10) {
            FluentIconView(FluentIcons.lightbulb, size: 18, tint: Palette.lavender)
            Text(text)
                .font(Font(VocaFonts.inter(size: 14, weight: 500, opsz: 16)))
                .foregroundStyle(Palette.lavender)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(shape.fill(Palette.lavender.opacity(0.10)))
    }
}

private func scaffoldHintText(item: BlindTestItem, step: ScaffoldStep) -> String {
    switch step {
    case .context:
        let hint = item.contextHint.trimmingCharacters(in: .whitespacesAndNewlines)
        return hint.isEmpty ? item.card.meaning : hint
    case .firstWord:
        let first = item.card.word
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .split(whereSeparator: \.isWhitespace)
            .first
            .map(String.init) ?? ""
        return "开头词：\(first) ..."
    case .full:
        return "完整表达：\(item.card.word)"
    }
}

private struct BlindLiveRecordingBar: View {
    let elapsedMs: Int64
    let levels: [Float]
    let onCancel: () -> Void

    private var waveLevels: [Float] {
        if levels.isEmpty { return Array(repeating: 0.14, count: BlindWaveBarCount) }
        let tail = Array(levels.suffix(BlindWaveBarCount))
        if tail.count < BlindWaveBarCount {
            return Array(repeating: Float(0.14), count: BlindWaveBarCount - tail.count) + tail
        }
        return tail
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        HStack(spacing: 10) {
            Circle()
                .fill(Palette.danger)
                .frame(width: 8, height: 8)
                .nightGlow(color: Palette.danger, alpha: 0.80, radius: 6)
            Text(formatClockShort(elapsedMs))
                .font(Font(VocaFonts.mono(size: 13, weight: 500, tabularNumbers: true)))
                .foregroundStyle(Palette.text1)
            NightWaveBars(levels: waveLevels, activeColor: Palette.lime, progressRatio: 1.0)
                .frame(maxWidth: .infinity)
                .frame(height: 24)
            NightIconButton(
                icon: FluentIcons.dismiss,
                accessibilityLabel: "取消录音",
                size: 28,
                iconSize: 14,
                tintOverride: Palette.danger,
                fillOverride: Palette.dangerTint,
                action: onCancel
            )
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(shape.fill(Palette.s2))
        .overlay(shape.strokeBorder(Palette.strokeSoft, lineWidth: 1))
    }
}

private struct BlindStatusStrip: View {
    let dotColor: Color
    let label: String

    var body: some View {
        HStack(spacing: 8) {
            Circle()
                .fill(dotColor)
                .frame(width: 8, height: 8)
                .nightGlow(color: dotColor, alpha: 0.85, radius: 6)
            Text(label)
                .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                .foregroundStyle(Palette.text2)
        }
        .padding(.horizontal, 14)
        .frame(height: 36)
        .background(Capsule().fill(Palette.s2))
        .overlay(Capsule().strokeBorder(Palette.strokeSoft, lineWidth: 1))
    }
}

private struct BlindTextAnswerBar: View {
    @Binding var draft: String
    let enabled: Bool
    let onSwitchToVoice: () -> Void
    let onSubmit: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            NightIconButton(
                icon: FluentIcons.mic,
                accessibilityLabel: "语音输入",
                kind: .surface,
                size: 44,
                iconSize: 20,
                action: onSwitchToVoice
            )
            NightField(
                text: $draft,
                placeholder: "输入地道表达…",
                focused: true,
                singleLine: true,
                submitLabel: .send,
                enabled: enabled,
                onSubmit: onSubmit
            )
            NightIconButton(
                icon: FluentIcons.up,
                accessibilityLabel: "提交回答",
                kind: .solid,
                size: 44,
                iconSize: 20,
                enabled: enabled && !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                action: onSubmit
            )
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }
}

private struct BlindVoiceDock: View {
    let recording: Bool
    let transcribing: Bool
    let onOpenKeyboard: () -> Void
    let onStartVoice: () -> Bool
    let onStopVoice: (_ cancelled: Bool) -> Void
    let onSkip: () -> Void

    @State private var pressDownAt: Date?
    @State private var startedOnThisPress = false
    @GestureState private var isPressing = false

    var body: some View {
        let barShape = RoundedRectangle(cornerRadius: 34, style: .continuous)
        let orbSize: CGFloat = recording ? 84 : 76

        ZStack(alignment: .bottom) {
            HStack {
                NightIconButton(
                    icon: FluentIcons.keyboard,
                    accessibilityLabel: "文字输入",
                    size: 44,
                    iconSize: 22,
                    tintOverride: Palette.text2,
                    enabled: !recording && !transcribing,
                    action: onOpenKeyboard
                )
                Spacer()
                NightPill(
                    label: "跳过",
                    fill: Palette.s2,
                    contentColor: Palette.text2,
                    height: 36,
                    horizontalPadding: 14,
                    fontSize: 13,
                    fontWeight: 600,
                    onTap: (!recording && !transcribing) ? onSkip : nil
                )
                .opacity((!recording && !transcribing) ? 1.0 : 0.40)
            }
            .padding(.horizontal, 14)
            .frame(maxWidth: .infinity)
            .frame(height: 68)
            .background(barShape.fill(Palette.dockFill))
            .overlay(barShape.strokeBorder(Palette.strokeSubtle, lineWidth: 1))

            // 固定 88×88pt 未变换手势区，按住 >= 380ms 松手提交，短点启停免手持
            VStack {
                ZStack {
                    NightOrb(
                        icon: recording ? nil : FluentIcons.mic,
                        size: orbSize,
                        iconSize: 32,
                        fill: Palette.lime,
                        iconTint: Palette.bg,
                        glowAlpha: recording ? 0.70 : 0.55,
                        glowRadius: recording ? 28 : 23,
                        enabled: !transcribing,
                        showStopSquare: recording,
                        stopSquareSize: 24,
                        stopSquareRadius: 6
                    )
                    .animation(.easeOut(duration: 0.14), value: recording)
                }
                .frame(width: 88, height: 88)
                .contentShape(Circle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .updating($isPressing) { _, state, _ in
                            state = true
                        }
                        .onChanged { _ in
                            guard pressDownAt == nil else { return }
                            pressDownAt = Date()
                            guard !transcribing else { return }
                            if !recording {
                                let started = onStartVoice()
                                startedOnThisPress = started
                                if started {
                                    Haptics.medium()
                                } else {
                                    Haptics.error()
                                }
                            } else {
                                startedOnThisPress = false
                            }
                        }
                        .onEnded { _ in
                            let down = pressDownAt
                            pressDownAt = nil
                            guard !transcribing else {
                                startedOnThisPress = false
                                return
                            }
                            if !startedOnThisPress && recording {
                                Haptics.success()
                                onStopVoice(false)
                            } else if startedOnThisPress, let down {
                                let heldSec = Date().timeIntervalSince(down)
                                if heldSec >= BlindHoldThresholdSec {
                                    Haptics.success()
                                    onStopVoice(false)
                                }
                            }
                            startedOnThisPress = false
                        }
                )
                .onChange(of: isPressing) { _, pressing in
                    guard !pressing else { return }
                    DispatchQueue.main.async {
                        guard pressDownAt != nil else { return }
                        pressDownAt = nil
                        let wasHoldStart = startedOnThisPress
                        startedOnThisPress = false
                        if wasHoldStart && recording {
                            onStopVoice(true)
                        }
                    }
                }
                .accessibilityAddTraits(.isButton)
                .accessibilityLabel(recording ? "停止录音并提交" : "按住或点击说话")

                Spacer(minLength: 0)
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: 98)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }
}

// MARK: - E4 盲测结果页

private struct BlindTestResultView: View {
    let items: [BlindTestItem]
    let onDismiss: () -> Void
    let onRestart: () -> Void

    private var recalledCount: Int {
        items.filter { $0.outcome == .active || $0.outcome == .hinted }.count
    }

    var body: some View {
        NightAmbientCanvas(
            topGlowColor: Palette.lime,
            topGlowAlpha: 0.25,
            bottomGlowColor: Palette.lime,
            bottomGlowAlpha: 0.20
        ) {
            VStack(spacing: 0) {
                NightTopBar(kind: .close, title: "盲测", onLeadingClick: onDismiss)

                BlindResultHeroHeader(recalledCount: recalledCount, totalCount: items.count)

                ScrollView(showsIndicators: false) {
                    LazyVStack(spacing: 10) {
                        ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                            BlindResultRow(item: item)
                        }
                    }
                    .padding(.horizontal, Spacing.screen)
                    .padding(.top, 8)
                    .padding(.bottom, 12)
                }

                HStack(spacing: 10) {
                    NightButton(
                        label: "再测一轮",
                        kind: .secondary,
                        size: .large,
                        icon: FluentIcons.retry,
                        fullWidth: true,
                        action: onRestart
                    )
                    NightButton(
                        label: "完成",
                        kind: .primary,
                        size: .large,
                        fullWidth: true,
                        action: onDismiss
                    )
                }
                .padding(.horizontal, Spacing.screen)
                .padding(.vertical, 16)
            }
        }
    }
}

private struct BlindResultHeroHeader: View {
    let recalledCount: Int
    let totalCount: Int

    var body: some View {
        ZStack {
            GeometryReader { geo in
                ZStack {
                    confettiDot(size: 10, color: Palette.lime)
                        .position(x: 55, y: 49)
                    RoundedRectangle(cornerRadius: 4, style: .continuous)
                        .fill(Palette.pink)
                        .frame(width: 16, height: 16)
                        .rotationEffect(.degrees(25))
                        .position(x: geo.size.width - 102, y: 32)
                    confettiDot(size: 12, color: Palette.pink)
                        .position(x: geo.size.width - 54, y: 60)
                    confettiDot(size: 8, color: Palette.lavender)
                        .position(x: 90, y: geo.size.height - 30)
                    confettiDot(size: 9, color: Palette.amber)
                        .position(x: geo.size.width - 74, y: geo.size.height - 38)
                }
            }
            .allowsHitTesting(false)

            VStack(spacing: 6) {
                Text("\(recalledCount)/\(totalCount)")
                    .font(Font(VocaFonts.inter(size: 96, weight: 800, opsz: 32, tabularNumbers: true)))
                    .tracking(-3.84)
                    .foregroundStyle(Palette.lime)
                Text("叫得出来")
                    .font(Font(VocaFonts.inter(size: 15, weight: 600, opsz: 16)))
                    .foregroundStyle(Palette.text3)
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: 216)
    }

    private func confettiDot(size: CGFloat, color: Color) -> some View {
        Circle()
            .fill(color)
            .frame(width: size, height: size)
            .nightGlow(color: color, alpha: 0.60, radius: 8)
    }
}

private struct BlindResultRow: View {
    let item: BlindTestItem

    private var meta: (accent: Color, label: String) {
        switch item.outcome {
        case .active: return (Palette.lime, "主动用出")
        case .hinted: return (Palette.lavender, "提示后")
        case .missed, .pending: return (Palette.pink, "没用出")
        }
    }

    var body: some View {
        let info = meta
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        HStack(spacing: 12) {
            Circle()
                .fill(info.accent)
                .frame(width: 10, height: 10)
                .nightGlow(color: info.accent, alpha: 0.80, radius: 8)

            Text(item.card.word)
                .font(Font(VocaFonts.inter(size: 16, weight: 600, opsz: 16)))
                .foregroundStyle(Palette.text1)
                .lineLimit(1)
                .truncationMode(.tail)
                .frame(maxWidth: .infinity, alignment: .leading)

            NightPill(
                label: info.label,
                fill: info.accent.opacity(0.16),
                contentColor: info.accent,
                height: 28,
                horizontalPadding: 12,
                fontSize: 12,
                fontWeight: 600
            )
        }
        .padding(.horizontal, 16)
        .frame(maxWidth: .infinity)
        .frame(height: 64)
        .background(shape.fill(Palette.s1))
    }
}
