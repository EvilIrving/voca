import SwiftUI
import UIKit

private struct ActiveShadow: Identifiable, Equatable {
    let id = UUID()
    let targetText: String
    let baseline: PronunciationReview?
}

private struct ActiveModeSheet: Identifiable, Equatable {
    let id = UUID()
    let initialMode: PracticeMode
}

private struct ActiveOnboarding: Identifiable, Equatable {
    let id = "first_run_onboarding"
}

/// 全应用根节点：严格对齐安卓版七层 Z 序（VocaRouteHost、玩法半屏、评测半屏、全屏跟读、首装引导、顶部轻提示与互斥弹窗）。
public struct VocaRoot: View {
    @ObservedObject private var vm: ChatViewModel
    @StateObject private var router = VocaRouter()
    @StateObject private var overlay = OverlayController()
    @State private var drawer = DrawerState()

    @Environment(\.scenePhase) private var scenePhase

    @State private var reviewTurnId: String?
    @State private var activeShadow: ActiveShadow?
    @State private var activeModeSheet: ActiveModeSheet?
    @State private var dismissedBanner: String?
    @State private var promptedOptionalVersion: Int = 0
    @State private var uploadingLog: Bool = false
    @State private var checkingUpdate: Bool = false

    public init(vm: ChatViewModel) {
        self.vm = vm
    }

    public var body: some View {
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let todayStartMs = startOfLocalDay(nowMs)
        let vocabToday = vm.vocab.filter { $0.lastSeenAt >= todayStartMs }.count
        let vocabDue = buildVocabPage(cards: vm.vocab, todayStart: todayStartMs, filter: .due).counts.due
        let streakDays = vm.checkIn.currentStreakDays(now: nowMs)
        let todayMinutes = vm.checkIn.todayMinutes(now: nowMs)
        let showFirstRunOnboarding = !vm.settings.onboardingCompleted

        let reviewTurn: Turn? = reviewTurnId.flatMap { id in
            vm.state.turns.first(where: { $0.id == id })
        }
        let reviewRoundNumber: Int = {
            guard let id = reviewTurnId else { return 0 }
            var count = 0
            for t in vm.state.turns {
                if t.speaker == .user && !t.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    count += 1
                }
                if t.id == id { return count }
            }
            return 0
        }()

        let drawerGesturesAllowed =
            router.stack.count == 1 &&
            !showFirstRunOnboarding &&
            vm.state.phase != .recording &&
            vm.state.voiceDraft == nil &&
            activeModeSheet == nil &&
            reviewTurn == nil &&
            activeShadow == nil &&
            overlay.activeModal == nil

