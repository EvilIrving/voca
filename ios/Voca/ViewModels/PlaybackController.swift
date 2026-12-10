import Combine
import Foundation

/// 已删轮次的音频写入闸门：防止在途 TTS 音频块在用户删除该轮后又把残留文件写回磁盘。
public final class AudioGate: @unchecked Sendable {
    private let lock = NSLock()
    private var blockedIds = Set<String>()

    public init() {}

    public func block(_ turnId: String) {
        lock.withLock { _ = blockedIds.insert(turnId) }
    }

    public func isBlocked(_ turnId: String) -> Bool {
        lock.withLock { blockedIds.contains(turnId) }
    }

    public func clear() {
        lock.withLock { blockedIds.removeAll() }
    }
}

/// 统一管理下行流式合成播放、历史轮次复听、生词/改写句单次朗读与暂停录音试听。
@MainActor
public final class PlaybackController: ObservableObject {
    private static let tag = "PlaybackController"
    private static let finishPollNs: UInt64 = 100_000_000   // 100 ms
    private static let stallWatchdogMs: Int64 = 600         // 600 ms
    private static let previewPollNs: UInt64 = 50_000_000   // 50 ms
    private static let finishToleranceMs: Int64 = 80

    @Published public private(set) var playingTurnId: String?
    @Published public private(set) var playbackSessionId: Int64 = 0
    @Published public private(set) var voicePreview: VoicePreview?

    public let audioPlayer: AudioPlayer
    public let clipPlayer: ClipPlayer
    public let audioStore: TurnAudioStore
    public let audioGate = AudioGate()

    private let ttsSpeaker: TtsSpeaker
    private let onNotice: @MainActor (String) -> Void
    private let onAudioPathPersisted: @MainActor (String, String) -> Void

    private var streamGen: Int64 = 0
    private var activeStream: ActiveTtsStream?
    private var recordedTurnIds = Set<String>()
    private var finishWatchTask: Task<Void, Never>?
    private var singleShotTask: Task<Void, Never>?
    private var previewPollTask: Task<Void, Never>?

    public init(
        audioPlayer: AudioPlayer = AudioPlayer(),
        clipPlayer: ClipPlayer = ClipPlayer(),
        audioStore: TurnAudioStore,
        settings: @escaping @Sendable () -> AppSettings,
        onHostedCredits: @escaping @Sendable (Int64) -> Void = { _ in },
        onNotice: @escaping @MainActor (String) -> Void = { _ in },
        onAudioPathPersisted: @escaping @MainActor (String, String) -> Void = { _, _ in }
    ) {
        self.audioPlayer = audioPlayer
        self.clipPlayer = clipPlayer
        self.audioStore = audioStore
        self.ttsSpeaker = TtsSpeaker(player: audioPlayer, settings: settings, onHostedCredits: onHostedCredits)
        self.onNotice = onNotice
        self.onAudioPathPersisted = onAudioPathPersisted
    }

    // MARK: - Streaming TTS Lifecycle

    /// 启动新一轮流式语音合成：立即中断旧播放、建立新代次并把 24 kHz PCM 边播边写盘。
    public func startTtsStream(
        turnId: String,
        synthesizer: SpeechSynthesizer,
        onFailure: @escaping @MainActor (String) -> Void = { _ in }
    ) {
        stopPlayback()
        stopPreview()

        streamGen += 1
        let gen = streamGen
        playbackSessionId = gen
        playingTurnId = turnId
        audioPlayer.beginSource()

        let streamState = ActiveTtsStream(turnId: turnId, gen: gen)
        let gate = audioGate
        let player = audioPlayer
        let store = audioStore

        let session = synthesizer.openStream { [weak self] pcm in
            guard !pcm.isEmpty else { return }
            if gate.isBlocked(turnId) || streamState.isCancelled { return }
            streamState.addBytes(pcm.count)
            player.enqueue(pcm: pcm)
            await store.append(turnId: turnId, pcm: pcm)
            await MainActor.run { [weak self] in
                guard let self, self.streamGen == gen else { return }
                self.recordedTurnIds.insert(turnId)
            }
        }
        streamState.attachSession(session)
        streamState.onFailure = onFailure
        activeStream = streamState

        startFinishWatchdog(gen: gen, turnId: turnId)
    }

    public func pushTtsDelta(_ delta: String) async {
        guard !delta.isEmpty, let stream = activeStream, !stream.isCancelled else { return }
        await stream.pushText(delta)
    }

