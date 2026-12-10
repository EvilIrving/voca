import SwiftUI

/// 夜光语音坞与圆钮尺寸（对应 Figma 21 · 夜光 · 组件 Dock / Orb / SendRing）。
public enum NightDockSpec {
    public static let dockHeight: CGFloat = 98
    public static let barHeight: CGFloat = 68
    public static let barRadius: CGFloat = 34
    public static let sidePadding: CGFloat = 16
    public static let bottomPadding: CGFloat = 12
    public static let orbIdleSize: CGFloat = 76
    public static let orbHoldSize: CGFloat = 104
    public static let sendRingSize: CGFloat = 92
    public static let dockActionSize: CGFloat = 44
    public static let recMeterBars: Int = 38
    public static let timelineBars: Int = 30
    public static let totalBottomClearance: CGFloat = dockHeight + bottomPadding + 14
}

private let CaptureGraceNanoseconds: UInt64 = 250_000_000

/// 夜光语音输入系统（B1/B2 语音坞、B3 按住说、B4 免手持、B5 暂停试听、B6 转文字草稿、C3 打字）。
/// 手势层独立挂在未变换的 88×88pt 居中圆钮命中区上，确保 Idle→Holding 视觉放大 104pt 时不中断同一段指针事件。
public struct VoiceInputBar: View {
    public let elapsedMs: Int64
    public let levels: [Float]
    public let levelFrame: Int64
    public let recording: Bool
    public let recordingHeld: Bool
    public let acceptsText: Bool
    public let preview: VoicePreview?
    public let vocabToday: Int
    public let voiceDraft: VoiceDraftState?
    public let onVocabClick: () -> Void
    public let onTranscribeToDraft: () -> Void
    public let onUpdateVoiceDraft: (String) -> Void
    public let onSendVoiceDraft: () -> Void
    public let onDiscardVoiceDraft: () -> Void
    public let onPlayVoiceDraft: () -> Void
    public let onPressStart: () -> Bool
    public let onArmed: (Bool) -> Void
    public let onPressEnd: (_ cancelled: Bool) -> Void
    public let onHold: (_ held: Bool) -> Void
    public let onPreviewToggle: () -> Void
    public let onPreviewSeek: ((Double) -> Void)?
    public let onSendText: (String) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var typedDraft = ""
    @State private var typing = false
    @State private var gesture = VoiceGestureState()
    @State private var outsideOrb = false
    @State private var gestureActive = false
    @State private var holdTriggered = false
    @State private var holdTask: Task<Void, Never>?
    @State private var carriedScrimAlpha: Double = 0.60
    @State private var carriedDraft: VoiceDraftState?
    @State private var carriedPhase: VoicePhase = .idle
    @GestureState private var isOrbPressing = false

    @FocusState private var typingFocused: Bool

    public init(
        elapsedMs: Int64,
        levels: [Float],
        levelFrame: Int64,
        recording: Bool,
        recordingHeld: Bool = false,
        acceptsText: Bool = true,
        preview: VoicePreview? = nil,
        vocabToday: Int = 0,
        voiceDraft: VoiceDraftState? = nil,
        onVocabClick: @escaping () -> Void = {},
        onTranscribeToDraft: @escaping () -> Void = {},
        onUpdateVoiceDraft: @escaping (String) -> Void = { _ in },
        onSendVoiceDraft: @escaping () -> Void = {},
        onDiscardVoiceDraft: @escaping () -> Void = {},
        onPlayVoiceDraft: @escaping () -> Void = {},
        onPressStart: @escaping () -> Bool,
        onArmed: @escaping (Bool) -> Void = { _ in },
        onPressEnd: @escaping (_ cancelled: Bool) -> Void,
        onHold: @escaping (_ held: Bool) -> Void = { _ in },
        onPreviewToggle: @escaping () -> Void = {},
        onPreviewSeek: ((Double) -> Void)? = nil,
        onSendText: @escaping (String) -> Void
    ) {
        self.elapsedMs = elapsedMs
        self.levels = levels
        self.levelFrame = levelFrame
        self.recording = recording
        self.recordingHeld = recordingHeld
        self.acceptsText = acceptsText
        self.preview = preview
        self.vocabToday = vocabToday
        self.voiceDraft = voiceDraft
        self.onVocabClick = onVocabClick
        self.onTranscribeToDraft = onTranscribeToDraft
        self.onUpdateVoiceDraft = onUpdateVoiceDraft
        self.onSendVoiceDraft = onSendVoiceDraft
        self.onDiscardVoiceDraft = onDiscardVoiceDraft
        self.onPlayVoiceDraft = onPlayVoiceDraft
        self.onPressStart = onPressStart
        self.onArmed = onArmed
        self.onPressEnd = onPressEnd
        self.onHold = onHold
        self.onPreviewToggle = onPreviewToggle
        self.onPreviewSeek = onPreviewSeek
        self.onSendText = onSendText
    }