        ZStack {
            // Layer 1: Stack-backed spring route host (Chat stays permanently mounted at root)
            VocaRouteHost(
                stack: router.stack,
                onInteractivePop: { router.pop() },
                rootContent: {
                    DrawerScaffold(
                        state: drawer,
                        gesturesEnabled: drawerGesturesAllowed,
                        drawer: {
                            SessionDrawer(
                                sessions: vm.sessions,
                                viewingId: vm.state.sessionId,
                                open: drawer.isOpen,
                                streakDays: streakDays,
                                overlay: overlay,
                                onNewSession: {
                                    drawer.close()
                                    activeModeSheet = ActiveModeSheet(initialMode: .free)
                                },
                                onPick: { sessionId in
                                    drawer.close()
                                    if let rec = vm.sessions.first(where: { $0.id == sessionId }) {
                                        vm.continueSession(rec)
                                    }
                                },
                                onSettings: {
                                    drawer.close()
                                    router.navigate(.settings)
                                },
                                onDelete: { id in
                                    vm.deleteSession(id: id)
                                },
                                onRename: { id, title in
                                    vm.renameSession(id: id, name: title)
                                },
                                onDeleteMany: { ids in
                                    vm.deleteSessions(ids: ids)
                                },
                                onOpenProfile: {
                                    drawer.close()
                                    router.navigate(.profile)
                                }
                            )
                        },
                        content: {
                            ZStack {
                                ChatScreen(
                                    state: vm.state,
                                    playback: ChatPlayback(
                                        streamingText: vm.state.streamingText,
                                        snapshot: { vm.playbackSnapshot() },
                                        sessionId: vm.playbackSessionId,
                                        playingTurnId: vm.playingTurnId
                                    ),
                                    actions: buildChatActions(),
                                    vocabToday: vocabToday,
                                    elapsedMs: vm.elapsedMs,
                                    levels: vm.levels,
                                    levelFrame: Int64(vm.levelFrame),
                                    preview: vm.voicePreview,
                                    streakDays: streakDays,
                                    todayMinutes: todayMinutes,
                                    vocabDue: vocabDue,
                                    expandedTranslations: vm.expandedTranslations,
                                    loadingTranslations: vm.loadingTranslations,
                                    recordingHeld: vm.isRecordingHeld
                                )

                                // Remote announcement banner (only shown in hosted mode)
                                if vm.settings.hosted.enabled {
                                    let banner = vm.remoteConfig.noticeBanner.trimmingCharacters(in: .whitespacesAndNewlines)
                                    if !banner.isEmpty && banner != dismissedBanner {
                                        VStack {
                                            NoticeBannerView(
                                                message: banner,
                                                onDismiss: { dismissedBanner = banner }
                                            )
                                            .padding(.top, 54)
                                            .padding(.horizontal, 20)
                                            Spacer()
                                        }
                                        .transition(.opacity.combined(with: .move(edge: .top)))
                                    }
                                }

                                // Zero credits alert bar (hosted ready + 0 credits)
                                if vm.settings.hosted.ready && vm.settings.hosted.credits <= 0 {
                                    VStack {
                                        Spacer()
                                        ZeroCreditsBarView(onTopup: { router.navigate(.topup) })
                                            .padding(.horizontal, 20)
                                            .padding(.bottom, 112)
                                    }
                                    .transition(.opacity.combined(with: .move(edge: .bottom)))
                                }
                            }
                        }
                    )
                },
                overlayContent: { route in
                    routeView(for: route, nowMs: nowMs)
                }
            )

            // Layer 2: New Session Mode Picker Sheet (C6)
            VocaBottomSheetOverlay(
                value: activeModeSheet,
                onDismiss: { activeModeSheet = nil }
            ) { sheet in
                NewSessionModeSheet(
                    vocab: vm.vocab,
                    initialMode: sheet.initialMode,
                    onDismiss: { activeModeSheet = nil },
                    onStart: { mode, targetChunks, scriptText in
                        activeModeSheet = nil
                        if mode == .blindRecall {
                            vm.startBlindTest(cards: targetChunks.isEmpty ? nil : targetChunks)
                            router.navigate(.blindTest)
                        } else {
                            vm.startNewSession(
                                mode: mode,
                                targetChunks: targetChunks,
                                scriptText: scriptText
                            )
                        }
                    }
                )
            }

            // Layer 3: Pronunciation & Grammar Review Sheet (D1/D2)
            VocaBottomSheetOverlay(
                value: reviewTurn,
                onDismiss: {
                    vm.cancelShadowPractice()
                    reviewTurnId = nil
                }
            ) { turn in
                ReviewSheet(
                    turn: turn,
                    roundNumber: max(1, reviewRoundNumber),
                    shadowState: vm.shadowState,
                    isReplaying: vm.playingTurnId == turn.id,
                    onDismiss: {
                        vm.cancelShadowPractice()
                        reviewTurnId = nil
                    },
                    onSaveToVocab: {
                        vm.saveVocabFromTurn(turn)
                    },
                    onContinue: {
                        vm.cancelShadowPractice()
                        reviewTurnId = nil
                    },
                    onReplay: {
                        vm.playTurn(turn)
                    },
                    onSpeak: { text in
                        vm.speakText(text)
                    },
                    onOpenShadow: { targetText, baseline in
                        vm.resetShadowPractice()
                        activeShadow = ActiveShadow(targetText: targetText, baseline: baseline)
                    },
                    onStartShadow: { targetText in
                        handleStartShadow(targetText: targetText)
                    },
                    onStopShadow: {
                        vm.stopShadowPractice()
                    },
                    onCancelShadow: {
                        vm.cancelShadowPractice()
                    }
                )
            }

            // Layer 4: Full-screen Shadowing Practice Overlay (D3/D4)
            VocaModalOverlay(value: activeShadow) { shadow in
                ShadowPracticeScreen(
                    targetText: shadow.targetText,
                    baseline: shadow.baseline,
                    shadowState: vm.shadowState,
                    elapsedMs: vm.elapsedMs,
                    levels: vm.levels,
                    levelFrame: Int64(vm.levelFrame),
                    onDismiss: {
                        vm.cancelShadowPractice()
                        vm.resetShadowPractice()
                        activeShadow = nil
                    },
                    onStart: { targetText in
                        handleStartShadow(targetText: targetText)
                    },
                    onStop: {
                        vm.stopShadowPractice()
                    },
                    onRetry: {
                        vm.resetShadowPractice()
                    },
                    onSpeak: { text in
                        vm.speakText(text)
                    }
                )
            }

            // Layer 5: First-run Onboarding Flow (A1-A4)
            VocaModalOverlay(
                value: showFirstRunOnboarding ? ActiveOnboarding() : nil,
                startSettled: true
            ) { _ in
                onboardingView(isFirstRun: true)
            }

            // Layer 6: Top Floating Toast / Undo Notice Host
            VocaNoticeHost(
                item: vm.currentNotice,
                onDismiss: { id in vm.dismissNotice(id: id) },
                onAction: { id in vm.triggerNoticeAction(id: id) }
            )

            // Layer 7: Exclusive Centered Modal Dialogs
            VocaOverlayHost(controller: overlay)
        }
        .preferredColorScheme(.dark)
        .onOpenURL { url in
            router.handleDeepLink(url.absoluteString)
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .active:
                vm.onForegroundResume()
            case .background:
                vm.persistOnBackground()
            default:
                break
            }
        }
        .onChange(of: vm.lastTopupSuccess) { _, info in
            guard let info else { return }
            vm.consumeTopupSuccess()
            router.navigate(.topupSuccess(
                addedCredits: info.addedCredits,
                totalCredits: info.totalCredits,
                kind: info.kind,
                detail: info.detail
            ))
        }
        .onChange(of: vm.remoteConfig) { _, cfg in
            evaluateRemoteConfigModals(cfg)
        }
        .onAppear {
            evaluateRemoteConfigModals(vm.remoteConfig)
        }
    }

    // MARK: - Route Rendering

    @ViewBuilder
    private func routeView(for route: VocaRoute, nowMs: Int64) -> some View {
        switch route {
        case .chat:
            EmptyView()

        case .onboarding:
            onboardingView(isFirstRun: false)

        case .vocab:
            VocabScreen(
                cards: vm.vocab,
                onDismiss: { router.pop() },
                onSpeak: { card in vm.speakCard(card) },
                onDelete: { word in vm.removeVocab(word: word) },
                onRestore: { card in vm.restoreVocab(card) },
                onShowUndo: { message, undo in
                    vm.showActionNotice(message, actionLabel: "撤销", onAction: undo)
                },
                onStartBlindTest: {
                    vm.startBlindTest()
                    router.navigate(.blindTest)
                },
                onOpenDetail: { card in
                    router.navigate(.vocabDetail(word: card.word))
                }
            )

        case .vocabDetail(let word):
            if let card = vm.vocab.first(where: { $0.word.caseInsensitiveCompare(word) == .orderedSame }) {
                VocabDetailScreen(
                    card: card,
                    onDismiss: { router.pop() },
                    onSpeak: { c in vm.speakCard(c) },
                    onPracticeChunk: { c in
                        router.popToRoot()
                        vm.startNewSession(mode: .chunkDrill, targetChunks: [c])
                    },
                    onDelete: { c in
                        vm.removeVocab(c)
                        router.pop()
                        vm.showActionNotice("已删除", actionLabel: "撤销") {
                            vm.restoreVocab(c)
                        }
                    }
                )
            } else {
                NightAmbientCanvas {
                    VStack {
                        NightTopBar(kind: .back, title: "", onLeadingClick: { router.pop() })
                        Spacer()
                    }
                }
            }

        case .blindTest:
            BlindTestScreen(
                state: vm.blindTestState,
                recording: vm.blindRecording,
                transcribing: vm.blindTranscribing,
                elapsedMs: vm.elapsedMs,
                levels: vm.levels,
                levelFrame: Int64(vm.levelFrame),
                onDismiss: {
                    vm.finishBlindTest()
                    router.pop()
                },
                onRevealScaffold: { _ in
                    vm.revealNextBlindHint()
                },
                onStartVoice: {
                    handleStartBlindVoice()
                },
                onStopVoice: { cancelled in
                    if cancelled {
                        vm.cancelBlindVoice()
                    } else {
                        vm.stopBlindVoice()
                    }
                },
                onSubmitText: { answer in
                    vm.submitBlindTextAnswer(answer)
                },
                onSkip: {
                    vm.nextBlindItem()
                },
                onRestart: {
                    vm.startBlindTest()
                }
            )

        case .profile:
            ProfileScreen(
                checkIn: vm.checkIn,
                sessions: vm.sessions,
                vocab: vm.vocab,
                settings: vm.settings,
                billing: vm.billingState,
                memoryUpdatedAt: vm.memoryUpdatedAt,
                onDismiss: { router.pop() },
                onOpenTopup: { router.navigate(.topup) },
                onOpenSettings: { router.navigate(.settings) },
                onOpenMemory: { router.navigate(.textEditor(kind: .memory)) },
                onOpenLogin: { router.navigate(.onboarding) }
            )

        case .topup:
            let plans = vm.billingState.subscriptionPlans.isEmpty
                ? HostedBillingState.defaultSubscriptionPlans
                : vm.billingState.subscriptionPlans
            TopupScreen(
                signedIn: vm.settings.hosted.signedIn,
                credits: vm.settings.hosted.credits,
                storeProducts: vm.storeProducts,
                loadingProducts: vm.loadingStoreProducts,
                productsError: vm.storeProductsError,
                introEligibleProductIds: vm.introEligibleProductIds,
                subscriptionPlans: plans,
                billing: vm.billingState,
                purchaseStage: vm.purchaseStage,
                pendingSettlement: vm.pendingAppleSettlement,
                onDismiss: { router.pop() },
                onOpenLogin: { router.navigate(.onboarding) },
                onLoadProducts: { await vm.loadStoreProducts() },
                onSubscribe: { productId in
                    Task { _ = await vm.purchaseAppleSubscription(productId: productId) }
                },
                onRetryPending: {
                    Task { _ = await vm.retryPendingAppleSettlement(manual: true) }
                },
                onRestorePurchases: {
                    Task { _ = await vm.restoreApplePurchases() }
                },
                onOfferCodeRedeemed: {
                    vm.onOfferCodeRedeemed()
                },
                onManageSubscriptionsDismissed: {
                    vm.onManageSubscriptionsDismissed()
                }
            )

        case .topupSuccess(let added, let total, let kind, let detail):
            TopupSuccessScreen(
                addedCredits: added,
                totalCredits: total,
                kind: kind,
                detail: detail,
                onDone: { router.popToRoot() }
            )

        case .settings:
            SettingsScreen(
                settings: vm.settings,
                providers: vm.providers,
                textProviders: vm.textProviders,
                memory: vm.memoryText,
                defaultPrompt: SeedContent.defaultPrompt,
                defaultMemory: SeedContent.defaultMemory,
                hostedBusy: vm.hostedBusy,
                hostedActions: buildHostedActions(),
                overlay: overlay,
                otpCooldownSec: vm.otpCooldownSec,
                isOnline: vm.isOnline,
                memoryUpdatedAt: vm.memoryUpdatedAt,
                probingGroup: vm.probingGroup,
                onDismiss: { router.pop() },
                onUpdate: { transform in vm.updateSettings(transform) },
                onUpdateMemory: { text in vm.updateMemory(text) },
                onLoadModels: { providerId in
                    Task { _ = await vm.loadModels(providerId: providerId) }
                },
                onOpenProviderDetail: { group in
                    router.navigate(.providerDetail(group: group))
                },
                onOpenEditor: { kind in
                    router.navigate(.textEditor(kind: kind))
                },
                onOpenLogin: {
                    router.navigate(.onboarding)
                },
                onOpenTopup: {
                    router.navigate(.topup)
                },
                onOpenFeedback: {
                    openFeedbackModal()
                },
                onUploadDiagLog: {
                    handleUploadDiagLog()
                },
                onCheckUpdate: {
                    handleCheckUpdate()
                },
                onNotice: { msg in
                    vm.showNotice(msg)
                },
                onProbeProvider: { group in
                    Task { _ = await vm.probeProvider(group) }
                }
            )

        case .providerDetail(let group):
            ProviderDetailScreen(
                group: group,
                settings: vm.settings,
                textProviders: vm.textProviders,
                probing: vm.probingGroup == group,
                onDismiss: { router.pop() },
                onUpdate: { transform in vm.updateSettings(transform) },
                onLoadModels: { providerId in
                    Task { _ = await vm.loadModels(providerId: providerId) }
                },
                onProbe: { grp in
                    Task { _ = await vm.probeProvider(grp) }
                },
                onNotice: { msg in
                    vm.showNotice(msg)
                }
            )

        case .textEditor(let kind):
            let isMemory = kind == .memory
            NightTextEditorScreen(
                title: kind.title,
                updatedAtLabel: isMemory ? formatMemoryTimestamp(updatedAtMs: vm.memoryUpdatedAt, nowMs: nowMs) : "",
                initialText: isMemory ? vm.memoryText : vm.settings.prompt,
                defaultText: isMemory ? SeedContent.defaultMemory : SeedContent.defaultPrompt,
                onDismiss: { router.pop() },
                onSave: { text in
                    if isMemory {
                        vm.updateMemory(text)
                    } else {
                        vm.savePrompt(text)
                        vm.showNotice("已保存")
                    }
                    router.pop()
                }
            )
        }
    }

    // MARK: - Onboarding Builder

    private func onboardingView(isFirstRun: Bool) -> some View {
        OnboardingFlow(
            startAtLogin: !isFirstRun,
            hostedBusy: vm.hostedBusy,
            otpCooldownSec: vm.otpCooldownSec,
            isOnline: vm.isOnline,
            signedIn: vm.settings.hosted.signedIn,
            onSignInWithApple: {
                Task { _ = await vm.signInWithApple() }
            },
            onSendOtp: { email in
                await vm.sendHostedOtp(email: email)
            },
            onVerifyOtp: { email, code in
                await vm.verifyHostedOtp(email: email, code: code)
            },
            onOpenDocument: { title, body in
                overlay.show(.document(.init(title: title, body: body)))
            },
            onChooseByok: {
                if isFirstRun {
                    vm.completeOnboarding()
                } else {
                    router.pop()
                }
                router.navigate(.settings)
            },
            onComplete: {
                if isFirstRun {
                    vm.completeOnboarding()
                } else {
                    router.pop()
                }
            },
            onNotice: { msg in
                vm.showNotice(msg)
            }
        )
    }

    // MARK: - Action Builders & Permission Gates

    private func buildChatActions() -> ChatActions {
        ChatActions(
            onRecordPressStart: { handleStartMainRecording() },
            onRecordArmed: { armed in vm.onRecordCancelArmed(armed) },
            onRecordPressEnd: { cancelled in vm.onRecordPressEnd(cancelled: cancelled) },
            onRecordHold: { held in vm.onRecordHold(held) },
            onPreviewToggle: { vm.togglePreviewPlayback() },
            onPreviewSeek: { progress in vm.seekPreviewPlayback(progress) },
            onSendText: { text in vm.sendTextTurn(text) },
            onStopResponding: { vm.stopResponding() },
            onPlayTurn: { turnId in vm.playTurn(turnId: turnId) },
            onReviewClick: { turn in
                vm.resetShadowPractice()
                reviewTurnId = turn.id
            },
            onRetryReply: { userTurnId in vm.retryReply(turnId: userTurnId) },
            onRetryAnalysis: { turnId in vm.retryAnalysis(turnId: turnId) },
            onSaveTurn: { turnId, _ in vm.toggleSave(turnId: turnId) },
            onDeleteTurn: { turnId in vm.deleteTurn(turnId: turnId) },
            onTranslateTurn: { turnId in vm.toggleTranslate(turnId: turnId) },
            onCopyTurn: { turnId in
                if let turn = vm.state.turns.first(where: { $0.id == turnId }) {
                    vm.copyTurn(turn)
                }
            },
            onVocabClick: { router.navigate(.vocab) },
            onNewSession: { activeModeSheet = ActiveModeSheet(initialMode: .free) },
            onOpenDrawer: { drawer.open() },
            onOpenProfile: { router.navigate(.profile) },
            onOpenModeSheet: { activeModeSheet = ActiveModeSheet(initialMode: vm.state.practiceMode) },
            onSelectStageMode: { mode in
                if mode == .blindRecall {
                    vm.startBlindTest()
                    router.navigate(.blindTest)
                } else if mode == .chunkDrill || mode == .scriptPause {
                    activeModeSheet = ActiveModeSheet(initialMode: mode)
                } else {
                    vm.startNewSession(mode: mode)
                }
            },
            onStartStageMode: { mode in
                if mode == .blindRecall {
                    vm.startBlindTest()
                    router.navigate(.blindTest)
                } else if mode == .chunkDrill || mode == .scriptPause {
                    activeModeSheet = ActiveModeSheet(initialMode: mode)
                } else {
                    vm.startNewSession(mode: mode)
                }
            },
            onTranscribeToDraft: { vm.requestTranscribeToDraft() },
            onUpdateVoiceDraft: { text in vm.updateVoiceDraft(text) },
            onSendVoiceDraft: { vm.sendVoiceDraft() },
            onDiscardVoiceDraft: { vm.discardVoiceDraft() },
            onPlayVoiceDraft: { vm.playVoiceDraftPreview() },
            onShadowRewrite: { turn, text in
                vm.resetShadowPractice()
                activeShadow = ActiveShadow(
                    targetText: text,
                    baseline: turn.review?.pronunciation
                )
            },
            onQuickSaveChunk: { word, example in
                let matchedTurn = vm.state.turns.last(where: { $0.text == example })
                vm.quickSaveChunk(word, turn: matchedTurn)
            }
        )
    }

    private func buildHostedActions() -> HostedActions {
        HostedActions(
            onSignInWithApple: {
                Task { _ = await vm.signInWithApple() }
            },
            onSendOtp: { email in
                Task { _ = await vm.sendHostedOtp(email: email) }
            },
            onVerifyOtp: { email, code in
                Task { _ = await vm.verifyHostedOtp(email: email, code: code) }
            },
            onToggleEnabled: { enabled in
                vm.toggleHostedEnabled(enabled)
            },
            onSelectVoice: { voiceId in
                vm.selectHostedVoice(voiceId)
            },
            onLogout: {
                Task { await vm.logoutHosted() }
            },
            onDeleteAccount: {
                Task { _ = await vm.deleteHostedAccount() }
            }
        )
    }

    private func handleStartMainRecording() -> Bool {
        if vm.audioSession.isRecordPermissionDenied {
            showMicPermissionDeniedModal()
            return false
        }
        if !vm.audioSession.hasRecordPermission {
            Task {
                let granted = await vm.ensureMicPermission()
                if !granted {
                    showMicPermissionDeniedModal()
                }
            }
            return false
        }
        if !vm.isOnline {
            vm.showNotice("网络未连接，请检查网络")
            return false
        }
        if !vm.settings.hosted.ready && !vm.settings.asr.ready {
            vm.showNotice("请先在设置中配置语音识别")
            return false
        }
        vm.onRecordPressStart()
        return vm.state.phase == .recording
    }

    private func handleStartBlindVoice() -> Bool {
        if vm.audioSession.isRecordPermissionDenied {
            showMicPermissionDeniedModal()
            return false
        }
        if !vm.audioSession.hasRecordPermission {
            Task {
                let granted = await vm.ensureMicPermission()
                if !granted {
                    showMicPermissionDeniedModal()
                }
            }
            return false
        }
        if !vm.isOnline {
            vm.showNotice("网络未连接，请检查网络")
            return false
        }
        vm.startBlindVoice()
        return vm.blindRecording
    }

    private func handleStartShadow(targetText: String) {
        if vm.audioSession.isRecordPermissionDenied {
            showMicPermissionDeniedModal()
            return
        }
        if !vm.audioSession.hasRecordPermission {
            Task {
                let granted = await vm.ensureMicPermission()
                if granted {
                    vm.startShadowPractice(targetText: targetText)
                } else {
                    showMicPermissionDeniedModal()
                }
            }
            return
        }
        vm.startShadowPractice(targetText: targetText)
    }

    private func showMicPermissionDeniedModal() {
        overlay.show(.confirm(.init(
            title: LegalContent.micPermissionTitle,
            body: LegalContent.micPermissionDeniedBody,
            confirmLabel: "前往设置",
            cancelLabel: "取消",
            onConfirm: {
                overlay.dismiss()
                if let url = URL(string: UIApplication.openSettingsURLString) {
                    UIApplication.shared.open(url)
                }
            }
        )))
    }

    // MARK: - Settings Actions (Feedback, Logs, Updates, Remote Config)

    private func openFeedbackModal() {
        overlay.show(.feedback(.init(
            busy: false,
            onSubmit: { message, contact, includeLog in
                overlay.updateBusy(true)
                Task {
                    let result = await vm.submitFeedback(
                        message: message,
                        contact: contact,
                        attachDiagLog: includeLog
                    )
                    overlay.updateBusy(false)
                    switch result {
                    case .sent:
                        overlay.dismiss()
                        vm.showNotice("反馈已提交")
                    case .failed(let notice):
                        vm.showNotice(notice)
                    }
                }
            }
        )))
    }

    private func handleUploadDiagLog() {
        guard !uploadingLog else { return }
        uploadingLog = true
        Task {
            let ok = await vm.uploadDiagLog(reason: "settings")
            uploadingLog = false
            vm.showNotice(ok ? "诊断日志已上传" : "诊断日志上传失败")
        }
    }

    private func handleCheckUpdate() {
        guard !checkingUpdate else { return }
        checkingUpdate = true
        Task {
            let result = await vm.checkForUpdates()
            checkingUpdate = false
            switch result {
            case .upToDate(let current):
                vm.showNotice("已是最新版本 v\(current)")
            case .available(_, let versionName, let updateUrl, let force):
                let openUpdate = {
                    if let url = URL(string: updateUrl), !updateUrl.isEmpty {
                        UIApplication.shared.open(url)
                    }
                }
                if force {
                    overlay.show(.blockingNotice(.init(
                        title: "需要更新版本",
                        body: "当前版本已停止兼容，请更新至 v\(versionName)。",
                        actionLabel: updateUrl.isEmpty ? nil : "前往更新",
                        onAction: updateUrl.isEmpty ? nil : openUpdate
                    )))
                } else {
                    overlay.show(.confirm(.init(
                        title: "发现新版本 v\(versionName)",
                        body: "前往 App Store 更新至最新版本。",
                        confirmLabel: "前往更新",
                        cancelLabel: "稍后",
                        onConfirm: {
                            overlay.dismiss()
                            openUpdate()
                        }
                    )))
                }
            case .failed(let notice):
                vm.showNotice(notice)
            }
        }
    }

    private func evaluateRemoteConfigModals(_ cfg: RemoteConfig) {
        guard vm.settings.hosted.enabled else { return }
        let maintenance = cfg.maintenanceMessage.trimmingCharacters(in: .whitespacesAndNewlines)
        if !maintenance.isEmpty {
            overlay.show(.blockingNotice(.init(title: "服务维护中", body: maintenance)))
            return
        }
        let currentCode = Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "1") ?? 1
        if cfg.minVersionCode > 0 && currentCode < cfg.minVersionCode {
            let openUpdate: (() -> Void)? = cfg.updateUrl.isEmpty ? nil : {
                if let url = URL(string: cfg.updateUrl) {
                    UIApplication.shared.open(url)
                }
            }
            overlay.show(.blockingNotice(.init(
                title: "需要更新版本",
                body: "当前版本已停止兼容，请更新至 v\(cfg.latestVersionName)。",
                actionLabel: openUpdate == nil ? nil : "前往更新",
                onAction: openUpdate
            )))
        } else if cfg.latestVersionCode > currentCode && cfg.latestVersionCode != promptedOptionalVersion {
            promptedOptionalVersion = cfg.latestVersionCode
        }
    }
}