    /// 文本流结束后冲刷并关闭合成会话；若写出有效音频，通知上层回填 `audioPath`。
    public func finishTtsStream() async {
        guard let stream = activeStream else { return }
        let gen = stream.gen
        let turnId = stream.turnId
        let result = await stream.finish()
        stream.markStreamingEnded()

        guard streamGen == gen else { return }
        if case .failed(let notice) = result, !notice.isBlank {
            stream.onFailure?(notice)
            if stream.bytesWritten == 0 {
                stopPlayback()
                return
            }
        }

        if stream.bytesWritten > 0 && !audioGate.isBlocked(turnId) {
            let path = audioStore.path(for: turnId)
            onAudioPathPersisted(turnId, path)
        } else if stream.bytesWritten == 0 {
            if playingTurnId == turnId {
                playingTurnId = nil
            }
            finishWatchTask?.cancel()
            finishWatchTask = nil
        }
    }

    public func cancelActiveTtsStream() {
        activeStream?.cancel()
        activeStream = nil
    }

    // MARK: - Turn Replay & Single-Shot Speech

    /// 点击气泡朗读：再次点同一轮立即止播；优先播本地已缓存的 24 kHz PCM，缺失时对助教轮次按需合成并落盘。
    public func playTurnAudio(_ turn: Turn) {
        if playingTurnId == turn.id {
            stopPlayback()
            return
        }
        stopPlayback()
        stopPreview()

        streamGen += 1
        let gen = streamGen
        playbackSessionId = gen
        playingTurnId = turn.id

        singleShotTask = Task { [weak self] in
            guard let self else { return }
            if let local = await self.loadLocalPcm(turnId: turn.id, audioPath: turn.audioPath) {
                guard self.streamGen == gen, !Task.isCancelled else { return }
                self.playLocalPcm(turnId: turn.id, gen: gen, pcm24k: local)
                return
            }

            guard turn.speaker == .echo, !turn.text.isBlank else {
                if self.streamGen == gen {
                    self.playingTurnId = nil
                    self.onNotice("暂无可播放录音")
                }
                return
            }

            let gate = self.audioGate
            let store = self.audioStore
            let received = PlaybackReceiptFlag()
            let outcome = await self.ttsSpeaker.speak(text: turn.text) { pcm in
                guard !pcm.isEmpty, !gate.isBlocked(turn.id) else { return }
                received.mark()
                await store.append(turnId: turn.id, pcm: pcm)
            }

            guard self.streamGen == gen, !Task.isCancelled else { return }
            switch outcome {
            case .played:
                if received.value && !gate.isBlocked(turn.id) {
                    self.recordedTurnIds.insert(turn.id)
                    self.onAudioPathPersisted(turn.id, store.path(for: turn.id))
                }
                self.startFinishWatchdog(gen: gen, turnId: turn.id)
            case .unconfigured:
                self.playingTurnId = nil
                self.onNotice("请先在设置中配置语音合成")
            case .failed(let notice):
                self.playingTurnId = nil
                if !notice.isBlank { self.onNotice(notice) }
            }
        }
    }

    public func speakText(_ text: String, key: String? = nil) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let tagKey = key ?? "tts:\(trimmed.hashValue)"
        if playingTurnId == tagKey {
            stopPlayback()
            return
        }
        stopPlayback()
        stopPreview()

        streamGen += 1
        let gen = streamGen
        playbackSessionId = gen
        playingTurnId = tagKey