    private var phase: VoicePhase { gesture.phase }

    private var showOverlayScrim: Bool {
        voiceDraft != nil || phase != .idle
    }

    private var targetScrimAlpha: Double {
        if voiceDraft != nil { return 0.50 }
        switch phase {
        case .holding, .locked: return 0.80
        case .paused: return 0.60
        case .idle, .cancelling: return 0.0
        }
    }

    private var orbGestureMounted: Bool {
        voiceDraft == nil && !typing && (phase == .idle || phase == .holding)
    }

    private var hitHandsFreeCap: Bool {
        phase == .locked && elapsedMs >= VoiceGesture.maxHandsFreeMs
    }

    public var body: some View {
        let displayScrimAlpha = showOverlayScrim ? targetScrimAlpha : carriedScrimAlpha
        let displayDraft = showOverlayScrim ? voiceDraft : carriedDraft
        let displayPhase = showOverlayScrim ? phase : carriedPhase

        GeometryReader { geo in
            let span = VoiceGesture.cancelSpan(bandWidth: geo.size.width)

            ZStack(alignment: .bottom) {
                // 1) 全舞台压暗遮罩与仪表层
                if showOverlayScrim {
                    ZStack {
                        Palette.bg.opacity(displayScrimAlpha)
                            .ignoresSafeArea()
                            .contentShape(Rectangle())
                            .onTapGesture {}

                        if let draft = displayDraft {
                            VoiceDraftCard(
                                draft: draft,
                                isPreviewPlaying: preview?.playing == true,
                                onUpdate: onUpdateVoiceDraft,
                                onPlay: onPlayVoiceDraft,
                                onDiscard: onDiscardVoiceDraft,
                                onRerecord: {
                                    onDiscardVoiceDraft()
                                    startHandsFreeDirectly()
                                },
                                onSend: onSendVoiceDraft
                            )
                            .padding(.horizontal, 12)
                        } else if displayPhase == .holding || displayPhase == .locked {
                            VStack {
                                Spacer()
                                RecMeter(
                                    stateLabel: displayPhase == .holding ? "按住说" : "免手持",
                                    elapsedMs: elapsedMs,
                                    levels: levels
                                )
                                .padding(.bottom, displayPhase == .holding ? 216 : 184)
                                .animation(VocaMotion.resolve(.easeOut(duration: 0.18), reducedMotion: reduceMotion), value: displayPhase)
                            }
                        } else if displayPhase == .paused {
                            VStack {
                                Spacer()
                                PausedTimeline(
                                    preview: preview,
                                    levels: levels,
                                    elapsedMs: elapsedMs,
                                    onToggle: onPreviewToggle,
                                    onSeek: onPreviewSeek
                                )
                                .padding(.horizontal, 20)
                                .padding(.bottom, NightDockSpec.dockHeight + NightDockSpec.bottomPadding + 18)
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .zIndex(0)
                    .transition(.opacity)
                }

                // 2) 底部交互区：B3 按住说 / C3 打字条 / B1-B2-B4-B5 夜光语音坞
                if voiceDraft == nil {
                    if typing {
                        TypingComposeBar(
                            text: $typedDraft,
                            focused: $typingFocused,
                            onClose: closeTyping,
                            onSend: sendTypedDraft
                        )
                        .padding(.horizontal, 8)
                        .padding(.vertical, 10)
                    } else if phase == .holding {
                        HoldRecordingFooter(outsideOrb: outsideOrb)
                    } else {
                        NightVoiceDock(
                            phase: phase,
                            elapsedMs: elapsedMs,
                            acceptsText: acceptsText,
                            vocabToday: vocabToday,
                            onOpenTyping: openTyping,
                            onVocabClick: onVocabClick,
                            onCancel: {
                                Haptics.rigid()
                                dispatch(.cancel)
                            },
                            onToText: {
                                Haptics.light()
                                dispatch(.toText)
                            },
                            onSend: {
                                Haptics.success()
                                dispatch(.send)
                            },
                            onPause: {
                                Haptics.light()
                                dispatch(.pause)
                            },
                            onResume: {
                                Haptics.medium()
                                dispatch(.resume)
                            }
                        )
                        .padding(.horizontal, NightDockSpec.sidePadding)
                        .padding(.bottom, NightDockSpec.bottomPadding)
                    }
                }

                // 3) 独立手势层：严格挂在无缩放、无位移的 88×88pt 居中区域上，保证 190ms 切换不断指针
                if orbGestureMounted {
                    Color.clear
                        .frame(width: 88, height: 88)
                        .contentShape(Circle())
                        .gesture(nightOrbGesture(span: span))
                        .padding(.bottom, NightDockSpec.bottomPadding + 16)
                        .zIndex(2)
                        .accessibilityAddTraits(.isButton)
                        .accessibilityLabel(phase == .holding ? "松开发送，滑出取消" : "按住说话，点一下免手持")
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
            .animation(VocaMotion.resolve(VocaMotion.toast, reducedMotion: reduceMotion), value: showOverlayScrim)
        }
        .onChange(of: isOrbPressing) { _, pressing in
            guard !pressing else { return }
            // 系统打断触摸（来电、拉通知栏/控制中心）不会触发 DragGesture.onEnded，仅会重置 @GestureState；
            // 推迟一个主循环周期若 gestureActive 仍为真，即按作废安全收尾，杜绝卡死与误发。
            DispatchQueue.main.async {
                guard gestureActive else { return }
                holdTask?.cancel()
                holdTask = nil
                gestureActive = false
                holdTriggered = false
                outsideOrb = false
                onArmed(false)
                dispatch(
                    .up(
                        leftSpeed: 0,
                        upSpeed: 0,
                        span: VoiceGesture.cancelSpanDefault,
                        tapStartsHandsFree: false,
                        outsideOrb: true
                    )
                )
            }
        }
        .onChange(of: recordingHeld) { _, held in
            // 退后台由 ViewModel 自动暂停录音时，同步把输入坞从免手持/长按切入暂停试听态，回前台状态严丝合缝。
            if held && (gesture.phase == .locked || gesture.phase == .holding) {
                holdTask?.cancel()
                holdTask = nil
                gestureActive = false
                holdTriggered = false
                outsideOrb = false
                var next = gesture
                next.phase = .paused
                next.pressed = false
                next.cancelStaged = false
                next.raw = .none
                next.shift = .none
                gesture = next
            }
        }
        .onChange(of: showOverlayScrim) { _, visible in
            if visible {
                carriedScrimAlpha = targetScrimAlpha
                carriedDraft = voiceDraft
                carriedPhase = phase
            }
        }
        .onChange(of: voiceDraft) { _, next in
            if next != nil { carriedDraft = next }
        }
        .onChange(of: phase) { _, next in
            if next != .idle { carriedPhase = next }
        }
        .onChange(of: acceptsText) { _, accepted in
            if !accepted && typing { closeTyping() }
        }
        .onChange(of: hitHandsFreeCap) { _, capped in
            if capped {
                Haptics.warning()
                dispatch(.pause)
            }
        }
        .task(id: "\(recording)-\(phase)") {
            let currentPhase = phase
            guard currentPhase != .idle, !recording else { return }
            try? await Task.sleep(nanoseconds: CaptureGraceNanoseconds)
            guard !Task.isCancelled else { return }
            if !recording && phase == currentPhase {
                outsideOrb = false
                dispatch(.turnEnded)
            }
        }
        .onDisappear {
            holdTask?.cancel()
            holdTask = nil
        }
    }

    // MARK: - 手势与状态分发

    private func nightOrbGesture(span: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 0, coordinateSpace: .local)
            .updating($isOrbPressing) { _, state, _ in
                state = true
            }
            .onChanged { value in
                if !gestureActive {
                    gestureActive = true
                    holdTriggered = false
                    outsideOrb = false
                    Haptics.prepare()
                    Haptics.light()
                    let downMs = currentUptimeMs()
                    dispatch(.down(atMs: downMs))

                    holdTask?.cancel()
                    holdTask = Task { @MainActor in
                        try? await Task.sleep(nanoseconds: UInt64(VoiceGesture.holdMs) * 1_000_000)
                        guard !Task.isCancelled, gestureActive else { return }
                        holdTriggered = true
                        dispatch(.held(atMs: currentUptimeMs()))
                    }
                }

                if holdTriggered || gesture.phase == .holding {
                    let dist = hypot(value.translation.width, value.translation.height)
                    let isOutside = dist >= VoiceGesture.orbCancelDistance
                    if isOutside != outsideOrb {
                        outsideOrb = isOutside
                        onArmed(isOutside)
                        if isOutside {
                            Haptics.warning()
                        } else {
                            Haptics.light()
                        }
                    }
                }
            }
            .onEnded { value in
                holdTask?.cancel()
                holdTask = nil
                guard gestureActive else { return }
                gestureActive = false

                let dist = hypot(value.translation.width, value.translation.height)
                let finalOutside = dist >= VoiceGesture.orbCancelDistance

                if holdTriggered {
                    outsideOrb = false
                    holdTriggered = false
                    onArmed(false)
                    if finalOutside {
                        Haptics.rigid()
                    } else {
                        Haptics.success()
                    }
                    dispatch(
                        .up(
                            leftSpeed: 0,
                            upSpeed: 0,
                            span: span,
                            tapStartsHandsFree: true,
                            outsideOrb: finalOutside
                        )
                    )
                } else {
                    outsideOrb = false
                    // 短按抬手前已明显滑离圆钮范围视为取消点击，不误开免手持录音。
                    if finalOutside {
                        var reset = gesture
                        reset.pressed = false
                        reset.raw = .none
                        reset.shift = .none
                        gesture = reset
                    } else {
                        dispatch(
                            .up(
                                leftSpeed: 0,
                                upSpeed: 0,
                                span: span,
                                tapStartsHandsFree: true,
                                outsideOrb: false
                            )
                        )
                    }
                }
            }
    }

    private func dispatch(_ event: VoiceGestureEvent) {
        let before = gesture
        let reduction = before.reduce(event)
        let after = reduction.state
        gesture = after

        if after.phase == .paused && before.phase != .paused {
            onHold(true)
        }
        if before.phase == .paused && after.phase == .locked {
            onHold(false)
        }

        for action in reduction.actions {
            switch action {
            case .startRecording:
                typing = false
                typingFocused = false
                if onPressStart() {
                    Haptics.medium()
                } else {
                    Haptics.error()
                    outsideOrb = false
                    holdTriggered = false
                    gesture = gesture.reduce(.turnEnded).state
                }
            case .stageCancel(let staged):
                onArmed(staged)
            case .finish(let cancelled):
                outsideOrb = false
                onPressEnd(cancelled)
            case .transcribeToDraft:
                outsideOrb = false
                onTranscribeToDraft()
            case .openDraft:
                openTyping()
            }
        }
    }

    private func startHandsFreeDirectly() {
        typing = false
        typingFocused = false
        if onPressStart() {
            outsideOrb = false
            gesture = VoiceGestureState(phase: .locked)
            Haptics.medium()
        }
    }

    private func openTyping() {
        guard acceptsText else { return }
        typing = true
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 40_000_000)
            if typing { typingFocused = true }
        }
    }

    private func closeTyping() {
        typing = false
        typingFocused = false
    }

    private func sendTypedDraft() {
        let clean = typedDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        typedDraft = ""
        closeTyping()
        onSendText(clean)
    }

    private func currentUptimeMs() -> Int64 {
        Int64(ProcessInfo.processInfo.systemUptime * 1000.0)
    }
}

// MARK: - B1/B2/B4/B5 三态语音坞

private struct NightVoiceDock: View {
    let phase: VoicePhase
    let elapsedMs: Int64
    let acceptsText: Bool
    let vocabToday: Int
    let onOpenTyping: () -> Void
    let onVocabClick: () -> Void
    let onCancel: () -> Void
    let onToText: () -> Void
    let onSend: () -> Void
    let onPause: () -> Void
    let onResume: () -> Void

    var body: some View {
        ZStack(alignment: .bottom) {
            // 磨砂胶囊底条：68pt 高，34pt 全圆角
            HStack {
                switch phase {
                case .idle:
                    if acceptsText {
                        NightIconButton(
                            icon: FluentIcons.keyboard,
                            accessibilityLabel: "打字输入",
                            size: NightDockSpec.dockActionSize,
                            iconSize: 22,
                            tintOverride: Palette.text2,
                            action: onOpenTyping
                        )
                    } else {
                        Spacer().frame(width: NightDockSpec.dockActionSize)
                    }
                    Spacer()
                    ZStack(alignment: .topTrailing) {
                        NightIconButton(
                            icon: FluentIcons.layer,
                            accessibilityLabel: "语块与生词",
                            size: NightDockSpec.dockActionSize,
                            iconSize: 22,
                            tintOverride: Palette.text2,
                            action: onVocabClick
                        )
                        if vocabToday > 0 {
                            NightBadge(count: vocabToday)
                                .offset(x: 2, y: -2)
                        }
                    }

                case .locked:
                    HStack(spacing: 8) {
                        NightIconButton(
                            icon: FluentIcons.dismiss,
                            accessibilityLabel: "作废录音",
                            kind: .danger,
                            size: NightDockSpec.dockActionSize,
                            iconSize: 22,
                            action: onCancel
                        )
                        NightIconButton(
                            icon: FluentIcons.edit,
                            accessibilityLabel: "转文字",
                            size: NightDockSpec.dockActionSize,
                            iconSize: 20,
                            tintOverride: Palette.lavender,
                            fillOverride: Palette.lavenderTint,
                            action: onToText
                        )
                    }
                    Spacer()
                    NightIconButton(
                        icon: FluentIcons.pause,
                        accessibilityLabel: "暂停收音",
                        size: NightDockSpec.dockActionSize,
                        iconSize: 20,
                        tintOverride: Palette.text1,
                        fillOverride: Palette.s3,
                        action: onPause
                    )

                case .paused:
                    HStack(spacing: 8) {
                        NightIconButton(
                            icon: FluentIcons.delete,
                            accessibilityLabel: "删除录音",
                            kind: .danger,
                            size: NightDockSpec.dockActionSize,
                            iconSize: 20,
                            action: onCancel
                        )
                        NightIconButton(
                            icon: FluentIcons.edit,
                            accessibilityLabel: "转文字",
                            size: NightDockSpec.dockActionSize,
                            iconSize: 20,
                            tintOverride: Palette.lavender,
                            fillOverride: Palette.lavenderTint,
                            action: onToText
                        )
                    }
                    Spacer()
                    NightIconButton(
                        icon: FluentIcons.mic,
                        accessibilityLabel: "继续收音",
                        size: NightDockSpec.dockActionSize,
                        iconSize: 20,
                        tintOverride: Palette.lime,
                        fillOverride: Palette.lime.opacity(0.16),
                        action: onResume
                    )

                case .holding, .cancelling:
                    EmptyView()
                }
            }
            .padding(.horizontal, 14)
            .frame(maxWidth: .infinity)
            .frame(height: NightDockSpec.barHeight)
            .background(
                RoundedRectangle(cornerRadius: NightDockSpec.barRadius, style: .continuous)
                    .fill(Palette.dockFill)
            )
            .overlay(
                RoundedRectangle(cornerRadius: NightDockSpec.barRadius, style: .continuous)
                    .strokeBorder(Palette.strokeSubtle, lineWidth: 1)
            )

            // 中心悬浮圆钮（零外圈装饰描边环）
            VStack {
                switch phase {
                case .idle:
                    NightOrb(
                        icon: FluentIcons.mic,
                        size: NightDockSpec.orbIdleSize,
                        iconSize: 32,
                        fill: Palette.lime,
                        glowAlpha: 0.55,
                        glowRadius: 23
                    )

                case .locked:
                    SendRingOrb(
                        progress: VoiceGesture.handsFreeProgress(elapsedMs: elapsedMs),
                        inWarning: VoiceGesture.inLastWarning(elapsedMs: elapsedMs),
                        onTap: onSend
                    )
                    .offset(y: -8)

                case .paused:
                    NightOrb(
                        icon: FluentIcons.up,
                        size: NightDockSpec.orbIdleSize,
                        iconSize: 32,
                        fill: Palette.lime,
                        glowAlpha: 0.55,
                        glowRadius: 23,
                        accessibilityLabel: "发送录音",
                        onTap: onSend
                    )

                case .holding, .cancelling:
                    EmptyView()
                }
                Spacer(minLength: 0)
            }
        }
        .frame(maxWidth: 360)
        .frame(height: NightDockSpec.dockHeight)
    }
}

// MARK: - B3 按住说底部舞台

private struct HoldRecordingFooter: View {
    let outsideOrb: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var expanded = false

    var body: some View {
        let orbSize: CGFloat = expanded ? NightDockSpec.orbHoldSize : NightDockSpec.orbIdleSize

        VStack(spacing: 14) {
            NightPill(
                label: outsideOrb ? "松手取消" : "滑出取消",
                fill: outsideOrb ? Palette.dangerTint : Palette.s2,
                contentColor: outsideOrb ? Palette.danger : Palette.text3,
                height: 30,
                icon: FluentIcons.dismiss,
                iconSize: 14,
                fontSize: 12,
                fontWeight: 600
            )
            .opacity(expanded ? 1.0 : 0.0)
            .offset(y: expanded ? 0 : 8)
            .animation(VocaMotion.resolve(.easeOut(duration: 0.12), reducedMotion: reduceMotion), value: outsideOrb)

            ZStack {
                NightOrb(
                    icon: FluentIcons.mic,
                    size: orbSize,
                    iconSize: expanded ? 40 : 32,
                    fill: outsideOrb ? Palette.danger : Palette.lime,
                    glowAlpha: expanded ? 0.70 : 0.55,
                    glowRadius: expanded ? 34 : 23
                )
                .animation(VocaMotion.resolve(.easeOut(duration: 0.12), reducedMotion: reduceMotion), value: outsideOrb)
            }
            .frame(width: 120, height: 120)
        }
        .frame(maxWidth: .infinity)
        .padding(.bottom, NightDockSpec.bottomPadding)
        .onAppear {
            VocaMotion.withMotion(VocaMotion.popup, reducedMotion: reduceMotion) {
                expanded = true
            }
        }
    }
}

// MARK: - 免手持 5 分钟进度环发送圆钮

private struct SendRingOrb: View {
    let progress: CGFloat
    let inWarning: Bool
    let onTap: () -> Void

    var body: some View {
        let arcColor = inWarning ? Palette.amber : Palette.lime
        let trimmed = max(0.006, min(1.0, progress))

        ZStack {
            Circle()
                .stroke(Palette.text1.opacity(0.10), lineWidth: 3)
                .padding(1.5)

            Circle()
                .trim(from: 0, to: trimmed)
                .stroke(arcColor, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                .rotationEffect(.degrees(-90))
                .padding(1.5)
                .animation(.easeOut(duration: 0.22), value: inWarning)

            NightOrb(
                icon: FluentIcons.up,
                size: NightDockSpec.orbIdleSize,
                iconSize: 32,
                fill: Palette.lime,
                glowAlpha: 0.55,
                glowRadius: 23,
                accessibilityLabel: "发送录音",
                onTap: onTap
            )
        }
        .frame(width: NightDockSpec.sendRingSize, height: NightDockSpec.sendRingSize)
    }
}

// MARK: - B3/B4 收音计（RecMeter）

private struct RecMeter: View {
    let stateLabel: String
    let elapsedMs: Int64
    let levels: [Float]

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var dotHigh = true

    var body: some View {
        let bars = resampleWave(levels, count: NightDockSpec.recMeterBars)
        let dotAlpha = (dotHigh || reduceMotion) ? 1.0 : 0.45

        VStack(spacing: 16) {
            HStack(spacing: 8) {
                Circle()
                    .fill(Palette.danger.opacity(dotAlpha))
                    .frame(width: 8, height: 8)
                    .nightGlow(color: Palette.danger, alpha: 0.80 * dotAlpha, radius: 8)
                Text(stateLabel)
                    .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                    .foregroundStyle(Palette.text2)
            }

            Text(formatClockShort(elapsedMs))
                .vocaStyle(VocaType.nightTimer)
                .lineLimit(1)

            NightWaveBars(
                levels: bars,
                activeColor: Palette.lime,
                inactiveColor: Palette.text4,
                progressRatio: 1.0,
                barWidth: 4,
                barGap: 4
            )
            .frame(maxWidth: 312)
            .frame(height: 64)
        }
        .padding(.horizontal, 20)
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.easeInOut(duration: 0.65).repeatForever(autoreverses: true)) {
                dotHigh = false
            }
        }
    }
}

// MARK: - B5 暂停试听可拖动时间轴胶囊

private struct PausedTimeline: View {
    let preview: VoicePreview?
    let levels: [Float]
    let elapsedMs: Int64
    let onToggle: () -> Void
    let onSeek: ((Double) -> Void)?

