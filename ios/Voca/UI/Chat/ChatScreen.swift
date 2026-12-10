import SwiftUI

private let ChatListBottomPadding: CGFloat = NightDockSpec.totalBottomClearance + 12
private let ChatStatusPillBottomPadding: CGFloat = NightDockSpec.dockHeight + NightDockSpec.bottomPadding + 18

/// 主对话页的全部交互回调：收拢顶栏导航、语音采集、文本发送、玩法切换、草稿编辑与气泡操作。
public struct ChatActions {
    public let onRecordPressStart: () -> Bool
    public let onRecordArmed: (Bool) -> Void
    public let onRecordPressEnd: (_ cancelled: Bool) -> Void
    public let onRecordHold: (_ held: Bool) -> Void
    public let onPreviewToggle: () -> Void
    public let onPreviewSeek: ((Double) -> Void)?
    public let onSendText: (String) -> Void
    public let onStopResponding: () -> Void
    public let onPlayTurn: (_ turnId: String) -> Void
    public let onReviewClick: (Turn) -> Void
    public let onRetryReply: (_ userTurnId: String) -> Void
    public let onRetryAnalysis: (_ turnId: String) -> Void
    public let onSaveTurn: (_ turnId: String, _ saved: Bool) -> Void
    public let onDeleteTurn: (_ turnId: String) -> Void
    public let onTranslateTurn: (_ turnId: String) -> Void
    public let onCopyTurn: (_ turnId: String) -> Void
    public let onVocabClick: () -> Void
    public let onNewSession: () -> Void
    public let onOpenDrawer: () -> Void
    public let onOpenProfile: () -> Void
    public let onOpenModeSheet: () -> Void
    public let onSelectStageMode: (PracticeMode) -> Void
    public let onStartStageMode: (PracticeMode) -> Void
    public let onTranscribeToDraft: () -> Void
    public let onUpdateVoiceDraft: (String) -> Void
    public let onSendVoiceDraft: () -> Void
    public let onDiscardVoiceDraft: () -> Void
    public let onPlayVoiceDraft: () -> Void
    public let onShadowRewrite: (Turn, String) -> Void
    public let onQuickSaveChunk: (_ word: String, _ example: String) -> Void