        singleShotTask = Task { [weak self] in
            guard let self else { return }
            let outcome = await self.ttsSpeaker.speak(text: trimmed)
            guard self.streamGen == gen, !Task.isCancelled else { return }
            switch outcome {
            case .played:
                self.startFinishWatchdog(gen: gen, turnId: tagKey)
            case .unconfigured:
                self.playingTurnId = nil
                self.onNotice("请先在设置中配置语音合成")
            case .failed(let notice):
                self.playingTurnId = nil
                if !notice.isBlank { self.onNotice(notice) }
            }
        }
    }

    public func speakWord(_ word: String) {
        speakText(word, key: "word:\(word.lowercased())")
    }

    public func speakCard(_ card: VocabCard) {
        let example = card.example.trimmingCharacters(in: .whitespacesAndNewlines)
        let spoken = example.isEmpty ? card.word : example
        speakText(spoken, key: "vocab:\(card.id)")
    }

    // MARK: - Paused Recording & Voice Draft Preview

    public func showPreview(clip: VoiceClip) {
        stopPlayback()
        stopPreview()
        let prepared = clipPlayer.prepare(pcm16k: clip.pcm16k, key: clip.path)
        if !prepared {
            DiagLog.w(Self.tag, "prepare clip preview failed", fields: ["bytes": clip.pcm16k.count])
        }
        voicePreview = VoicePreview(
            durationMs: max(0, clip.durationMs),
            progress: 0,
            playing: false,
            waveform: clip.waveform
        )
    }

    public func togglePreview() {
        guard let current = voicePreview else { return }
        if current.playing {
            clipPlayer.pause()
            previewPollTask?.cancel()
            previewPollTask = nil
            voicePreview = VoicePreview(
                durationMs: current.durationMs,
                progress: clipPlayer.progress(),
                playing: false,
                waveform: current.waveform
            )
        } else {
            stopPlayback()
            if current.progress >= 0.99 {
                clipPlayer.seek(progress: 0)
            }
            guard clipPlayer.start() else { return }
            voicePreview = VoicePreview(
                durationMs: current.durationMs,
                progress: clipPlayer.progress(),
                playing: true,
                waveform: current.waveform
            )
            startPreviewPolling()
        }
    }

    public func seekPreview(progress: Double) {
        let clamped = max(0.0, min(1.0, progress))
        clipPlayer.seek(progress: clamped)
        guard let current = voicePreview else { return }
        voicePreview = VoicePreview(
            durationMs: current.durationMs,
            progress: clamped,
            playing: current.playing,
            waveform: current.waveform
        )
    }

    public func stopPreview() {
        previewPollTask?.cancel()
        previewPollTask = nil
        clipPlayer.release()
        voicePreview = nil
    }

    // MARK: - Stop, Audio Persistence & Snapshot

    public func stopPlayback() {
        streamGen += 1
        finishWatchTask?.cancel()
        finishWatchTask = nil
        singleShotTask?.cancel()
        singleShotTask = nil
        cancelActiveTtsStream()
        audioPlayer.stop()
        playingTurnId = nil
    }

    public func stopAll() {
        stopPlayback()
        stopPreview()
    }

    public func release() {
        stopAll()
    }

    /// 把用户 16 kHz 上行录音升采样到 24 kHz 落盘，供后续点击用户气泡复听。
    @discardableResult
    public func writeTurnAudio(turnId: String, pcm16k: Data) async -> String? {
        guard !pcm16k.isEmpty, !audioGate.isBlocked(turnId) else { return nil }
        let pcm24k = Pcm.uplinkBytesToDownlink(pcm16k)
        guard let path = await audioStore.write(turnId: turnId, pcm: pcm24k) else { return nil }
        recordedTurnIds.insert(turnId)
        return path
    }

    public func resolveAudioPath(turnId: String) -> String? {
        let path = audioStore.path(for: turnId)
        return FileManager.default.fileExists(atPath: path) ? path : nil
    }

    /// 退出或切会话前补齐在本次会话期间写盘但尚未回写到 `Turn.audioPath` 的路径。
    public func fillAudioPaths(in turns: [Turn]) -> [Turn] {
        turns.map { turn in
            guard turn.audioPath == nil, recordedTurnIds.contains(turn.id),
                  let path = resolveAudioPath(turnId: turn.id) else {
                return turn
            }
            return turn.updating(audioPath: .some(path))
        }
    }

    public func clearRecordedTurns() {
        recordedTurnIds.removeAll()
    }

    public func forgetTurnAudio(turnId: String) {
        audioGate.block(turnId)
        recordedTurnIds.remove(turnId)
        if playingTurnId == turnId {
            stopPlayback()
        }
        let store = audioStore
        Task.detached(priority: .utility) {
            await store.delete(turnId: turnId)
        }
    }

    public func playbackSnapshot(streamingTurnId: String? = nil) -> PlaybackSnapshot {
        let isStreamingAudio: Bool
        if let stream = activeStream, stream.isStreaming {
            isStreamingAudio = (streamingTurnId == nil || stream.turnId == streamingTurnId)
        } else {
            isStreamingAudio = false
        }
        if let snap = audioPlayer.snapshot(audioStreaming: isStreamingAudio) {
            return snap
        }
        return PlaybackSnapshot(
            playedMs: 0,
            enqueuedMs: 0,
            audioStreaming: isStreamingAudio,
            active: playingTurnId != nil
        )
    }

    // MARK: - Private Helpers

    private func loadLocalPcm(turnId: String, audioPath: String?) async -> Data? {
        if let stored = await audioStore.read(turnId: turnId), !stored.isEmpty {
            return stored
        }
        if let path = audioPath, !path.isBlank,
           FileManager.default.fileExists(atPath: path),
           let data = try? Data(contentsOf: URL(fileURLWithPath: path)),
           !data.isEmpty {
            return Pcm.extractWavPcm(data) ?? data
        }
        return nil
    }

    private func playLocalPcm(turnId: String, gen: Int64, pcm24k: Data) {
        audioPlayer.beginSource()
        audioPlayer.enqueue(pcm: pcm24k)
        startFinishWatchdog(gen: gen, turnId: turnId)
    }

    private func startFinishWatchdog(gen: Int64, turnId: String) {
        finishWatchTask?.cancel()
        finishWatchTask = Task { [weak self] in
            var lastPlayedMs: Int64 = -1
            var stallMs: Int64 = 0
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: Self.finishPollNs)
                guard let self, self.streamGen == gen else { return }

                let stillStreaming = (self.activeStream?.gen == gen) && (self.activeStream?.isStreaming == true)
                let snap = self.audioPlayer.snapshot(audioStreaming: stillStreaming)

                if stillStreaming {
                    lastPlayedMs = snap?.playedMs ?? -1
                    stallMs = 0
                    continue
                }

                guard let snap, snap.active else {
                    if self.playingTurnId == turnId {
                        self.playingTurnId = nil
                    }
                    return
                }

                if snap.enqueuedMs <= 0 {
                    self.audioPlayer.stop()
                    if self.playingTurnId == turnId { self.playingTurnId = nil }
                    return
                }

                if snap.playedMs >= max(0, snap.enqueuedMs - Self.finishToleranceMs) {
                    self.audioPlayer.stop()
                    if self.playingTurnId == turnId { self.playingTurnId = nil }
                    return
                }

                if snap.playedMs == lastPlayedMs {
                    stallMs += 100
                    if stallMs >= Self.stallWatchdogMs {
                        self.audioPlayer.stop()
                        if self.playingTurnId == turnId { self.playingTurnId = nil }
                        return
                    }
                } else {
                    lastPlayedMs = snap.playedMs
                    stallMs = 0
                }
            }
        }
    }

    private func startPreviewPolling() {
        previewPollTask?.cancel()
        previewPollTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: Self.previewPollNs)
                guard let self, let current = self.voicePreview else { return }
                let playing = self.clipPlayer.isPlaying()
                let progress = playing ? self.clipPlayer.progress() : 0
                self.voicePreview = VoicePreview(
                    durationMs: current.durationMs,
                    progress: progress,
                    playing: playing,
                    waveform: current.waveform
                )
                if !playing {
                    self.clipPlayer.seek(progress: 0)
                    return
                }
            }
        }
    }
}