    var body: some View {
        let previewBars: [Float]? = preview.flatMap { p in
            p.waveform.isEmpty ? nil : resampleWave(decodeWaveAmplitudes(p.waveform), count: NightDockSpec.timelineBars)
        }
        let bars = previewBars ?? resampleWave(levels, count: NightDockSpec.timelineBars)
        let progress = max(0.0, min(1.0, preview?.progress ?? 0.0))
        let totalMs = (preview?.durationMs ?? 0) > 0 ? (preview?.durationMs ?? elapsedMs) : elapsedMs
        let playedMs = Int64(Double(totalMs) * progress)

        HStack(spacing: 10) {
            NightIconButton(
                icon: (preview?.playing == true) ? FluentIcons.pause : FluentIcons.play,
                accessibilityLabel: (preview?.playing == true) ? "暂停试听" : "试听录音",
                kind: .solid,
                size: 36,
                iconSize: 18,
                action: onToggle
            )

            GeometryReader { geo in
                NightWaveBars(
                    levels: bars,
                    activeColor: Palette.lime,
                    inactiveColor: Palette.text4,
                    progressRatio: progress,
                    barWidth: 3,
                    barGap: 2
                )
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { value in
                            guard let onSeek, geo.size.width > 0 else { return }
                            let ratio = max(0.0, min(1.0, Double(value.location.x / geo.size.width)))
                            onSeek(ratio)
                        }
                )
            }
            .frame(height: 26)
            .claimDrawerHorizontalScroll()

            Text("\(formatClockShort(playedMs)) / \(formatClockShort(totalMs))")
                .font(Font(VocaFonts.mono(size: 12, weight: 500, tabularNumbers: true)))
                .foregroundStyle(Palette.text2)
                .lineLimit(1)
        }
        .padding(.leading, 6)
        .padding(.trailing, 14)
        .frame(maxWidth: 320)
        .frame(height: 48)
        .background(Capsule().fill(Palette.s2))
        .overlay(Capsule().strokeBorder(Palette.strokeSoft, lineWidth: 1))
    }
}