    public init(
        onRecordPressStart: @escaping () -> Bool,
        onRecordArmed: @escaping (Bool) -> Void = { _ in },
        onRecordPressEnd: @escaping (_ cancelled: Bool) -> Void,
        onRecordHold: @escaping (_ held: Bool) -> Void = { _ in },
        onPreviewToggle: @escaping () -> Void = {},
        onPreviewSeek: ((Double) -> Void)? = nil,
        onSendText: @escaping (String) -> Void,
        onStopResponding: @escaping () -> Void,
        onPlayTurn: @escaping (_ turnId: String) -> Void,
        onReviewClick: @escaping (Turn) -> Void,
        onRetryReply: @escaping (_ userTurnId: String) -> Void,
        onRetryAnalysis: @escaping (_ turnId: String) -> Void,
        onSaveTurn: @escaping (_ turnId: String, _ saved: Bool) -> Void,
        onDeleteTurn: @escaping (_ turnId: String) -> Void,
        onTranslateTurn: @escaping (_ turnId: String) -> Void,
        onCopyTurn: @escaping (_ turnId: String) -> Void,
        onVocabClick: @escaping () -> Void,
        onNewSession: @escaping () -> Void,
        onOpenDrawer: @escaping () -> Void,
        onOpenProfile: @escaping () -> Void = {},
        onOpenModeSheet: (() -> Void)? = nil,
        onSelectStageMode: @escaping (PracticeMode) -> Void = { _ in },
        onStartStageMode: @escaping (PracticeMode) -> Void = { _ in },
        onTranscribeToDraft: @escaping () -> Void = {},
        onUpdateVoiceDraft: @escaping (String) -> Void = { _ in },
        onSendVoiceDraft: @escaping () -> Void = {},
        onDiscardVoiceDraft: @escaping () -> Void = {},
        onPlayVoiceDraft: @escaping () -> Void = {},
        onShadowRewrite: @escaping (Turn, String) -> Void = { _, _ in },
        onQuickSaveChunk: @escaping (_ word: String, _ example: String) -> Void = { _, _ in }
    ) {
        self.onRecordPressStart = onRecordPressStart
        self.onRecordArmed = onRecordArmed
        self.onRecordPressEnd = onRecordPressEnd
        self.onRecordHold = onRecordHold
        self.onPreviewToggle = onPreviewToggle
        self.onPreviewSeek = onPreviewSeek
        self.onSendText = onSendText
        self.onStopResponding = onStopResponding
        self.onPlayTurn = onPlayTurn
        self.onReviewClick = onReviewClick
        self.onRetryReply = onRetryReply
        self.onRetryAnalysis = onRetryAnalysis
        self.onSaveTurn = onSaveTurn
        self.onDeleteTurn = onDeleteTurn
        self.onTranslateTurn = onTranslateTurn
        self.onCopyTurn = onCopyTurn
        self.onVocabClick = onVocabClick
        self.onNewSession = onNewSession
        self.onOpenDrawer = onOpenDrawer
        self.onOpenProfile = onOpenProfile
        self.onOpenModeSheet = onOpenModeSheet ?? onNewSession
        self.onSelectStageMode = onSelectStageMode
        self.onStartStageMode = onStartStageMode
        self.onTranscribeToDraft = onTranscribeToDraft
        self.onUpdateVoiceDraft = onUpdateVoiceDraft
        self.onSendVoiceDraft = onSendVoiceDraft
        self.onDiscardVoiceDraft = onDiscardVoiceDraft
        self.onPlayVoiceDraft = onPlayVoiceDraft
        self.onShadowRewrite = onShadowRewrite
        self.onQuickSaveChunk = onQuickSaveChunk
    }
}

/// 流式字幕与当前音频播报句柄的打包投影。
public struct ChatPlayback {
    public let streamingText: String
    public let snapshot: () -> PlaybackSnapshot
    public let sessionId: Int64
    public let playingTurnId: String?

    public init(
        streamingText: String = "",
        snapshot: @escaping () -> PlaybackSnapshot = { PlaybackSnapshot() },
        sessionId: Int64 = 0,
        playingTurnId: String? = nil
    ) {
        self.streamingText = streamingText
        self.snapshot = snapshot
        self.sessionId = sessionId
        self.playingTurnId = playingTurnId
    }
}

/// 主对话舞台：空舞台展示夜光主标 + 统计芯片 + 6 种玩法横滑卡；对话中呈现气泡流、状态胶囊与悬浮语音坞。
public struct ChatScreen: View {
    public let state: ChatUiState
    public let playback: ChatPlayback
    public let actions: ChatActions
    public let vocabToday: Int
    public let elapsedMs: Int64
    public let levels: [Float]
    public let levelFrame: Int64
    public let preview: VoicePreview?
    public let streakDays: Int
    public let todayMinutes: Int
    public let vocabDue: Int
    public let expandedTranslations: Set<String>
    public let loadingTranslations: Set<String>
    public let hint: String?
    public let roundOverride: Int?
    public let recordingOverride: Bool?
    public let recordingHeld: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var userScrolledAway: Bool = false

    public init(
        state: ChatUiState,
        playback: ChatPlayback,
        actions: ChatActions,
        vocabToday: Int = 0,
        elapsedMs: Int64 = 0,
        levels: [Float] = [],
        levelFrame: Int64 = 0,
        preview: VoicePreview? = nil,
        streakDays: Int = 0,
        todayMinutes: Int = 0,
        vocabDue: Int = 0,
        expandedTranslations: Set<String> = [],
        loadingTranslations: Set<String> = [],
        hint: String? = nil,
        round: Int? = nil,
        recording: Bool? = nil,
        recordingHeld: Bool = false
    ) {
        self.state = state
        self.playback = playback
        self.actions = actions
        self.vocabToday = vocabToday
        self.elapsedMs = elapsedMs
        self.levels = levels
        self.levelFrame = levelFrame
        self.preview = preview
        self.streakDays = streakDays
        self.todayMinutes = todayMinutes
        self.vocabDue = vocabDue
        self.expandedTranslations = expandedTranslations
        self.loadingTranslations = loadingTranslations
        self.hint = hint
        self.roundOverride = round
        self.recordingOverride = recording
        self.recordingHeld = recordingHeld
    }

