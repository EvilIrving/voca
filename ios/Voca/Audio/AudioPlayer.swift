import AVFoundation
import Foundation

/// 下行 24 kHz 单声道 PCM16 流式播放器（`AVAudioEngine` + `AVAudioPlayerNode`）：
/// 持有单调递增代次 `sessionId`，`stop()`/`flush()` 瞬间止播并归零计数，杜绝旧代尾音与竞态；
/// `snapshot()` 直接读取硬件 `playerTime` 并夹紧到 `[0, enqueuedFrames]`，供卡拉 OK 字幕对齐与播完检测使用。
public final class AudioPlayer: @unchecked Sendable {
    public static let sampleRate: Int = 24_000
    private static let tag = "AudioPlayer"

    private let audioSession: AudioSessionManager
    private let lock = NSLock()
    private let engine = AVAudioEngine()
    private let playerNode = AVAudioPlayerNode()
    private let playbackFormat: AVAudioFormat

    private var graphAttached: Bool = false
    private var sessionId: UInt64 = 0
    private var active: Bool = false
    private var enqueuedFrames: Int64 = 0
    private var aligner = PcmByteAligner()
    private var interruptionToken: UUID?
    private var routeToken: UUID?
    private var configChangeToken: NSObjectProtocol?
    private var pausedByInterruption: Bool = false

    public init(audioSession: AudioSessionManager = .shared) {
        self.audioSession = audioSession
        self.playbackFormat = AVAudioFormat(
            commonFormat: .pcmFormatFloat32,
            sampleRate: Double(Self.sampleRate),
            channels: 1,
            interleaved: false
        )!
        registerObservers()
    }

    deinit {
        if let token = interruptionToken {
            audioSession.removeInterruptionObserver(token)
        }
        if let token = routeToken {
            audioSession.removeRouteChangeObserver(token)
        }
        if let token = configChangeToken {
            NotificationCenter.default.removeObserver(token)
        }
        stop()
    }

    /// 开启新一轮音源：重置代次、清零计数并停掉上一轮残留缓冲，使硬件播放头从 0 起步。
    public func beginSource() {
        lock.lock()
        sessionId &+= 1
        enqueuedFrames = 0
        aligner.reset()
        active = true
        if playerNode.isPlaying {
            playerNode.stop()
        }
        lock.unlock()
    }

    /// 投递 24 kHz 单声道 16 位小端 PCM 字节流（内部自动处理跨分块奇数字节对齐）。
    public func enqueue(pcm: Data) {
        guard !pcm.isEmpty else { return }

        lock.lock()
        let aligned = aligner.align(pcm)
        guard !aligned.isEmpty else {
            lock.unlock()
            return
        }
        let frameCount = aligned.count / 2
        guard frameCount > 0,
              let buffer = makeFloatBuffer(fromPcm16: aligned, frameCount: frameCount) else {
            lock.unlock()
            return
        }

        if !ensureEngineRunningLocked() {
            lock.unlock()
            return
        }
        active = true
        enqueuedFrames += Int64(frameCount)
        let token = sessionId
        playerNode.scheduleBuffer(buffer) { [weak self] in
            guard let self else { return }
            self.lock.lock()
            let same = (self.sessionId == token)
            self.lock.unlock()
            _ = same
        }
        if !playerNode.isPlaying {
            playerNode.play()
        }
        lock.unlock()
    }

    /// 返回当前播放会话的硬件已播时长与已入队时长；未在播时返回 nil。
    public func snapshot(audioStreaming: Bool = false) -> PlaybackSnapshot? {
        lock.lock()
        defer { lock.unlock() }
        guard active else { return nil }
        guard enqueuedFrames > 0 else {
            return PlaybackSnapshot(playedMs: 0, enqueuedMs: 0, audioStreaming: audioStreaming, active: true)
        }
        let playedFrames: Int64
        if let nodeTime = playerNode.lastRenderTime,
           let playerTime = playerNode.playerTime(forNodeTime: nodeTime) {
            playedFrames = max(0, min(enqueuedFrames, playerTime.sampleTime))
        } else {
            playedFrames = 0
        }
        let playedMs = playedFrames * 1_000 / Int64(Self.sampleRate)
        let enqueuedMs = enqueuedFrames * 1_000 / Int64(Self.sampleRate)
        return PlaybackSnapshot(
            playedMs: playedMs,
            enqueuedMs: enqueuedMs,
            audioStreaming: audioStreaming,
            active: true
        )
    }

