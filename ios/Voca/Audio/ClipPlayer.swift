import AVFoundation
import Foundation

/// 暂停态与语音草稿的本地试听播放器：
/// 直接以原生 `AVAudioPlayer` 播放 WAV 封头的 16 kHz PCM 缓冲，绕开 iOS 对 OGG 容器解码的兼容性短板，
/// 原生支持精准拖动 `seek(progress:)` 与暂停/恢复。
public final class ClipPlayer: @unchecked Sendable {
    private static let tag = "ClipPlayer"

    private let audioSession: AudioSessionManager
    private let lock = NSLock()
    private var player: AVAudioPlayer?
    private var loadedKey: String?
    private var interruptionToken: UUID?
    private var routeToken: UUID?

    public init(audioSession: AudioSessionManager = .shared) {
        self.audioSession = audioSession
        self.interruptionToken = audioSession.addInterruptionObserver { [weak self] event in
            if case .began = event {
                self?.pause()
            }
        }
        self.routeToken = audioSession.addRouteChangeObserver { [weak self] event in
            if case .oldDeviceUnavailable = event {
                self?.pause()
            }
        }
    }

    deinit {
        if let token = interruptionToken {
            audioSession.removeInterruptionObserver(token)
        }
        if let token = routeToken {
            audioSession.removeRouteChangeObserver(token)
        }
        release()
    }

    /// 使用 16 kHz PCM 数据准备试听（同一 key 重复准备时仅复位到开头）。
    @discardableResult
    public func prepare(pcm16k: Data, key: String? = nil) -> Bool {
        guard !pcm16k.isEmpty else { return false }
        let wav = Pcm.wavBytes(pcm: pcm16k, sampleRate: Pcm.uplinkRate, channels: 1)
        return prepare(wavData: wav, key: key ?? "pcm-\(pcm16k.count)")
    }

    /// 使用完整 WAV 数据准备试听。
    @discardableResult
    public func prepare(wavData: Data, key: String? = nil) -> Bool {
        guard !wavData.isEmpty else { return false }
        let cacheKey = key ?? "wav-\(wavData.count)"
        return lock.withLock {
            if loadedKey != cacheKey || player == nil {
                releaseLocked()
                do {
                    let created = try AVAudioPlayer(data: wavData, fileTypeHint: AVFileType.wav.rawValue)
                    created.prepareToPlay()
                    player = created
                    loadedKey = cacheKey
                } catch {
                    DiagLog.w(Self.tag, "prepare wav failed", error: error)
                    return false
                }
            }
            guard let current = player else { return false }
            if !current.isPlaying {
                current.currentTime = 0
            }
            return true
        }
    }

    @discardableResult
    public func start() -> Bool {
        lock.withLock {
            guard let current = player else { return false }
            try? audioSession.configureForPlayback()
            return current.play()
        }
    }

    public func pause() {
        lock.withLock {
            player?.pause()
        }
    }

    public func seek(progress: Double) {
        let clamped = max(0.0, min(1.0, progress))
        lock.withLock {
            guard let current = player, current.duration > 0 else { return }
            current.currentTime = current.duration * clamped
        }
    }

    public func isPlaying() -> Bool {
        lock.withLock { player?.isPlaying ?? false }
    }

    public func progress() -> Double {
        lock.withLock {
            guard let current = player, current.duration > 0 else { return 0 }
            return max(0.0, min(1.0, current.currentTime / current.duration))
        }
    }

    public func release() {
        lock.withLock { releaseLocked() }
    }

    private func releaseLocked() {
        player?.stop()
        player = nil
        loadedKey = nil
    }
}