    private var isRecording: Bool {
        recordingOverride ?? (state.phase == .recording)
    }

    private var shownTurns: [Turn] {
        state.turns.filter {
            !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || $0.id == state.streamingTurnId
        }
    }

    private var isEmptyStage: Bool {
        shownTurns.isEmpty && state.phase != .transcribing && state.phase != .thinking
    }

    private var showPhasePill: Bool {
        state.phase == .transcribing || state.phase == .thinking || state.phase == .speaking
    }

    private var roundCount: Int {
        if let roundOverride { return max(1, roundOverride) }
        return max(1, state.turns.filter { $0.speaker == .user }.count)
    }

    private var retryTargets: [String: String] {
        var map: [String: String] = [:]
        for turn in state.turns where turn.speaker == .echo {
            if let target = retryTargetOf(turns: state.turns, echoTurnId: turn.id) {
                map[turn.id] = target
            }
        }
        return map
    }

    private var echoChunks: [String: [String]] {
        var map: [String: [String]] = [:]
        for index in state.turns.indices {
            let turn = state.turns[index]
            guard turn.speaker == .echo else { continue }
            let own = turn.review?.chunks ?? []
            let fromUser: [String] = (own.isEmpty && index > 0 && state.turns[index - 1].speaker == .user)
                ? (state.turns[index - 1].review?.chunks ?? [])
                : []
            let combined = (own.isEmpty ? fromUser : own)
                .filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
            let top = Array(combined.prefix(2))
            if !top.isEmpty {
                map[turn.id] = top
            }
        }
        return map
    }

