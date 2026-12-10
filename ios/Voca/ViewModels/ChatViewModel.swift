import Combine
import Foundation
import StoreKit
import UIKit

/// 助手流式文本的 32 ms 合帧缓冲：仅在 `@MainActor` 内访问，把高频小块合并成屏幕帧率级更新。
@MainActor
private final class TranscriptBuffer {
    private var owner: String?
    private var buffer: String = ""

    func hold(chunk: String, turnId: String) -> (turnId: String, delta: String)? {
        guard !chunk.isEmpty else { return nil }
        let handed: (String, String)? = (owner != nil && owner != turnId) ? drain() : nil
        owner = turnId
        buffer += chunk
        return handed
    }

    func drain() -> (turnId: String, delta: String)? {
        guard let id = owner, !buffer.isEmpty else {
            owner = nil
            return nil
        }
        let out = buffer
        buffer.removeAll(keepingCapacity: true)
        owner = nil
        return (id, out)
    }

    func reset() {
        owner = nil
        buffer.removeAll(keepingCapacity: false)
    }
}

/// 线程安全的 16 kHz 上行 PCM 收集缓冲（供录音与跟读共用）。
private final class PcmCaptureBuffer: @unchecked Sendable {
    private let lock = NSLock()
    private let maxBytes: Int
    private var data = Data()

    init(maxBytes: Int) {
        self.maxBytes = maxBytes
    }

    func append(samples: [Int16]) {
        guard !samples.isEmpty else { return }
        lock.withLock {
            let remaining = maxBytes - data.count
            guard remaining >= 2 else { return }
            let count = min(samples.count, remaining / 2)
            data.reserveCapacity(data.count + count * 2)
            for i in 0..<count {
                let v = UInt16(bitPattern: samples[i])
                data.append(UInt8(v & 0xFF))
                data.append(UInt8((v >> 8) & 0xFF))
            }
        }
    }

    func take() -> Data {
        lock.withLock {
            let out = data
            data.removeAll(keepingCapacity: false)
            return out
        }
    }

    func drop() {
        lock.withLock {
            data.removeAll(keepingCapacity: false)
        }
    }
}

private struct PendingRecording {
    let turnId: String
    let pcm16k: Data
    let oggOpus: Data?
    let durationMs: Int64
}

private struct DraftRecording {
    let turnId: String
    let pcm16k: Data
    let durationMs: Int64
    let waveform: [UInt8]
}

/// 主对话与全局交互 ViewModel：
/// 统一协调 `TurnFlow` 状态机、录音/VAD、流式回复+边出字边合成、并行评测与生词学习、
/// 会话归档与 30 分钟空闲切分、改写跟读、语块盲测、设置与托管 StoreKit 2 控制器。
@MainActor
public final class ChatViewModel: ObservableObject {
    public static let barCount: Int = 34

    private static let tag = "ChatViewModel"
    private static let offlineNotice = "网络未连接，请检查网络"
    private static let noSpeechNotice = "没有听到声音"
    private static let translateFailedNotice = "翻译失败，请稍后重试"
    private static let fillAssessorNotice = "请先在设置中配置发音评测"
    private static let transcriptFlushNs: UInt64 = 32_000_000     // 32 ms
    private static let recordTickNs: UInt64 = 100_000_000         // 100 ms
    private static let maxUplinkBytes: Int = 16_000 * 2 * 300     // 5 min
    private static let maxShadowUplinkBytes: Int = 16_000 * 2 * 30 // 30 s
    private static let assessorLocale = "en-US"

    // MARK: - Published Core State

    @Published public private(set) var state: ChatUiState = ChatUiState()
    @Published public private(set) var levels: [Float] = Array(repeating: 0, count: ChatViewModel.barCount)
    @Published public private(set) var levelFrame: Int = 0
    @Published public private(set) var elapsedMs: Int64 = 0
    @Published public private(set) var shadowState: ShadowState = .idle
    @Published public private(set) var blindTestState: BlindTestState = BlindTestState()
    @Published public private(set) var blindRecording: Bool = false
    @Published public private(set) var blindTranscribing: Bool = false
    @Published public private(set) var isOnline: Bool = true
    @Published public private(set) var expandedTranslations: Set<String> = []
    @Published public private(set) var loadingTranslations: Set<String> = []

    // MARK: - Sub-Controllers & Shared Services

    public let noticeCenter: NoticeCenter
    public let settingsController: SettingsController
    public let hostedAccount: HostedAccountController
    public let playbackController: PlaybackController
    public let vocabController: VocabController
    public let segmentController: SegmentController
    public let audioSession: AudioSessionManager

    private let store: SessionStore
    private let recorder: VoiceRecorder
    private let vad: LocalSpeechVad
    private let audioStore: TurnAudioStore
    private let lexicon: CoreLexicon
    private let networkMonitor: NetworkMonitor

    // MARK: - Internal State Machine & Buffers

    private var flow = TurnFlowState()
    private let ledger = SessionLedger()
    private let transcriptBuffer = TranscriptBuffer()
    private let uplinkBuffer = PcmCaptureBuffer(maxBytes: ChatViewModel.maxUplinkBytes)
    private let shadowUplinkBuffer = PcmCaptureBuffer(maxBytes: ChatViewModel.maxShadowUplinkBytes)
    private let blindUplinkBuffer = PcmCaptureBuffer(maxBytes: ChatViewModel.maxShadowUplinkBytes)
    private let uplinkCache = TurnUplinkCache(maxEntries: 16)

    private var turnSeq: Int64 = 0
    private var idCounter: Int64 = 0
    private var practiceMode: PracticeMode = .free
    private var activeTargetChunks: [VocabCard] = []
    private var practiceScriptText: String = ""
    private var sessionName: String = ""
    private var lexiconProfile: LexiconProfile = .empty

    @Published private var recordingHeld: Bool = false
    private var pendingRecording: PendingRecording?
    private var activeDraftRecording: DraftRecording?
    private var pendingDraftForNextTextTurn: DraftRecording?
    private var shadowTargetText: String?

    private var recordTimerTask: Task<Void, Never>?
    private var transcribeTask: Task<Void, Never>?
    private var draftTranscribeTask: Task<Void, Never>?
    private var replyTask: Task<Void, Never>?
    private var transcriptFlushTask: Task<Void, Never>?
    private var analysisTasks: [String: Task<Void, Never>] = [:]
    private var translationTasks: [String: Task<Void, Never>] = [:]
    private var shadowTask: Task<Void, Never>?
    private var blindTask: Task<Void, Never>?
    private var idleWatchTask: Task<Void, Never>?

    private var cancellables = Set<AnyCancellable>()

    // MARK: - Forwarded Computed Read Accessors

    public var settings: AppSettings { settingsController.settings }
    public var providers: [ProviderLine] { settingsController.providers }
    public var textProviders: [TextProvider] { settingsController.textProviders }
    public var modelsByProvider: [String: [TextModel]] { settingsController.modelsByProvider }
    public var loadingModelsProvider: String? { settingsController.loadingModelsProvider }
    public var probingGroup: ProviderGroup? { settingsController.probingGroup }
    public var memoryText: String { settingsController.memoryText }
    public var memoryUpdatedAt: Int64 { settingsController.memoryUpdatedAt }
    public var remoteConfig: RemoteConfig { settingsController.remoteConfig }
    public var vocab: [VocabCard] { vocabController.vocab }
    public var sessions: [SessionRecord] { segmentController.sessions }
    public var checkIn: CheckInWeeks { segmentController.checkIn }
    public var playingTurnId: String? { playbackController.playingTurnId }
    public var playbackSessionId: Int64 { playbackController.playbackSessionId }
    public var voicePreview: VoicePreview? { playbackController.voicePreview }
    public var hostedBusy: Bool { hostedAccount.busy }
    public var purchaseStage: PurchaseStage { hostedAccount.purchaseStage }
    public var pendingAppleSettlement: PendingAppleSettlement? { hostedAccount.pendingSettlement }
    public var storeProducts: [Product] { hostedAccount.storeProducts }
    public var loadingStoreProducts: Bool { hostedAccount.loadingStoreProducts }
    public var storeProductsError: String? { hostedAccount.storeProductsError }
    public var introEligibleProductIds: Set<String> { hostedAccount.introEligibleProductIds }
    public var otpCooldownSec: Int { hostedAccount.otpCooldownSec }
    public var billingState: HostedBillingState { hostedAccount.billingState }
    public var hostedVoices: [VoiceOption] { hostedAccount.voices }
    public var lastTopupSuccess: TopupSuccessInfo? { hostedAccount.lastTopupSuccess }
    public var currentNotice: NoticeItem? { noticeCenter.current }
    public var isRecordingHeld: Bool { recordingHeld }

    // MARK: - Init