    public func progress() -> Float? {
        guard let snap = snapshot() else { return nil }
        if snap.enqueuedMs <= 0 { return 0 }
        return max(0, min(1, Float(snap.playedMs) / Float(snap.enqueuedMs)))
    }

    /// 停止并丢弃所有未播缓冲，推进代次号。
    public func stop() {
        lock.lock()
        sessionId &+= 1
        active = false
        enqueuedFrames = 0
        aligner.reset()
        if graphAttached {
            playerNode.stop()
        }
        if engine.isRunning {
            engine.pause()
        }
        lock.unlock()
    }

    public func flush() {
        stop()
    }

    // MARK: - Private helpers

    private func ensureEngineRunningLocked() -> Bool {
        if !graphAttached {
            engine.attach(playerNode)
            engine.connect(playerNode, to: engine.mainMixerNode, format: playbackFormat)
            graphAttached = true
        }
        if !engine.isRunning {
            do {
                try audioSession.configureForPlayback()
                engine.prepare()
                try engine.start()
            } catch {
                DiagLog.w(Self.tag, "start playback engine failed", error: error)
                return false
            }
        }
        return true
    }

    private func makeFloatBuffer(fromPcm16 data: Data, frameCount: Int) -> AVAudioPCMBuffer? {
        guard let buffer = AVAudioPCMBuffer(
            pcmFormat: playbackFormat,
            frameCapacity: AVAudioFrameCount(frameCount)
        ),
              let dst = buffer.floatChannelData?[0] else {
            return nil
        }
        buffer.frameLength = AVAudioFrameCount(frameCount)
        let invScale: Float = 1.0 / 32_768.0
        data.withUnsafeBytes { raw in
            let bytes = raw.bindMemory(to: UInt8.self)
            for i in 0..<frameCount {
                let low = UInt16(bytes[i * 2])
                let high = UInt16(bytes[i * 2 + 1]) << 8
                let sample = Int16(bitPattern: low | high)
                dst[i] = Float(sample) * invScale
            }
        }
        return buffer
    }

    private func registerObservers() {
        interruptionToken = audioSession.addInterruptionObserver { [weak self] event in
            guard let self else { return }
            self.lock.lock()
            defer { self.lock.unlock() }
            guard self.active, self.graphAttached else { return }
            switch event {
            case .began:
                self.pausedByInterruption = true
                self.playerNode.pause()
            case .ended(let shouldResume):
                self.pausedByInterruption = false
                if shouldResume {
                    try? self.audioSession.configureForPlayback()
                    try? self.engine.start()
                    self.playerNode.play()
                } else {
                    self.sessionId &+= 1
                    self.active = false
                    self.enqueuedFrames = 0
                    self.aligner.reset()
                    self.playerNode.stop()
                    if self.engine.isRunning {
                        self.engine.pause()
                    }
                }
            }
        }

        // 拔掉或断开蓝牙耳机时按 iOS 习惯立即止播，不把语音突然切到手机外放。
        routeToken = audioSession.addRouteChangeObserver { [weak self] event in
            guard let self, case .oldDeviceUnavailable = event else { return }
            self.stop()
        }

        configChangeToken = NotificationCenter.default.addObserver(
            forName: .AVAudioEngineConfigurationChange,
            object: engine,
            queue: nil
        ) { [weak self] _ in
            guard let self else { return }
            self.lock.lock()
            defer { self.lock.unlock() }
            guard self.active, self.graphAttached, !self.pausedByInterruption else { return }
            DiagLog.i(Self.tag, "audio engine configuration changed, rebuilding output graph")
            self.engine.connect(self.playerNode, to: self.engine.mainMixerNode, format: self.playbackFormat)
            do {
                try self.audioSession.configureForPlayback()
                self.engine.prepare()
                try self.engine.start()
                if !self.playerNode.isPlaying {
                    self.playerNode.play()
                }
            } catch {
                DiagLog.w(Self.tag, "restart playback engine after config change failed", error: error)
                self.active = false
            }
        }
    }
}