    public var body: some View {
        NightAmbientCanvas {
            VStack(spacing: 0) {
                if isEmptyStage {
                    NightTopBar(
                        kind: .home,
                        onLeadingClick: actions.onOpenDrawer,
                        onTrailingClick: actions.onOpenProfile
                    )
                } else {
                    let displayTitle = state.sessionName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        ? state.practiceMode.label
                        : state.sessionName
                    NightTopBar(
                        kind: .chat,
                        title: displayTitle,
                        subtitle: "\(state.practiceMode.label) · 第 \(roundCount) 回合",
                        onLeadingClick: actions.onOpenDrawer,
                        onTitleClick: actions.onOpenDrawer,
                        onTrailingClick: actions.onOpenModeSheet
                    )
                }

                ZStack(alignment: .bottom) {
                    if isEmptyStage {
                        EmptyStageContent(
                            selectedMode: state.practiceMode,
                            streakDays: streakDays,
                            todayMinutes: todayMinutes,
                            vocabDue: vocabDue,
                            onOpenProfile: actions.onOpenProfile,
                            onOpenVocab: actions.onVocabClick,
                            onSelectMode: { mode in
                                actions.onSelectStageMode(mode)
                            }
                        )

                        if !isRecording && state.voiceDraft == nil {
                            NightPill(
                                label: "按住说话 · 点一下长说",
                                fill: Palette.s2,
                                contentColor: Palette.text2,
                                height: 30,
                                fontSize: 12,
                                fontWeight: 500
                            )
                            .padding(.bottom, ChatStatusPillBottomPadding)
                        }
                    } else {
                        chatStreamView
                    }

                    if showPhasePill && !isRecording && state.voiceDraft == nil {
                        NightStatusPill(phase: state.phase, onStop: actions.onStopResponding)
                            .padding(.bottom, ChatStatusPillBottomPadding)
                            .transition(.move(edge: .bottom).combined(with: .opacity))
                    }

                    VoiceInputBar(
                        elapsedMs: elapsedMs,
                        levels: levels,
                        levelFrame: levelFrame,
                        recording: isRecording,
                        recordingHeld: recordingHeld,
                        acceptsText: true,
                        preview: preview,
                        vocabToday: vocabToday,
                        voiceDraft: state.voiceDraft,
                        onVocabClick: actions.onVocabClick,
                        onTranscribeToDraft: actions.onTranscribeToDraft,
                        onUpdateVoiceDraft: actions.onUpdateVoiceDraft,
                        onSendVoiceDraft: actions.onSendVoiceDraft,
                        onDiscardVoiceDraft: actions.onDiscardVoiceDraft,
                        onPlayVoiceDraft: actions.onPlayVoiceDraft,
                        onPressStart: actions.onRecordPressStart,
                        onArmed: actions.onRecordArmed,
                        onPressEnd: actions.onRecordPressEnd,
                        onHold: actions.onRecordHold,
                        onPreviewToggle: actions.onPreviewToggle,
                        onPreviewSeek: actions.onPreviewSeek,
                        onSendText: actions.onSendText
                    )
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .animation(VocaMotion.resolve(VocaMotion.toast, reducedMotion: reduceMotion), value: showPhasePill)
            }
        }
    }

    private var chatStreamView: some View {
        let lastTurnId = shownTurns.last?.id ?? ""
        let streamTrigger = "\(state.phase.rawValue)-\(playback.streamingText.count / 24)"
        let bottomInset = showPhasePill ? (ChatListBottomPadding + 54) : ChatListBottomPadding

        return ScrollViewReader { proxy in
            ScrollView(showsIndicators: false) {
                LazyVStack(spacing: Spacing.bubble) {
                    ForEach(shownTurns) { turn in
                        switch turn.speaker {
                        case .echo:
                            let isStreaming = (turn.id == state.streamingTurnId)
                            let isPlaying = (turn.id == playback.playingTurnId)
                            let retryTarget = retryTargets[turn.id]
                            let liveStreamingText = playback.streamingText.isEmpty ? state.streamingText : playback.streamingText

                            EchoTurnRow(
                                turn: turn,
                                streaming: isStreaming,
                                isPlaying: isPlaying,
                                streamingText: isStreaming ? liveStreamingText : "",
                                playbackSnapshot: (isStreaming || isPlaying) ? playback.snapshot : nil,
                                playbackSessionId: (isStreaming || isPlaying) ? playback.sessionId : 0,
                                translation: turn.translation,
                                expanded: expandedTranslations.contains(turn.id),
                                translating: loadingTranslations.contains(turn.id),
                                retryable: retryTarget != nil,
                                chunks: echoChunks[turn.id] ?? [],
                                onPlay: { actions.onPlayTurn(turn.id) },
                                onTranslate: { actions.onTranslateTurn(turn.id) },
                                onSave: { actions.onSaveTurn(turn.id, !turn.saved) },
                                onCopy: { actions.onCopyTurn(turn.id) },
                                onRetry: { if let target = retryTarget { actions.onRetryAnalysis(target) } },
                                onDelete: { actions.onDeleteTurn(turn.id) },
                                onQuickSaveChunk: { chunk in actions.onQuickSaveChunk(chunk, turn.text) }
                            )

                        case .user:
                            UserTurnBubble(
                                turn: turn,
                                replyFailed: state.failedReplyTurnId == turn.id,
                                onOpenReview: { actions.onReviewClick(turn) },
                                onRetryAnalysis: { actions.onRetryAnalysis(turn.id) },
                                onRetryReply: { actions.onRetryReply(turn.id) },
                                onShadowRewrite: { rewrite in actions.onShadowRewrite(turn, rewrite) }
                            )
                        }
                    }

                    if let hint, !hint.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        HintCard(text: hint)
                    }

                    if state.phase == .transcribing {
                        YouPendingBubble()
                            .id("you-pending")
                    }

                    if state.phase == .thinking && state.streamingTurnId == nil {
                        CoachTypingBubble()
                            .id("coach-typing")
                    }

                    Color.clear
                        .frame(height: bottomInset)
                        .id("chat-bottom-anchor")
                }
                .padding(.horizontal, Spacing.screen)
                .padding(.top, Spacing.bubble)
            }
            .defaultScrollAnchor(.bottom)
            .onScrollGeometryChange(for: Bool.self) { geo in
                let distanceFromBottom = max(0, geo.contentSize.height - geo.visibleRect.maxY)
                return distanceFromBottom > 120
            } action: { _, away in
                userScrolledAway = away
            }
            .onChange(of: lastTurnId) { _, _ in
                userScrolledAway = false
                VocaMotion.withMotion(.easeOut(duration: 0.22), reducedMotion: reduceMotion) {
                    proxy.scrollTo("chat-bottom-anchor", anchor: .bottom)
                }
            }
            .onChange(of: streamTrigger) { _, _ in
                guard !userScrolledAway else { return }
                VocaMotion.withMotion(.easeOut(duration: 0.22), reducedMotion: reduceMotion) {
                    proxy.scrollTo("chat-bottom-anchor", anchor: .bottom)
                }
            }
        }
    }
}