/// 单次流式 TTS 会话的并发安全包装器。
private final class ActiveTtsStream: @unchecked Sendable {
    let turnId: String
    let gen: Int64
    var onFailure: (@MainActor (String) -> Void)?

    private let lock = NSLock()
    private var session: StreamingTtsSession?
    private var streaming: Bool = true
    private var cancelled: Bool = false
    private var writtenBytes: Int64 = 0

    init(turnId: String, gen: Int64) {
        self.turnId = turnId
        self.gen = gen
    }

    var isStreaming: Bool {
        lock.withLock { streaming && !cancelled }
    }

    var isCancelled: Bool {
        lock.withLock { cancelled }
    }

    var bytesWritten: Int64 {
        lock.withLock { writtenBytes }
    }

    func attachSession(_ s: StreamingTtsSession) {
        let shouldCancel: Bool = lock.withLock {
            session = s
            return cancelled
        }
        if shouldCancel {
            s.cancel()
        }
    }

    func addBytes(_ count: Int) {
        lock.withLock { writtenBytes += Int64(count) }
    }

    func markStreamingEnded() {
        lock.withLock { streaming = false }
    }

    func pushText(_ delta: String) async {
        let s: StreamingTtsSession? = lock.withLock { cancelled ? nil : session }
        await s?.pushText(delta)
    }

    func finish() async -> TtsResult {
        let s: StreamingTtsSession? = lock.withLock { cancelled ? nil : session }
        guard let s else { return .done }
        return await s.finish()
    }

    func cancel() {
        let s: StreamingTtsSession? = lock.withLock {
            cancelled = true
            streaming = false
            let current = session
            session = nil
            return current
        }
        s?.cancel()
    }
}

private final class PlaybackReceiptFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var flag = false

    func mark() {
        lock.withLock { flag = true }
    }

    var value: Bool {
        lock.withLock { flag }
    }
}