// MARK: - C3 打字输入条

private struct TypingComposeBar: View {
    @Binding var text: String
    var focused: FocusState<Bool>.Binding
    let onClose: () -> Void
    let onSend: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 28, style: .continuous)
        let canSend = !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty

        HStack(spacing: 8) {
            NightIconButton(
                icon: FluentIcons.mic,
                accessibilityLabel: "切回语音",
                size: 38,
                iconSize: 20,
                tintOverride: Palette.text3,
                action: onClose
            )

            ZStack(alignment: .leading) {
                if text.isEmpty {
                    Text("输入想说的话…")
                        .vocaStyle(VocaType.nightChat.withColor(Palette.text4))
                        .lineLimit(1)
                        .allowsHitTesting(false)
                }
                TextField("", text: $text, axis: .vertical)
                    .font(VocaType.nightChat.font)
                    .foregroundStyle(Palette.text1)
                    .tint(Palette.lime)
                    .lineLimit(1...4)
                    .submitLabel(.send)
                    .focused(focused)
                    .onSubmit(onSend)
            }
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity)

            NightOrb(
                icon: FluentIcons.up,
                size: 50,
                iconSize: 22,
                fill: Palette.lime,
                glowAlpha: 0.40,
                glowRadius: 18,
                enabled: canSend,
                accessibilityLabel: "发送",
                onTap: onSend
            )
        }
        .padding(.leading, 10)
        .padding(.trailing, 6)
        .padding(.vertical, 6)
        .background(shape.fill(Palette.s1))
        .overlay(shape.strokeBorder(Palette.lime.opacity(0.50), lineWidth: 1))
    }
}