// MARK: - 陪练单轮行

private struct EchoTurnRow: View {
    let turn: Turn
    let streaming: Bool
    let isPlaying: Bool
    let streamingText: String
    let playbackSnapshot: (() -> PlaybackSnapshot)?
    let playbackSessionId: Int64
    let translation: String?
    let expanded: Bool
    let translating: Bool
    let retryable: Bool
    let chunks: [String]
    let onPlay: () -> Void
    let onTranslate: () -> Void
    let onSave: () -> Void
    let onCopy: () -> Void
    let onRetry: () -> Void
    let onDelete: () -> Void
    let onQuickSaveChunk: (String) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            EchoTurnBubble(
                turn: turn,
                translation: translation,
                expanded: expanded,
                streaming: streaming,
                isPlaying: isPlaying,
                streamingText: streamingText,
                playbackSnapshot: playbackSnapshot,
                playbackSessionId: playbackSessionId
            )

            if !streaming {
                Spacer().frame(height: MessageActionsSpec.bubbleGap)
                MessageActionBar(
                    actions: messageActions(
                        MessageActionsState(
                            text: turn.text,
                            saved: turn.saved,
                            expanded: expanded,
                            translating: translating,
                            retryable: retryable
                        )
                    ),
                    reading: isPlaying,
                    saved: turn.saved,
                    chunks: chunks,
                    onPick: { command in
                        switch command {
                        case .speak: onPlay()
                        case .translate: onTranslate()
                        case .save: onSave()
                        case .copy: onCopy()
                        case .retry: onRetry()
                        case .delete: onDelete()
                        }
                    },
                    onQuickSaveChunk: onQuickSaveChunk
                )
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

// MARK: - B1 空舞台

private struct EmptyStageContent: View {
    let selectedMode: PracticeMode
    let streakDays: Int
    let todayMinutes: Int
    let vocabDue: Int
    let onOpenProfile: () -> Void
    let onOpenVocab: () -> Void
    let onSelectMode: (PracticeMode) -> Void

    var body: some View {
        ScrollView(showsIndicators: false) {
            VStack(alignment: .leading, spacing: 0) {
                VStack(alignment: .leading, spacing: 0) {
                    HStack(alignment: .bottom, spacing: 6) {
                        Text("Voca")
                            .vocaStyle(VocaType.nightDisplay)
                            .lineLimit(1)
                        Circle()
                            .fill(Palette.lime)
                            .frame(width: 14, height: 14)
                            .nightGlow(color: Palette.lime, alpha: 0.80, radius: 14)
                            .padding(.bottom, 14)
                    }

                    Spacer().frame(height: 6)

                    Text("Speak freely.")
                        .vocaStyle(VocaType.heroTagline)
                        .lineLimit(1)

                    Spacer().frame(height: 28)

                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            NightStatChip(
                                label: "\(streakDays) 天",
                                icon: FluentIcons.fire,
                                iconTint: Palette.amber,
                                onTap: onOpenProfile
                            )
                            NightStatChip(
                                label: "\(todayMinutes) 分钟",
                                icon: FluentIcons.timer,
                                iconTint: Palette.text2,
                                onTap: onOpenProfile
                            )
                            NightStatChip(
                                label: "待复习 \(vocabDue)",
                                icon: FluentIcons.flash,
                                iconTint: Palette.pink,
                                onTap: onOpenVocab
                            )
                        }
                    }
                    .claimDrawerHorizontalScroll()

                    Spacer().frame(height: 42)

                    Text("玩法")
                        .vocaStyle(VocaType.nightLabel.copy(size: 13, color: Palette.text3))
                }
                .padding(.horizontal, 24)

                Spacer().frame(height: 12)

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 12) {
                        ForEach(PracticeMode.allCases, id: \.wire) { mode in
                            let (icon, accent) = practiceModeVisual(mode)
                            let meta = (mode == .blindRecall && vocabDue > 0) ? "\(vocabDue) 条" : mode.meta
                            StageModeCard(
                                name: mode.label,
                                meta: meta,
                                icon: icon,
                                accent: accent,
                                selected: mode == selectedMode
                            ) {
                                Haptics.selection()
                                onSelectMode(mode)
                            }
                        }
                    }
                    .padding(.horizontal, 24)
                    .padding(.vertical, 12)
                }
                .claimDrawerHorizontalScroll()
            }
            .padding(.top, 28)
            .padding(.bottom, ChatStatusPillBottomPadding + 48)
        }
    }
}