    public init(
        store: SessionStore,
        settingsStore: SettingsStore,
        modelCatalogStore: ModelCatalogStore,
        modelCatalogFetcher: ModelCatalogFetching,
        audioStore: TurnAudioStore,
        hostedClient: HostedAccountClient,
        storeKit: StoreKitBillingService,
        appleSignIn: AppleSignInService,
        networkMonitor: NetworkMonitor,
        remoteConfigStore: RemoteConfigStore,
        clientReporter: ClientReporter,
        lexicon: CoreLexicon,
        noticeCenter: NoticeCenter? = nil,
        audioSession: AudioSessionManager = .shared,
        recorder: VoiceRecorder = VoiceRecorder(),
        vad: LocalSpeechVad = LocalSpeechVad(),
        audioPlayer: AudioPlayer = AudioPlayer(),
        clipPlayer: ClipPlayer = ClipPlayer()
    ) {
        let resolvedNoticeCenter = noticeCenter ?? NoticeCenter()
        self.store = store
        self.audioStore = audioStore
        self.lexicon = lexicon
        self.networkMonitor = networkMonitor
        self.noticeCenter = resolvedNoticeCenter
        self.audioSession = audioSession
        self.recorder = recorder
        self.vad = vad
        self.isOnline = networkMonitor.isOnline

        let memoryLedger = MemoryLedger(store: store)

        let noticeSink: @MainActor (String) -> Void = { [weak resolvedNoticeCenter] msg in
            resolvedNoticeCenter?.show(msg)
        }

        let settingsCtrl = SettingsController(
            settingsStore: settingsStore,
            modelCatalogStore: modelCatalogStore,
            modelCatalogFetcher: modelCatalogFetcher,
            memoryLedger: memoryLedger,
            remoteConfigStore: remoteConfigStore,
            clientReporter: clientReporter,
            onNotice: noticeSink
        )
        self.settingsController = settingsCtrl

        let hostedCtrl = HostedAccountController(
            settingsStore: settingsStore,
            client: hostedClient,
            storeKit: storeKit,
            appleSignIn: appleSignIn,
            onNotice: noticeSink,
            onSignedInStateChanged: { [weak settingsCtrl] signedIn in
                guard signedIn else { return }
                Task { @MainActor in
                    await settingsCtrl?.syncHostedRuntime()
                }
            }
        )
        self.hostedAccount = hostedCtrl

        settingsCtrl.onHostedCredits = { [weak hostedCtrl] credits in
            Task { @MainActor in
                hostedCtrl?.updateCredits(credits)
            }
        }
        settingsCtrl.onHostedAutoRenewed = { [weak hostedCtrl] added in
            Task { @MainActor in
                hostedCtrl?.handleAutoRenewed(added)
            }
        }

        self.vocabController = VocabController(store: store, onNotice: noticeSink)
        self.segmentController = SegmentController(store: store)

        var audioPathCallback: (@MainActor (String, String) -> Void)?
        self.playbackController = PlaybackController(
            audioPlayer: audioPlayer,
            clipPlayer: clipPlayer,
            audioStore: audioStore,
            settings: {
                MainActor.assumeIsolated { settingsStore.settings }
            },
            onHostedCredits: { [weak hostedCtrl] credits in
                Task { @MainActor in
                    hostedCtrl?.updateCredits(credits)
                }
            },
            onNotice: noticeSink,
            onAudioPathPersisted: { turnId, path in
                audioPathCallback?(turnId, path)
            }
        )

        audioPathCallback = { [weak self] turnId, path in
            self?.handleAudioPathPersisted(turnId: turnId, path: path)
        }

        bindSubControllers()
        bindNetworkAndAuth()
        beginFreshSegment()
        startIdleWatcher()
        bootstrapAsync()
    }

    deinit {
        idleWatchTask?.cancel()
        recordTimerTask?.cancel()
        transcribeTask?.cancel()
        draftTranscribeTask?.cancel()
        replyTask?.cancel()
        transcriptFlushTask?.cancel()
        analysisTasks.values.forEach { $0.cancel() }
        translationTasks.values.forEach { $0.cancel() }
        shadowTask?.cancel()
        blindTask?.cancel()
    }

    // MARK: - Microphone Permission

    public func ensureMicPermission() async -> Bool {
        let granted = await audioSession.requestRecordPermission()
        if !granted {
            showNotice(CaptureFailure.permission.notice)
        }
        return granted
    }

    // MARK: - Recording & Turn Lifecycle

    public func onRecordPressStart() {
        guard isOnline else {
            showNotice(Self.offlineNotice)
            return
        }
        if !audioSession.hasRecordPermission {
            Task { [weak self] in
                _ = await self?.ensureMicPermission()
            }
            return
        }
        cancelShadowPractice()
        cancelBlindVoice()
        discardVoiceDraft()
        dispatch(.pressStart)
    }

    public func onRecordCancelArmed(_ armed: Bool) {
        dispatch(.armCancel(armed))
    }

    public func onRecordHold(_ held: Bool) {
        guard case .recording = flow.phase else { return }
        if held {
            guard !recordingHeld else { return }
            recordingHeld = true
            recordTimerTask?.cancel()
            recordTimerTask = nil
            Task { [weak self] in
                guard let self else { return }
                let clip = await self.recorder.hold()
                guard case .recording = self.flow.phase, self.recordingHeld else { return }
                if let clip {
                    self.playbackController.showPreview(clip: clip)
                }
            }
        } else {
            guard recordingHeld else { return }
            playbackController.stopPreview()
            if recorder.resume() {
                recordingHeld = false
                startRecordTimer()
            } else {
                dispatch(.captureFailed(recorder.lastFailure ?? .device))
            }
        }
    }

    public func onRecordPressEnd(cancelled: Bool) {
        guard case .recording(let userTurnId) = flow.phase else { return }
        recordTimerTask?.cancel()
        recordTimerTask = nil
        recordingHeld = false
        playbackController.stopPreview()

        if cancelled || flow.cancelArmed {
            dispatch(.cancel)
            return
        }

        let preGainLevels = recorder.peekLevels()
        Task { [weak self] in
            guard let self else { return }
            let clip = await self.recorder.finish()
            guard case .recording(let currentId) = self.flow.phase, currentId == userTurnId else {
                self.uplinkBuffer.drop()
                return
            }
            let pcm16k = self.uplinkBuffer.take()
            let pcmData = pcm16k.isEmpty ? (clip?.pcm16k ?? Data()) : pcm16k
            guard !pcmData.isEmpty else {
                self.settleSilentTurn()
                return
            }

            let samples = Pcm.bytesToShorts(pcmData)
            let decision = self.vad.evaluate(pcm16k: samples, preGainLevels: preGainLevels)
            guard decision.hasSpeech else {
                DiagLog.i(Self.tag, "silent turn dropped", fields: ["vadMs": decision.vadSpeechMs, "loudMs": decision.loudSpeechMs])
                self.settleSilentTurn()
                return
            }

            let durationMs = max(clip?.durationMs ?? 0, Int64(pcmData.count / Pcm.pcmBytesPerMilli))
            let ogg = (clip?.oggData.isEmpty == false) ? clip?.oggData : nil
            self.pendingRecording = PendingRecording(
                turnId: userTurnId,
                pcm16k: pcmData,
                oggOpus: ogg,
                durationMs: durationMs
            )
            self.dispatch(.commitRecording)
        }
    }