// MARK: - B6 转文字草稿卡

private struct VoiceDraftCard: View {
    let draft: VoiceDraftState
    let isPreviewPlaying: Bool
    let onUpdate: (String) -> Void
    let onPlay: () -> Void
    let onDiscard: () -> Void
    let onRerecord: () -> Void
    let onSend: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 28, style: .continuous)
        let canSend = !draft.transcribing && !draft.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty

        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 8) {
                NightPill(
                    label: "转文字",
                    fill: Palette.lavender.opacity(0.16),
                    contentColor: Palette.lavender,
                    height: 26,
                    icon: FluentIcons.edit,
                    iconSize: 13,
                    fontSize: 12,
                    fontWeight: 600
                )
                Text(formatClockShort(draft.durationMs))
                    .vocaStyle(VocaType.mono.withColor(Palette.text3))
                Spacer()
                NightIconButton(
                    icon: isPreviewPlaying ? FluentIcons.pause : FluentIcons.play,
                    accessibilityLabel: isPreviewPlaying ? "暂停试听" : "试听录音",
                    size: 32,
                    iconSize: 16,
                    tintOverride: isPreviewPlaying ? Palette.lime : Palette.text2,
                    fillOverride: isPreviewPlaying ? Palette.limeTint : Palette.s3,
                    enabled: draft.durationMs > 0,
                    action: onPlay
                )
            }

            if draft.transcribing {
                DraftTranscribingSkeleton()
            } else {
                ZStack(alignment: .topLeading) {
                    if draft.text.isEmpty {
                        Text("轻触编辑转写文字…")
                            .vocaStyle(VocaType.nightChat.copy(size: 17, lineHeight: 26, color: Palette.text4))
                            .padding(.top, 8)
                            .padding(.leading, 4)
                            .allowsHitTesting(false)
                    }
                    TextEditor(
                        text: Binding(
                            get: { draft.text },
                            set: { onUpdate($0) }
                        )
                    )
                    .font(Font(VocaFonts.inter(size: 17, weight: 400, opsz: 16)))
                    .foregroundStyle(Palette.text1)
                    .tint(Palette.lime)
                    .scrollContentBackground(.hidden)
                    .frame(minHeight: 72, maxHeight: 160)
                }
            }

            HStack(spacing: 10) {
                NightIconButton(
                    icon: FluentIcons.delete,
                    accessibilityLabel: "丢弃草稿",
                    kind: .danger,
                    size: 44,
                    iconSize: 20,
                    action: onDiscard
                )
                NightIconButton(
                    icon: FluentIcons.mic,
                    accessibilityLabel: "重新录音",
                    size: 44,
                    iconSize: 20,
                    tintOverride: Palette.text2,
                    fillOverride: Palette.s3,
                    action: onRerecord
                )
                Spacer()
                NightOrb(
                    icon: FluentIcons.up,
                    size: 56,
                    iconSize: 24,
                    fill: Palette.lime,
                    glowAlpha: 0.48,
                    glowRadius: 22,
                    enabled: canSend,
                    accessibilityLabel: "发送草稿",
                    onTap: onSend
                )
            }
        }
        .padding(18)
        .frame(maxWidth: 360)
        .background(shape.fill(Palette.s1))
        .overlay(shape.strokeBorder(Palette.lavender.opacity(0.50), lineWidth: 1))
        .nightGlow(color: Palette.violet, alpha: 0.30, radius: 28)
    }
}