// MARK: - Floating Chat Banners

private struct NoticeBannerView: View {
    let message: String
    let onDismiss: () -> Void

    var body: some View {
        HStack(spacing: 10) {
            Text(message)
                .vocaStyle(VocaType.nightBody, color: Palette.text1)
                .lineLimit(2)
                .frame(maxWidth: .infinity, alignment: .leading)
            NightIconButton(
                icon: FluentIcons.dismiss,
                accessibilityLabel: "关闭公告",
                kind: .plain,
                size: 28,
                iconSize: 14,
                tintOverride: Palette.text3,
                action: onDismiss
            )
        }
        .padding(.leading, 14)
        .padding(.trailing, 8)
        .padding(.vertical, 8)
        .background(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .fill(Palette.s2)
                .overlay(
                    RoundedRectangle(cornerRadius: 18, style: .continuous)
                        .strokeBorder(Palette.lime.opacity(0.25), lineWidth: 1)
                )
        )
    }
}

private struct ZeroCreditsBarView: View {
    let onTopup: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            Text("额度已用完")
                .vocaStyle(VocaType.uiStrong, color: Palette.amber)
                .frame(maxWidth: .infinity, alignment: .leading)
            NightButton(
                label: "订阅月卡",
                kind: .primary,
                size: .medium,
                action: onTopup
            )
        }
        .padding(.leading, 16)
        .padding(.trailing, 10)
        .padding(.vertical, 8)
        .background(
            RoundedRectangle(cornerRadius: 20, style: .continuous)
                .fill(Palette.s1)
                .overlay(
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .strokeBorder(Palette.amber.opacity(0.55), lineWidth: 1)
                )
        )
    }
}