    /// 在录音/暂停态下把已录片段转成可编辑语音草稿，不直接发送对话请求。
    public func requestTranscribeToDraft() {
        guard case .recording(let userTurnId) = flow.phase else { return }
        guard isOnline else {
            showNotice(Self.offlineNotice)
            return
        }
        recordTimerTask?.cancel()
        recordTimerTask = nil
        recordingHeld = false

        let preGainLevels = recorder.peekLevels()
        Task { [weak self] in
            guard let self else { return }
            let clip = await self.recorder.finish()
            guard case .recording(let activeId) = self.flow.phase, activeId == userTurnId else {
                self.uplinkBuffer.drop()
                return
            }
            let pcm16k = self.uplinkBuffer.take()
            let pcmData = pcm16k.isEmpty ? (clip?.pcm16k ?? Data()) : pcm16k
            guard !pcmData.isEmpty else {
                self.settleSilentTurn()
                return
            }
            let samples = Pcm.bytesToShorts(pcmData)
            guard self.vad.hasSpeech(pcm16k: samples, preGainLevels: preGainLevels) else {
                self.settleSilentTurn()
                return
            }

            let durationMs = max(clip?.durationMs ?? 0, Int64(pcmData.count / Pcm.pcmBytesPerMilli))
            let waveform = clip?.waveform ?? []
            let ogg = (clip?.oggData.isEmpty == false) ? clip?.oggData : nil

            self.flow.phase = .idle
            self.flow.cancelArmed = false
            self.elapsedMs = 0
            self.activeDraftRecording = DraftRecording(
                turnId: userTurnId,
                pcm16k: pcmData,
                durationMs: durationMs,
                waveform: waveform
            )
            if let clip {
                self.playbackController.showPreview(clip: clip)
            }
            self.state.voiceDraft = VoiceDraftState(
                turnId: userTurnId,
                durationMs: durationMs,
                text: "",
                transcribing: true,
                waveform: waveform
            )
            self.syncState()

            guard let transcriber = self.settingsController.transcriber(turnId: userTurnId) else {
                self.state.voiceDraft?.transcribing = false
                self.showNotice("请先在设置中配置语音识别")
                return
            }

            self.draftTranscribeTask?.cancel()
            self.draftTranscribeTask = Task { [weak self] in
                guard let self else { return }
                let outcome = await transcriber.transcribe(RecordedAudio(pcm16k: pcmData, oggOpus: ogg))
                guard !Task.isCancelled, self.state.voiceDraft?.turnId == userTurnId else { return }
                switch outcome {
                case .done(let text):
                    self.state.voiceDraft = VoiceDraftState(
                        turnId: userTurnId,
                        durationMs: durationMs,
                        text: text.trimmingCharacters(in: .whitespacesAndNewlines),
                        transcribing: false,
                        waveform: waveform
                    )
                case .empty:
                    self.state.voiceDraft = VoiceDraftState(
                        turnId: userTurnId,
                        durationMs: durationMs,
                        text: "",
                        transcribing: false,
                        waveform: waveform
                    )
                    self.showNotice("没有听清，可手动编辑后发送")
                case .failed(let notice):
                    self.state.voiceDraft = VoiceDraftState(
                        turnId: userTurnId,
                        durationMs: durationMs,
                        text: "",
                        transcribing: false,
                        waveform: waveform
                    )
                    if !notice.isBlank { self.showNotice(notice) }
                }
            }
        }
    }

    public func updateVoiceDraft(_ text: String) {
        guard var draft = state.voiceDraft else { return }
        draft.text = text
        state.voiceDraft = draft
    }