private struct DraftTranscribingSkeleton: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulseHigh = false

    var body: some View {
        let p = (pulseHigh || reduceMotion) ? 1.0 : 0.40
        VStack(alignment: .leading, spacing: 10) {
            Capsule()
                .fill(Palette.lavender.opacity(0.24 * p))
                .frame(maxWidth: .infinity)
                .frame(height: 14)
                .padding(.trailing, 24)
            Capsule()
                .fill(Palette.lavender.opacity(0.18 * p))
                .frame(maxWidth: .infinity)
                .frame(height: 14)
                .padding(.trailing, 72)
            Capsule()
                .fill(Palette.lavender.opacity(0.14 * p))
                .frame(maxWidth: .infinity)
                .frame(height: 14)
                .padding(.trailing, 150)
        }
        .padding(.vertical, 8)
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.easeInOut(duration: 0.80).repeatForever(autoreverses: true)) {
                pulseHigh = true
            }
        }
    }
}

// MARK: - 波形解码与重采样

private func decodeWaveAmplitudes(_ waveform: [UInt8]) -> [Float] {
    let count = 100
    var values = Array(repeating: Float(0), count: count)
    var bit = 0
    for index in 0..<count {
        var value = 0
        for _ in 0..<5 {
            let byteIndex = bit / 8
            if byteIndex >= waveform.count { return values }
            let byte = Int(waveform[byteIndex])
            value = (value << 1) | ((byte >> (7 - bit % 8)) & 1)
            bit += 1
        }
        values[index] = Float(value) / 31.0
    }
    return values
}

private func resampleWave(_ values: [Float], count: Int) -> [Float] {
    guard count > 0 else { return [] }
    guard !values.isEmpty else { return Array(repeating: 0.10, count: count) }
    if values.count == count { return values }
    var out = Array(repeating: Float(0), count: count)
    let step = Float(values.count - 1) / Float(max(1, count - 1))
    let last = values.count - 1
    for i in 0..<count {
        let at = Float(i) * step
        let lo = max(0, min(last, Int(at)))
        let hi = min(last, lo + 1)
        let weight = at - Float(lo)
        out[i] = values[lo] * (1.0 - weight) + values[hi] * weight
    }
    return out
}