private struct StageModeCard: View {
    let name: String
    let meta: String
    let icon: FluentIcon
    let accent: Color
    let selected: Bool
    let onTap: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 26, style: .continuous)

        Button(action: onTap) {
            VStack(alignment: .leading) {
                ZStack {
                    Circle().fill(selected ? Palette.bg : accent.opacity(0.16))
                    FluentIconView(icon, size: 22, tint: selected ? Palette.lime : accent)
                }
                .frame(width: 44, height: 44)

                Spacer()

                VStack(alignment: .leading, spacing: 2) {
                    Text(name)
                        .vocaStyle(
                            VocaType.nightHeading.copy(
                                size: 18,
                                lineHeight: 24,
                                color: selected ? Palette.bg : Palette.text1
                            )
                        )
                        .lineLimit(1)
                        .truncationMode(.tail)
                    Text(meta)
                        .font(Font(VocaFonts.inter(size: 13, weight: 400, opsz: 16)))
                        .foregroundStyle(selected ? Palette.bg.opacity(0.70) : Palette.text3)
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
            }
            .padding(16)
            .frame(width: 136, height: 168, alignment: .topLeading)
            .background(shape.fill(selected ? Palette.lime : Palette.s1))
            .overlay {
                if !selected {
                    shape.strokeBorder(Palette.strokeSubtle, lineWidth: 1)
                }
            }
            .clipShape(shape)
            .modifier(StageCardGlow(active: selected))
            .contentShape(shape)
        }
        .buttonStyle(StageModeCardPressStyle())
    }
}

private struct StageModeCardPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .offset(y: configuration.isPressed ? 2 : 0)
            .scaleEffect(configuration.isPressed ? 0.98 : 1.0)
            .animation(.easeOut(duration: 0.09), value: configuration.isPressed)
    }
}

private struct StageCardGlow: ViewModifier {
    let active: Bool

    func body(content: Content) -> some View {
        if active {
            content.nightGlow(color: Palette.lime, alpha: 0.32, radius: 22)
        } else {
            content
        }
    }
}