    public func sendVoiceDraft() {
        guard let draft = state.voiceDraft else { return }
        let trimmed = draft.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            showNotice("请输入要发送的内容")
            return
        }
        guard isOnline else {
            showNotice(Self.offlineNotice)
            return
        }
        draftTranscribeTask?.cancel()
        draftTranscribeTask = nil
        playbackController.stopPreview()
        pendingDraftForNextTextTurn = activeDraftRecording
        activeDraftRecording = nil
        state.voiceDraft = nil
        dispatch(.textTurn(trimmed))
    }

    public func discardVoiceDraft() {
        draftTranscribeTask?.cancel()
        draftTranscribeTask = nil
        activeDraftRecording = nil
        pendingDraftForNextTextTurn = nil
        if state.voiceDraft != nil {
            state.voiceDraft = nil
            playbackController.stopPreview()
        }
    }

    public func playVoiceDraftPreview() {
        playbackController.togglePreview()
    }

    public func togglePreviewPlayback() {
        playbackController.togglePreview()
    }

    public func seekPreviewPlayback(_ progress: Double) {
        playbackController.seekPreview(progress: progress)
    }

    public func sendTextTurn(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        guard isOnline else {
            showNotice(Self.offlineNotice)
            return
        }
        discardVoiceDraft()
        dispatch(.textTurn(trimmed))
    }

    public func stopResponding() {
        dispatch(.stopResponding)
    }

    public func retryReply(turnId: String) {
        guard isOnline else {
            showNotice(Self.offlineNotice)
            return
        }
        dispatch(.retryReply(userTurnId: turnId))
    }

    public func retryAnalysis(turnId: String) {
        guard isOnline else {
            showNotice(Self.offlineNotice)
            return
        }
        dispatch(.retryAnalysis(turnId: turnId))
    }

    public func toggleTranslate(turnId: String) {
        if expandedTranslations.contains(turnId) {
            expandedTranslations.remove(turnId)
            return
        }
        guard let turn = flow.turns.first(where: { $0.id == turnId }), !turn.text.isBlank else { return }
        if let existing = turn.translation, !existing.isBlank {
            expandedTranslations.insert(turnId)
            return
        }
        guard isOnline else {
            showNotice(Self.offlineNotice)
            return
        }
        guard !loadingTranslations.contains(turnId) else { return }
        loadingTranslations.insert(turnId)
        translationTasks[turnId]?.cancel()
        translationTasks[turnId] = Task { [weak self] in
            guard let self else { return }
            defer {
                self.loadingTranslations.remove(turnId)
                self.translationTasks.removeValue(forKey: turnId)
            }
            guard let analyzer = await self.settingsController.analyzer(turnId: turnId) else {
                self.showNotice("请先在设置中配置对话模型")
                return
            }
            if let translated = await analyzer.translate(text: turn.text), !translated.isBlank {
                guard !Task.isCancelled else { return }
                self.expandedTranslations.insert(turnId)
                self.dispatch(.translationDone(turnId: turnId, translation: translated))
            } else if !Task.isCancelled {
                self.showNotice(Self.translateFailedNotice)
            }
        }
    }

    public func toggleSave(turnId: String) {
        guard let idx = flow.turns.firstIndex(where: { $0.id == turnId }) else { return }
        let target = flow.turns[idx]
        let nextSaved = !target.saved
        let updated = target.updating(saved: nextSaved)
        flow.turns[idx] = updated
        syncState()
        Task { [store] in
            await store.setSaved(turnId: turnId, saved: nextSaved)
        }
        if nextSaved {
            vocabController.saveFromTurn(updated)
        }
    }

    public func deleteTurn(turnId: String) {
        analysisTasks[turnId]?.cancel()
        analysisTasks.removeValue(forKey: turnId)
        translationTasks[turnId]?.cancel()
        translationTasks.removeValue(forKey: turnId)
        expandedTranslations.remove(turnId)
        loadingTranslations.remove(turnId)
        uplinkCache.remove(turnId: turnId)
        vocabController.clearTurnCache(turnId: turnId)
        playbackController.forgetTurnAudio(turnId: turnId)

        if case .responding(_, let echoId) = flow.phase, echoId == turnId {
            cancelInFlightNetwork()
            flow.phase = .idle
            flow.createdEchoTurnId = nil
        }

        flow.turns.removeAll { $0.id == turnId }
        if flow.failedReplyTurnId == turnId {
            flow.failedReplyTurnId = nil
        }
        syncState()
        Task { [store] in
            await store.deleteTurn(turnId: turnId)
        }
    }

    public func playTurn(_ turn: Turn) {
        playbackController.playTurnAudio(turn)
    }

    public func playTurn(turnId: String) {
        guard let turn = flow.turns.first(where: { $0.id == turnId }) else { return }
        playbackController.playTurnAudio(turn)
    }

    public func copyTurn(_ turn: Turn) {
        let text = turn.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        UIPasteboard.general.string = text
        showNotice("已复制")
    }

    public func speakText(_ text: String) {
        playbackController.speakText(text)
    }

    public func speakWord(_ word: String) {
        playbackController.speakWord(word)
    }

    public func speakCard(_ card: VocabCard) {
        playbackController.speakCard(card)
    }

    public func saveVocabFromTurn(_ turn: Turn) {
        vocabController.saveFromTurn(turn)
    }

    public func quickSaveChunk(_ chunk: String, turn: Turn? = nil) {
        vocabController.quickSaveChunk(chunk, from: turn)
    }

    public func removeVocab(word: String) {
        if let existing = vocabController.vocab.first(where: { $0.word.caseInsensitiveCompare(word) == .orderedSame }) {
            removeVocab(existing)
        } else {
            vocabController.remove(word: word)
        }
    }

    public func removeVocab(_ card: VocabCard) {
        vocabController.remove(word: card.word)
        noticeCenter.showAction("已移除「\(card.word)」", actionLabel: "撤销") { [weak self] in
            self?.vocabController.restore(card)
        }
    }

    public func restoreVocab(_ card: VocabCard) {
        vocabController.restore(card)
    }

    public func playbackSnapshot() -> PlaybackSnapshot {
        let streamingId: String?
        if case .responding(_, let echoId) = flow.phase {
            streamingId = echoId
        } else {
            streamingId = nil
        }
        return playbackController.playbackSnapshot(streamingTurnId: streamingId)
    }

    // MARK: - Sessions & Practice Modes

    public func startNewSession(
        mode: PracticeMode = .free,
        targetChunks: [VocabCard] = [],
        scriptText: String = ""
    ) {
        Task { [weak self] in
            guard let self else { return }
            await self.closeCurrentSegmentIfNonEmpty()
            self.resetStageState()
            self.practiceMode = mode
            self.practiceScriptText = scriptText.trimmingCharacters(in: .whitespacesAndNewlines)
            self.sessionName = ""
            if !targetChunks.isEmpty {
                self.activeTargetChunks = targetChunks
            } else if mode == .blindRecall || mode == .chunkDrill || mode == .ielts {
                let todayStart = startOfLocalDay(SessionStore.nowMs())
                self.activeTargetChunks = selectBlindTestChunks(cards: self.vocabController.vocab, todayStart: todayStart)
            } else {
                let todayStart = startOfLocalDay(SessionStore.nowMs())
                self.activeTargetChunks = selectRecallChunks(cards: self.vocabController.vocab, todayStart: todayStart)
            }
            self.beginFreshSegment()
            self.syncState()

            if modeOpeningPrompt(mode: mode, targetChunks: self.activeTargetChunks, scriptText: self.practiceScriptText) != nil {
                if self.isOnline {
                    self.dispatch(.requestOpening)
                } else {
                    self.showNotice(Self.offlineNotice)
                }
            }
        }
    }

    public func startNewSession(
        mode: PracticeMode,
        targetChunkWords: [String],
        scriptText: String = ""
    ) {
        let byWord = Dictionary(
            vocabController.vocab.map { ($0.word.lowercased(), $0) },
            uniquingKeysWith: { first, _ in first }
        )
        let cards = targetChunkWords
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .map { word -> VocabCard in
                byWord[word.lowercased()] ?? VocabCard(
                    id: word.lowercased(),
                    word: word,
                    phonetic: "",
                    meaning: "",
                    example: "",
                    highlight: word,
                    repeats: 1
                )
            }
        startNewSession(mode: mode, targetChunks: cards, scriptText: scriptText)
    }

    public func continueSession(_ record: SessionRecord) {
        Task { [weak self] in
            guard let self else { return }
            if self.ledger.currentId == record.id { return }
            await self.closeCurrentSegmentIfNonEmpty()
            self.resetStageState()

            let loadedTurns = await self.store.loadSessionTurns(sessionId: record.id)
            _ = self.ledger.adopt(id: record.id, startedAt: record.startedAt)
            self.practiceMode = record.mode
            self.sessionName = record.name
            self.practiceScriptText = ""
            self.activeTargetChunks = selectRecallChunks(
                cards: self.vocabController.vocab,
                todayStart: startOfLocalDay(SessionStore.nowMs())
            )
            self.flow = TurnFlowState(turns: loadedTurns)
            self.turnSeq = max(self.turnSeq, loadedTurns.map(\.seq).max() ?? 0)
            self.syncState()
        }
    }

    public func renameSession(id: String, name: String) {
        segmentController.renameSession(id: id, name: name)
        if ledger.currentId == id {
            sessionName = name.trimmingCharacters(in: .whitespacesAndNewlines)
            syncState()
        }
    }

    public func deleteSession(id: String) {
        deleteSessions(ids: [id])
    }

    public func deleteSessions(ids: [String]) {
        guard !ids.isEmpty else { return }
        if let activeId = ledger.currentId, ids.contains(activeId) {
            resetStageState()
            ledger.discard()
            practiceMode = .free
            sessionName = ""
            beginFreshSegment()
            syncState()
        }
        segmentController.deleteSessions(ids: ids)
    }

    // MARK: - Shadowing Practice (Rewrite Pronunciation Drill)

    public func startShadowPractice(targetText: String) {
        let trimmed = targetText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        guard isOnline else {
            showNotice(Self.offlineNotice)
            return
        }
        guard settingsController.assessor() != nil else {
            showNotice(Self.fillAssessorNotice)
            return
        }
        if !audioSession.hasRecordPermission {
            Task { [weak self] in
                _ = await self?.ensureMicPermission()
            }
            return
        }
        if flow.phase != .idle {
            stopResponding()
        }

        playbackController.stopAll()
        shadowTask?.cancel()
        shadowTask = nil
        shadowUplinkBuffer.drop()
        shadowTargetText = trimmed
        levels = Array(repeating: 0, count: Self.barCount)
        levelFrame += 1
        elapsedMs = 0

        let buffer = shadowUplinkBuffer
        let started = recorder.start(
            onFrame: { frame in buffer.append(samples: frame) },
            onLevel: { [weak self] level in
                Task { @MainActor [weak self] in self?.pushLevel(level) }
            },
            onInterrupted: { [weak self] cause in
                Task { @MainActor [weak self] in
                    self?.cancelShadowPractice()
                    self?.showNotice(cause.notice)
                }
            }
        )
        if started {
            shadowState = .recording(targetText: trimmed)
            startAuxiliaryRecordTimer(maxMs: 30_000) { [weak self] in
                self?.stopShadowPractice()
            }
        } else {
            shadowTargetText = nil
            showNotice((recorder.lastFailure ?? .device).notice)
        }
    }

    public func stopShadowPractice() {
        guard case .recording(let targetText) = shadowState else { return }
        recordTimerTask?.cancel()
        recordTimerTask = nil
        let preGain = recorder.peekLevels()
        shadowState = .assessing(targetText: targetText)

        shadowTask?.cancel()
        shadowTask = Task { [weak self] in
            guard let self else { return }
            let clip = await self.recorder.finish()
            let pcm = self.shadowUplinkBuffer.take()
            let pcmData = pcm.isEmpty ? (clip?.pcm16k ?? Data()) : pcm
            guard !Task.isCancelled else { return }

            guard !pcmData.isEmpty,
                  self.vad.hasSpeech(pcm16k: Pcm.bytesToShorts(pcmData), preGainLevels: preGain) else {
                self.shadowState = .idle
                self.showNotice(Self.noSpeechNotice)
                return
            }

            guard let assessor = self.settingsController.assessor() else {
                self.shadowState = .idle
                self.showNotice(Self.fillAssessorNotice)
                return
            }

            let outcome = await TurnReviewPipeline.assessPronunciation(
                pcm16k: pcmData,
                referenceText: targetText,
                assessor: assessor,
                locale: Self.assessorLocale
            )
            guard !Task.isCancelled else { return }
            if let review = outcome.review {
                self.shadowState = .result(targetText: targetText, review: review)
            } else {
                self.shadowState = .idle
                if let failure = outcome.failure {
                    self.showNotice(failure.notice)
                } else {
                    self.showNotice("跟读评测未返回分数，请重试")
                }
            }
        }
    }

    public func cancelShadowPractice() {
        shadowTask?.cancel()
        shadowTask = nil
        if case .recording = shadowState {
            recordTimerTask?.cancel()
            recordTimerTask = nil
            recorder.cancel()
        }
        shadowUplinkBuffer.drop()
        shadowTargetText = nil
        shadowState = .idle
        elapsedMs = 0
    }

    public func resetShadowPractice() {
        cancelShadowPractice()
    }

    // MARK: - Blind Test Practice (3-Step Scaffold Recall)

    public func startBlindTest(cards: [VocabCard]? = nil) {
        cancelBlindVoice()
        let pool = cards ?? vocabController.vocab
        let picked = selectBlindTestChunks(
            cards: pool,
            todayStart: startOfLocalDay(SessionStore.nowMs()),
            limit: MaxRecallChunks
        )
        guard !picked.isEmpty else {
            showNotice("生词本里暂无待复习语块")
            return
        }
        let items = picked.map { card in
            BlindTestItem(
                card: card,
                scenario: Self.defaultBlindScenario(card),
                contextHint: Self.defaultBlindContextHint(card),
                revealedStep: nil,
                outcome: .pending
            )
        }
        blindTestState = BlindTestState(items: items, currentIndex: 0, loading: false, finished: false)
    }

    public func revealNextBlindHint() {
        guard !blindTestState.finished,
              blindTestState.currentIndex < blindTestState.items.count else { return }
        var items = blindTestState.items
        let idx = blindTestState.currentIndex
        let current = items[idx]
        guard current.outcome == .pending else { return }

        let nextStep: ScaffoldStep
        switch current.revealedStep {
        case nil: nextStep = .context
        case .context: nextStep = .firstWord
        case .firstWord, .full: nextStep = .full
        }
        items[idx] = BlindTestItem(
            card: current.card,
            scenario: current.scenario,
            contextHint: current.contextHint,
            revealedStep: nextStep,
            outcome: current.outcome
        )
        blindTestState = BlindTestState(
            items: items,
            currentIndex: idx,
            loading: blindTestState.loading,
            finished: blindTestState.finished
        )
    }

    public func startBlindVoice() {
        guard !blindTestState.finished,
              blindTestState.currentIndex < blindTestState.items.count else { return }
        guard isOnline else {
            showNotice(Self.offlineNotice)
            return
        }
        if !audioSession.hasRecordPermission {
            Task { [weak self] in
                _ = await self?.ensureMicPermission()
            }
            return
        }
        playbackController.stopAll()
        blindTask?.cancel()
        blindTask = nil
        blindUplinkBuffer.drop()
        levels = Array(repeating: 0, count: Self.barCount)
        levelFrame += 1
        elapsedMs = 0

        let buffer = blindUplinkBuffer
        let started = recorder.start(
            onFrame: { frame in buffer.append(samples: frame) },
            onLevel: { [weak self] level in
                Task { @MainActor [weak self] in self?.pushLevel(level) }
            },
            onInterrupted: { [weak self] cause in
                Task { @MainActor [weak self] in
                    self?.cancelBlindVoice()
                    self?.showNotice(cause.notice)
                }
            }
        )
        if started {
            blindRecording = true
            startAuxiliaryRecordTimer(maxMs: 30_000) { [weak self] in
                self?.stopBlindVoice()
            }
        } else {
            showNotice((recorder.lastFailure ?? .device).notice)
        }
    }

    public func stopBlindVoice() {
        guard blindRecording else { return }
        recordTimerTask?.cancel()
        recordTimerTask = nil
        blindRecording = false
        blindTranscribing = true
        let preGain = recorder.peekLevels()

        blindTask?.cancel()
        blindTask = Task { [weak self] in
            guard let self else { return }
            defer { self.blindTranscribing = false }
            let clip = await self.recorder.finish()
            let pcm = self.blindUplinkBuffer.take()
            let pcmData = pcm.isEmpty ? (clip?.pcm16k ?? Data()) : pcm
            guard !Task.isCancelled else { return }

            guard !pcmData.isEmpty,
                  self.vad.hasSpeech(pcm16k: Pcm.bytesToShorts(pcmData), preGainLevels: preGain) else {
                self.showNotice(Self.noSpeechNotice)
                return
            }

            guard let transcriber = self.settingsController.transcriber() else {
                self.showNotice("请先在设置中配置语音识别")
                return
            }
            let ogg = (clip?.oggData.isEmpty == false) ? clip?.oggData : nil
            switch await transcriber.transcribe(RecordedAudio(pcm16k: pcmData, oggOpus: ogg)) {
            case .done(let text):
                guard !Task.isCancelled else { return }
                self.submitBlindTextAnswer(text)
            case .empty:
                self.showNotice("没有听清，请重说")
            case .failed(let notice):
                if !notice.isBlank { self.showNotice(notice) }
            }
        }
    }

    public func cancelBlindVoice() {
        blindTask?.cancel()
        blindTask = nil
        if blindRecording {
            recordTimerTask?.cancel()
            recordTimerTask = nil
            recorder.cancel()
        }
        blindUplinkBuffer.drop()
        blindRecording = false
        blindTranscribing = false
        elapsedMs = 0
    }

    public func submitBlindTextAnswer(_ rawText: String) {
        let text = rawText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty,
              !blindTestState.finished,
              blindTestState.currentIndex < blindTestState.items.count else { return }

        var items = blindTestState.items
        let idx = blindTestState.currentIndex
        let current = items[idx]
        let matched = containsChunk(text: text, chunk: current.card.word)

        if matched {
            let outcome: BlindOutcome
            let mastery: VocabMastery
            switch current.revealedStep {
            case nil:
                outcome = .active
                mastery = .mastered
            case .context, .firstWord:
                outcome = .hinted
                mastery = .prompted
            case .full:
                outcome = .missed
                mastery = .prompted
            }
            items[idx] = BlindTestItem(
                card: current.card,
                scenario: current.scenario,
                contextHint: current.contextHint,
                revealedStep: .full,
                outcome: outcome
            )
            blindTestState = BlindTestState(
                items: items,
                currentIndex: idx,
                loading: false,
                finished: false
            )
            vocabController.recordRecall(word: current.card.word, mastery: mastery)
        } else if current.revealedStep == .full {
            items[idx] = BlindTestItem(
                card: current.card,
                scenario: current.scenario,
                contextHint: current.contextHint,
                revealedStep: .full,
                outcome: .missed
            )
            blindTestState = BlindTestState(
                items: items,
                currentIndex: idx,
                loading: false,
                finished: false
            )
        } else {
            revealNextBlindHint()
            showNotice("再试试，已展开下一级提示")
        }
    }

    public func nextBlindItem() {
        guard !blindTestState.items.isEmpty else { return }
        cancelBlindVoice()
        var items = blindTestState.items
        let idx = blindTestState.currentIndex
        if idx < items.count && items[idx].outcome == .pending {
            let current = items[idx]
            items[idx] = BlindTestItem(
                card: current.card,
                scenario: current.scenario,
                contextHint: current.contextHint,
                revealedStep: .full,
                outcome: .missed
            )
        }
        let nextIdx = idx + 1
        if nextIdx >= items.count {
            blindTestState = BlindTestState(items: items, currentIndex: idx, loading: false, finished: true)
        } else {
            blindTestState = BlindTestState(items: items, currentIndex: nextIdx, loading: false, finished: false)
        }
    }

    public func finishBlindTest() {
        cancelBlindVoice()
        blindTestState = BlindTestState()
    }

    // MARK: - Hosted Account, StoreKit 2, Settings, Feedback & Lifecycle

    @discardableResult
    public func sendHostedOtp(email: String) async -> Bool {
        await hostedAccount.sendOtp(email: email)
    }

    @discardableResult
    public func verifyHostedOtp(email: String, code: String) async -> Bool {
        await hostedAccount.verifyOtp(email: email, code: code)
    }

    @discardableResult
    public func signInWithApple() async -> Bool {
        await hostedAccount.signInWithApple()
    }

    public func loadStoreProducts() async {
        await hostedAccount.loadStoreProducts()
    }

    @discardableResult
    public func purchaseAppleSubscription(productId: String) async -> Bool {
        await hostedAccount.purchaseSubscription(productId: productId)
    }

    @discardableResult
    public func retryPendingAppleSettlement(manual: Bool = true) async -> Bool {
        await hostedAccount.retryPendingSettlement(manual: manual)
    }

    @discardableResult
    public func restoreApplePurchases() async -> Bool {
        await hostedAccount.restorePurchases()
    }

    public func onOfferCodeRedeemed() {
        hostedAccount.onOfferCodeRedeemed()
    }

    public func onManageSubscriptionsDismissed() {
        hostedAccount.onManageSubscriptionsDismissed()
    }

    public func toggleHostedEnabled(_ enabled: Bool) {
        hostedAccount.toggleEnabled(enabled)
    }

    public func selectHostedVoice(_ voiceId: String) {
        hostedAccount.selectVoice(voiceId)
    }

    public func logoutHosted() async {
        await hostedAccount.logout()
    }

    @discardableResult
    public func deleteHostedAccount() async -> Bool {
        await hostedAccount.deleteAccount()
    }

    public func refreshHostedAccount(silent: Bool = false) async {
        await hostedAccount.refreshAccount(silent: silent)
    }

    public func consumeTopupSuccess() {
        hostedAccount.consumeTopupSuccess()
    }

    public func onForegroundResume() {
        hostedAccount.onForegroundResume()
        if settings.hosted.enabled {
            Task { [weak self] in
                await self?.settingsController.maybeFlushTelemetry()
            }
        }
        settingsController.refreshDailyMemory(lexiconProfile: lexiconProfile)
    }

    public func persistOnBackground() {
        cancelShadowPractice()
        cancelBlindVoice()
        playbackController.stopPlayback()
        if case .recording = flow.phase {
            onRecordHold(true)
        } else {
            playbackController.stopPreview()
            audioSession.deactivate()
        }
        guard let segment = ledger.current, !flow.turns.isEmpty else { return }
        let filled = playbackController.fillAudioPaths(in: flow.turns)
        flow.turns = filled
        syncState()

        let storeRef = store
        let mode = practiceMode
        Task { [weak self] in
            for turn in filled {
                await storeRef.updateTurn(turn)
            }
            _ = await storeRef.closeSession(id: segment.id, startedAt: segment.startedAt, mode: mode)
            await self?.segmentController.refreshCheckIn()
        }
    }

    public func updateSettings(_ transform: (AppSettings) -> AppSettings) {
        settingsController.updateSettings(transform)
    }

    public func savePrompt(_ text: String) {
        settingsController.savePrompt(text)
    }

    public func resetPrompt() {
        settingsController.resetPrompt()
    }

    public func updateMemory(_ text: String) {
        settingsController.updateMemory(text)
    }

    public func resetMemory() {
        settingsController.resetMemory()
    }

    public func saveAsr(_ vendor: AsrVendor, values: [String: String]) {
        settingsController.saveAsr(vendor, values: values)
    }

    public func selectAsr(_ vendor: AsrVendor) {
        settingsController.selectAsr(vendor)
    }

    public func clearAsr(_ vendor: AsrVendor) {
        settingsController.clearAsr(vendor)
    }

    public func saveAnalysis(
        providerId: String,
        apiKey: String,
        model: String,
        endpoint: String = "",
        authKind: AuthKind? = nil,
        authName: String = "",
        authPrefix: String = ""
    ) {
        settingsController.saveAnalysis(
            providerId: providerId,
            apiKey: apiKey,
            model: model,
            endpoint: endpoint,
            authKind: authKind,
            authName: authName,
            authPrefix: authPrefix
        )
    }

    public func selectAnalysis(_ providerId: String) {
        settingsController.selectAnalysis(providerId)
    }

    public func selectAnalysisModel(_ providerId: String, modelId: String) {
        settingsController.selectAnalysisModel(providerId, modelId: modelId)
    }

    public func setAnalysisThinking(_ enabled: Bool) {
        settingsController.setAnalysisThinking(enabled)
    }

    public func clearAnalysis(_ providerId: String) {
        settingsController.clearAnalysis(providerId)
    }

    public func saveTts(_ vendor: TtsVendor, values: [String: String], voice: String? = nil) {
        settingsController.saveTts(vendor, values: values, voice: voice)
    }

    public func selectTts(_ vendor: TtsVendor) {
        settingsController.selectTts(vendor)
    }

    public func selectTtsVoice(_ vendor: TtsVendor, voiceId: String) {
        settingsController.selectTtsVoice(vendor, voiceId: voiceId)
    }

    public func clearTts(_ vendor: TtsVendor) {
        settingsController.clearTts(vendor)
    }

    public func saveAssessor(_ provider: AssessorProvider, values: [String: String]) {
        settingsController.saveAssessor(provider, values: values)
    }

    public func selectAssessor(_ provider: AssessorProvider) {
        settingsController.selectAssessor(provider)
    }

    public func clearAssessor(_ provider: AssessorProvider) {
        settingsController.clearAssessor(provider)
    }

    @discardableResult
    public func loadModels(providerId: String) async -> [TextModel] {
        await settingsController.loadModels(providerId: providerId)
    }

    @discardableResult
    public func refreshModels(
        providerId: String,
        apiKey: String? = nil,
        endpoint: String? = nil,
        auth: AuthSpec? = nil
    ) async -> [TextModel] {
        await settingsController.refreshModels(
            providerId: providerId,
            apiKey: apiKey,
            endpoint: endpoint,
            auth: auth
        )
    }

    @discardableResult
    public func probeProvider(_ group: ProviderGroup) async -> ProbeResult {
        await settingsController.probeProvider(group)
    }

    public func checkForUpdates() async -> UpdateCheckResult {
        await settingsController.checkForUpdates()
    }

    public func submitFeedback(
        message: String,
        contact: String = "",
        attachDiagLog: Bool = true
    ) async -> FeedbackResult {
        await settingsController.submitFeedback(message: message, contact: contact, attachDiagLog: attachDiagLog)
    }

    @discardableResult
    public func uploadDiagLog(reason: String = "manual") async -> Bool {
        await settingsController.uploadDiagLog(reason: reason)
    }

    public func completeOnboarding() {
        settingsController.completeOnboarding()
    }

    public func showNotice(_ message: String) {
        noticeCenter.show(message)
    }

    public func showActionNotice(
        _ message: String,
        actionLabel: String,
        durationMs: Int64 = 5_000,
        onAction: @escaping @MainActor @Sendable () -> Void
    ) {
        noticeCenter.showAction(message, actionLabel: actionLabel, durationMs: durationMs, onAction: onAction)
    }

    public func dismissNotice(id: Int64? = nil) {
        noticeCenter.dismiss(id: id)
    }

    public func triggerNoticeAction(id: Int64) {
        noticeCenter.triggerAction(id: id)
    }

    // MARK: - TurnFlow Dispatch & Effect Execution

    private func dispatch(_ event: TurnEvent) {
        // 非增量事件到达前先把已攒下的流式文本刷出，确保顺序与归属绝对一致
        if case .assistantDelta = event {
            // direct pass
        } else if let pending = transcriptBuffer.drain() {
            applyReduction(.assistantDelta(echoTurnId: pending.turnId, delta: pending.delta))
        }
        applyReduction(event)
    }

    private func applyReduction(_ event: TurnEvent) {
        let reduction = TurnFlow.reduce(
            state: flow,
            event: event,
            nowMs: SessionStore.nowMs(),
            nextId: { [weak self] prefix in
                self?.newTurnId(prefix) ?? "\(prefix)-\(UUID().uuidString.prefix(8))"
            }
        )

        var nextState = reduction.state
        let currentSessionId = ledger.currentId
        nextState.turns = nextState.turns
            .stampingArrival(next: { [weak self] in self?.nextTurnSeq() ?? SessionStore.nowMs() })
            .map { turn in
                var resolved = turn
                if resolved.sessionId == nil, let currentSessionId {
                    resolved = resolved.updating(sessionId: .some(currentSessionId))
                }
                return resolved
            }

        // 若是语音草稿发送出来的用户轮，把已录音频时长先贴回用户轮次
        if let draft = pendingDraftForNextTextTurn,
           case .textTurn = event,
           let lastUserIdx = nextState.turns.lastIndex(where: { $0.speaker == .user }) {
            let userTurn = nextState.turns[lastUserIdx]
            nextState.turns[lastUserIdx] = userTurn.updating(durationMs: draft.durationMs)
            uplinkCache.put(turnId: userTurn.id, pcm16k: draft.pcm16k)
            pendingDraftForNextTextTurn = nil
            Task { [weak self] in
                guard let self else { return }
                if let path = await self.playbackController.writeTurnAudio(turnId: userTurn.id, pcm16k: draft.pcm16k) {
                    self.handleAudioPathPersisted(turnId: userTurn.id, path: path)
                }
            }
        }

        flow = nextState
        if !nextState.turns.isEmpty {
            ledger.touch()
        }
        syncState()

        for effect in reduction.effects {
            runEffect(effect)
        }
    }

    private func runEffect(_ effect: TurnEffect) {
        switch effect {
        case .startCapture(let turnId):
            startVoiceCapture(turnId: turnId)

        case .abortCapture:
            cancelCaptureJobs()
            recorder.cancel()
            uplinkBuffer.drop()
            pendingRecording = nil
            elapsedMs = 0

        case .transcribe(let turnId):
            startTranscribe(turnId: turnId)

        case .requestReply(let userTurnId, let echoTurnId):
            startReply(userTurnId: userTurnId, echoTurnId: echoTurnId)

        case .cancelInFlight:
            cancelInFlightNetwork()

        case .stopPlayback:
            playbackController.stopPlayback()

        case .persist(let turn, let isNew):
            let resolvedTurn = flow.turns.first(where: { $0.id == turn.id }) ?? turn
            Task { [store] in
                if isNew {
                    await store.insertTurn(resolvedTurn)
                } else {
                    _ = await store.updateTurn(resolvedTurn)
                }
            }
            if isNew && resolvedTurn.speaker == .user {
                handleUserTurnLanded(resolvedTurn)
            }

        case .delete(let turnId):
            uplinkCache.remove(turnId: turnId)
            playbackController.forgetTurnAudio(turnId: turnId)
            Task { [store] in
                await store.deleteTurn(turnId: turnId)
            }

        case .analyze(let turnId, let text):
            startTurnAnalysis(turnId: turnId, text: text)

        case .learnVocab(let turnId, let cards):
            vocabController.addFromTurn(turnId: turnId, cards: cards)

        case .notify(let message):
            showNotice(message)
        }
    }

    // MARK: - Capture, Transcribe, Reply & Analysis Pipelines

    private func startVoiceCapture(turnId: String) {
        cancelCaptureJobs()
        playbackController.stopAll()
        uplinkBuffer.drop()
        levels = Array(repeating: 0, count: Self.barCount)
        levelFrame += 1
        elapsedMs = 0
        recordingHeld = false

        let buffer = uplinkBuffer
        let started = recorder.start(
            onFrame: { frame in buffer.append(samples: frame) },
            onLevel: { [weak self] level in
                Task { @MainActor [weak self] in self?.pushLevel(level) }
            },
            onInterrupted: { [weak self] cause in
                Task { @MainActor [weak self] in
                    self?.dispatch(.captureFailed(cause))
                }
            }
        )
        if !started {
            dispatch(.captureFailed(recorder.lastFailure ?? .device))
            return
        }
        startRecordTimer()
        _ = turnId
    }

    private func startRecordTimer() {
        recordTimerTask?.cancel()
        recordTimerTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: Self.recordTickNs)
                guard let self, case .recording = self.flow.phase, !self.recordingHeld else { return }
                self.elapsedMs += 100
            }
        }
    }

    private func startAuxiliaryRecordTimer(maxMs: Int64, onLimit: @escaping @MainActor () -> Void) {
        recordTimerTask?.cancel()
        recordTimerTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: Self.recordTickNs)
                guard let self else { return }
                let shadowActive: Bool = {
                    if case .recording = self.shadowState { return true }
                    return false
                }()
                guard shadowActive || self.blindRecording else { return }
                self.elapsedMs += 100
                if self.elapsedMs >= maxMs {
                    onLimit()
                    return
                }
            }
        }
    }

    private func startTranscribe(turnId: String) {
        guard let rec = pendingRecording, rec.turnId == turnId else {
            dispatch(.transcribeFailed(userTurnId: turnId, notice: ProviderFault.asrFailed))
            return
        }
        pendingRecording = nil
        uplinkCache.put(turnId: turnId, pcm16k: rec.pcm16k)

        guard let transcriber = settingsController.transcriber(turnId: turnId) else {
            dispatch(.transcribeFailed(userTurnId: turnId, notice: "请先在设置中配置语音识别"))
            return
        }

        transcribeTask?.cancel()
        transcribeTask = Task { [weak self] in
            guard let self else { return }
            let start = Date()
            async let savedPath = self.playbackController.writeTurnAudio(turnId: turnId, pcm16k: rec.pcm16k)
            let outcome = await transcriber.transcribe(RecordedAudio(pcm16k: rec.pcm16k, oggOpus: rec.oggOpus))
            let path = await savedPath
            guard !Task.isCancelled else { return }

            let ms = max(0, Int64(Date().timeIntervalSince(start) * 1_000))
            switch outcome {
            case .done(let text):
                Telemetry.recordTiming(stage: "asr", durationMs: ms, ok: true)
                self.dispatch(.transcribed(userTurnId: turnId, text: text, audioPath: path, durationMs: rec.durationMs))
            case .empty:
                Telemetry.recordTiming(stage: "asr", durationMs: ms, ok: false, errorKind: "empty")
                self.dispatch(.transcribed(userTurnId: turnId, text: "", audioPath: path, durationMs: rec.durationMs))
            case .failed(let notice):
                Telemetry.recordTiming(stage: "asr", durationMs: ms, ok: false, errorKind: "failed")
                self.dispatch(.transcribeFailed(userTurnId: turnId, notice: notice))
            }
        }
    }

    private func startReply(userTurnId: String?, echoTurnId: String) {
        replyTask?.cancel()
        transcriptFlushTask?.cancel()
        transcriptBuffer.reset()

        let historySnapshot = buildReplyHistory(userTurnId: userTurnId)
        let promptSnapshot = buildRuntimeSystemPrompt()

        replyTask = Task { [weak self] in
            guard let self else { return }
            guard let analyzer = await self.settingsController.analyzer(turnId: echoTurnId) else {
                self.dispatch(.replyFailed(userTurnId: userTurnId, echoTurnId: echoTurnId, notice: "请先在设置中配置对话模型"))
                return
            }

            let synthesizer = self.settingsController.synthesizer(turnId: echoTurnId)
            if let synthesizer {
                self.playbackController.startTtsStream(turnId: echoTurnId, synthesizer: synthesizer) { [weak self] notice in
                    self?.showNotice(notice)
                }
            }

            self.startTranscriptFlusher()
            let start = Date()
            let outcome = await analyzer.streamReply(systemPrompt: promptSnapshot, history: historySnapshot) { [weak self] delta in
                guard !delta.isEmpty else { return }
                await MainActor.run { [weak self] in
                    guard let self else { return }
                    if let handed = self.transcriptBuffer.hold(chunk: delta, turnId: echoTurnId) {
                        self.applyReduction(.assistantDelta(echoTurnId: handed.turnId, delta: handed.delta))
                    }
                }
                if synthesizer != nil {
                    await self?.playbackController.pushTtsDelta(delta)
                }
            }

            self.transcriptFlushTask?.cancel()
            self.transcriptFlushTask = nil
            if let flushed = self.transcriptBuffer.drain() {
                self.applyReduction(.assistantDelta(echoTurnId: flushed.turnId, delta: flushed.delta))
            }

            guard !Task.isCancelled else { return }
            let ms = max(0, Int64(Date().timeIntervalSince(start) * 1_000))
            switch outcome {
            case .done:
                Telemetry.recordTiming(stage: "reply", durationMs: ms, ok: true)
                self.dispatch(.replyComplete(echoTurnId: echoTurnId))
                if synthesizer != nil {
                    await self.playbackController.finishTtsStream()
                }
            case .failed(let notice):
                Telemetry.recordTiming(stage: "reply", durationMs: ms, ok: false, errorKind: "failed")
                let hasPartialText = self.flow.turns.first(where: { $0.id == echoTurnId }).map { !$0.text.isBlank } ?? false
                if synthesizer != nil {
                    if hasPartialText {
                        await self.playbackController.finishTtsStream()
                    } else {
                        self.playbackController.stopPlayback()
                    }
                }
                self.dispatch(.replyFailed(userTurnId: userTurnId, echoTurnId: echoTurnId, notice: notice))
            }
        }
    }

    private func startTurnAnalysis(turnId: String, text: String) {
        let context = previousAssistantText(turns: flow.turns, userTurnId: turnId)
        let pcm16k = uplinkCache.get(turnId: turnId)
        let academic = hasAcademicIntent(rolePrompt: settings.prompt, memory: memoryText)

        analysisTasks[turnId]?.cancel()
        analysisTasks[turnId] = Task { [weak self] in
            guard let self else { return }
            defer { self.analysisTasks.removeValue(forKey: turnId) }
            guard let analyzer = await self.settingsController.analyzer(turnId: turnId) else {
                self.dispatch(.analysisFailed(turnId: turnId))
                return
            }
            let assessor = self.settingsController.assessor(turnId: turnId)
            let outcome = await TurnReviewPipeline.evaluateTurn(
                text: text,
                turnId: turnId,
                context: context,
                pcm16k: pcm16k,
                analyzer: analyzer,
                assessor: assessor,
                locale: Self.assessorLocale,
                lexicon: self.lexicon,
                academicIntent: academic
            )
            guard !Task.isCancelled else { return }

            if let review = outcome.review {
                switch analysisRoute(turns: self.flow.turns, turnId: turnId) {
                case .flow:
                    self.dispatch(.analysisDone(turnId: turnId, review: review, vocab: outcome.vocab))
                case .store:
                    _ = await self.store.saveReview(turnId: turnId, review: review)
                    if !outcome.vocab.isEmpty {
                        self.vocabController.addFromTurn(turnId: turnId, cards: outcome.vocab)
                    }
                }
                if let pronFail = outcome.pronunciationFailure {
                    self.showNotice(pronFail.notice)
                }
            } else {
                if analysisRoute(turns: self.flow.turns, turnId: turnId) == .flow {
                    self.dispatch(.analysisFailed(turnId: turnId))
                }
                if let notice = outcome.analysisFailureNotice, !notice.isBlank {
                    self.showNotice(notice)
                }
            }
        }
    }

    // MARK: - Helpers

    private func buildRuntimeSystemPrompt() -> String {
        let role = settings.prompt
        let memory = memoryText
        let modeBlock: String
        let expansionBlock: String

        if practiceMode != .free {
            modeBlock = modePromptBlock(
                mode: practiceMode,
                targetChunks: activeTargetChunks,
                scriptText: practiceScriptText
            )
            expansionBlock = ""
        } else {
            modeBlock = recallPromptBlock(chunks: activeTargetChunks, blindTest: false)
            let academic = hasAcademicIntent(rolePrompt: role, memory: memory)
            let recentEcho = flow.turns.filter { $0.speaker == .echo }.suffix(4).map(\.text)
            let seed = Int64(ledger.current?.startedAt ?? 0) ^ Int64(flow.turns.count)
            let candidates = lexicon.selectExpansionWords(
                profile: lexiconProfile,
                savedVocab: vocabController.vocab,
                recentAssistantTurns: recentEcho,
                academicIntent: academic,
                limit: MaxRecallChunks,
                seed: seed
            )
            expansionBlock = expansionPromptBlock(words: candidates, profile: lexiconProfile, academicIntent: academic)
        }

        return systemPromptOf(
            rolePrompt: role,
            memory: memory,
            recallBlock: modeBlock,
            expansionBlock: expansionBlock
        )
    }

    private func buildReplyHistory(userTurnId: String?) -> [DialogueMessage] {
        var messages = dialogueHistoryUpTo(turns: flow.turns, userTurnId: userTurnId)
        if userTurnId == nil,
           let opening = modeOpeningPrompt(mode: practiceMode, targetChunks: activeTargetChunks, scriptText: practiceScriptText) {
            messages.append(DialogueMessage(role: "user", content: opening))
        }
        return messages
    }

    private func handleUserTurnLanded(_ turn: Turn) {
        lexiconProfile = lexicon.extend(lexiconProfile, userText: turn.text)

        guard !activeTargetChunks.isEmpty else { return }
        let priorAssistant = flow.turns
            .prefix { $0.id != turn.id }
            .filter { $0.speaker == .echo }
            .map(\.text)
        let recalled = detectRecalledChunks(
            userText: turn.text,
            targetChunks: activeTargetChunks,
            priorAssistantTurns: priorAssistant
        )
        for (word, mastery) in recalled {
            vocabController.recordRecall(word: word, mastery: mastery)
        }
    }

    private func handleAudioPathPersisted(turnId: String, path: String) {
        guard let idx = flow.turns.firstIndex(where: { $0.id == turnId }) else { return }
        let updated = flow.turns[idx].updating(audioPath: .some(path))
        flow.turns[idx] = updated
        syncState()
        Task { [store] in
            _ = await store.updateTurn(updated)
        }
    }

    private func startTranscriptFlusher() {
        transcriptFlushTask?.cancel()
        transcriptFlushTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: Self.transcriptFlushNs)
                guard let self else { return }
                if let drained = self.transcriptBuffer.drain() {
                    self.applyReduction(.assistantDelta(echoTurnId: drained.turnId, delta: drained.delta))
                }
            }
        }
    }

    private func syncState() {
        let uiPhase: ChatPhase
        var streamingId: String?
        var streamingText = ""

        switch flow.phase {
        case .idle:
            uiPhase = playbackController.playingTurnId != nil ? .speaking : .idle
        case .recording:
            uiPhase = .recording
        case .transcribing:
            uiPhase = .transcribing
        case .responding(_, let echoId):
            streamingId = echoId
            if let echo = flow.turns.first(where: { $0.id == echoId }), !echo.text.isEmpty {
                streamingText = echo.text
                uiPhase = .speaking
            } else {
                uiPhase = .thinking
            }
        }

        state = ChatUiState(
            phase: uiPhase,
            turns: flow.turns,
            streamingTurnId: streamingId,
            streamingText: streamingText,
            cancelArmed: flow.cancelArmed,
            failedReplyTurnId: flow.failedReplyTurnId,
            sessionId: ledger.currentId,
            sessionName: sessionName,
            practiceMode: practiceMode,
            targetChunks: activeTargetChunks.map(\.word),
            voiceDraft: state.voiceDraft
        )
    }

    private func pushLevel(_ level: Float) {
        if levels.count != Self.barCount {
            levels = Array(repeating: 0, count: Self.barCount)
        }
        for i in 0..<(Self.barCount - 1) {
            levels[i] = levels[i + 1]
        }
        levels[Self.barCount - 1] = level
        levelFrame += 1
    }

    private func settleSilentTurn() {
        recorder.cancel()
        playbackController.stopPreview()
        uplinkBuffer.drop()
        pendingRecording = nil
        elapsedMs = 0
        dispatch(.silentTurn)
        showNotice(Self.noSpeechNotice)
    }

    private func cancelCaptureJobs() {
        recordTimerTask?.cancel()
        recordTimerTask = nil
        recordingHeld = false
    }

    private func cancelInFlightNetwork() {
        transcribeTask?.cancel()
        transcribeTask = nil
        replyTask?.cancel()
        replyTask = nil
        transcriptFlushTask?.cancel()
        transcriptFlushTask = nil
        transcriptBuffer.reset()
        playbackController.cancelActiveTtsStream()
    }

    private func resetStageState() {
        cancelShadowPractice()
        cancelBlindVoice()
        discardVoiceDraft()
        cancelCaptureJobs()
        cancelInFlightNetwork()
        recorder.cancel()
        playbackController.stopAll()
        playbackController.clearRecordedTurns()
        translationTasks.values.forEach { $0.cancel() }
        translationTasks.removeAll()
        expandedTranslations.removeAll()
        loadingTranslations.removeAll()
        flow = TurnFlowState()
        elapsedMs = 0
    }

    private func beginFreshSegment() {
        _ = ledger.begin()
        syncState()
    }

    private func closeCurrentSegmentIfNonEmpty() async {
        guard let ended = ledger.closeIfOpen() else { return }
        guard !flow.turns.isEmpty else { return }
        let filled = playbackController.fillAudioPaths(in: flow.turns)
        flow.turns = filled
        for turn in filled {
            _ = await store.updateTurn(turn)
        }
        let activeAnalyzer = await settingsController.analyzer()
        _ = await segmentController.closeAndRecord(
            segment: ended,
            mode: practiceMode,
            turns: filled,
            analyzer: activeAnalyzer
        )
    }

    private func startIdleWatcher() {
        idleWatchTask?.cancel()
        idleWatchTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: UInt64(IdleCut.checkMs) * 1_000_000)
                guard let self else { return }
                let recording: Bool
                if case .recording = self.flow.phase {
                    recording = true
                } else {
                    recording = false
                }
                guard !self.flow.turns.isEmpty, self.ledger.idleDue(recording: recording) else { continue }
                await self.closeCurrentSegmentIfNonEmpty()
                self.resetStageState()
                self.practiceMode = .free
                self.sessionName = ""
                self.beginFreshSegment()
            }
        }
    }

    private func bootstrapAsync() {
        Task { [weak self] in
            guard let self else { return }
            await self.settingsController.loadInitial()
            await self.hostedAccount.loadStoreProducts()
            if self.settings.hosted.signedIn {
                await self.hostedAccount.refreshAccount(silent: true)
                await self.hostedAccount.reconcileOnBootstrap()
            }
            let cards = await self.vocabController.loadNow()
            self.activeTargetChunks = selectRecallChunks(
                cards: cards,
                todayStart: startOfLocalDay(SessionStore.nowMs())
            )
            let userTexts = await self.store.loadUserTexts()
            self.lexiconProfile = self.lexicon.diagnose(userTexts)
            self.syncState()

            let activeAnalyzer = await self.settingsController.analyzer()
            self.segmentController.backfillUnnamed(analyzer: activeAnalyzer, maxCount: 3)
            self.settingsController.refreshDailyMemory(lexiconProfile: self.lexiconProfile)
        }
    }

    private func bindSubControllers() {
        let forward: () -> Void = { [weak self] in
            self?.objectWillChange.send()
        }
        noticeCenter.objectWillChange.sink { _ in forward() }.store(in: &cancellables)
        settingsController.objectWillChange.sink { _ in forward() }.store(in: &cancellables)
        hostedAccount.objectWillChange.sink { _ in forward() }.store(in: &cancellables)
        vocabController.objectWillChange.sink { _ in forward() }.store(in: &cancellables)
        segmentController.objectWillChange.sink { _ in forward() }.store(in: &cancellables)
        playbackController.objectWillChange.sink { [weak self] _ in
            guard let self else { return }
            self.objectWillChange.send()
            self.syncState()
        }.store(in: &cancellables)
    }

    private func bindNetworkAndAuth() {
        networkMonitor.$isOnline
            .receive(on: RunLoop.main)
            .sink { [weak self] online in
                guard let self else { return }
                let wasOffline = !self.isOnline
                self.isOnline = online
                if wasOffline && online {
                    self.hostedAccount.onNetworkRestored()
                }
            }
            .store(in: &cancellables)

        VocaNet.setUnauthorizedHandler { [weak self] tokenSnapshot in
            Task { @MainActor [weak self] in
                self?.hostedAccount.handleUnauthorized(tokenSnapshot: tokenSnapshot)
            }
        }
    }

    private func newTurnId(_ prefix: String) -> String {
        idCounter += 1
        let ts = Int64(Date().timeIntervalSince1970 * 1_000_000)
        return "\(prefix)-\(ts)-\(idCounter)"
    }

    private func nextTurnSeq() -> Int64 {
        let maxExisting = flow.turns.map(\.seq).max() ?? 0
        turnSeq = max(turnSeq, maxExisting)
        turnSeq = max(turnSeq + 1, SessionStore.nowMs())
        return turnSeq
    }

    private static func defaultBlindScenario(_ card: VocabCard) -> String {
        let meaning = card.meaning.trimmingCharacters(in: .whitespacesAndNewlines)
        let masked: String
        if !card.example.isBlank {
            let escaped = NSRegularExpression.escapedPattern(for: card.word)
            masked = card.example.replacingOccurrences(
                of: escaped,
                with: "_____",
                options: [.regularExpression, .caseInsensitive]
            )
        } else {
            masked = ""
        }
        if !meaning.isEmpty {
            return "How would you naturally say “\(meaning)” in English right now?"
        }
        if !masked.isEmpty {
            return "Complete this sentence naturally: \(masked)"
        }
        return "Use the target expression naturally in a short sentence about your day."
    }

    private static func defaultBlindContextHint(_ card: VocabCard) -> String {
        let meaning = card.meaning.trimmingCharacters(in: .whitespacesAndNewlines)
        if !meaning.isEmpty { return meaning }
        if !card.register.isBlank { return "常用\(card.register)表达" }
        return "想想最近对话里遇到的地道搭配"
    }
}
