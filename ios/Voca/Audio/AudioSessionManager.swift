import AVFoundation
import Foundation

public enum AudioSessionInterruption: Sendable {
    case began
    case ended(shouldResume: Bool)
}

public enum AudioRouteChangeEvent: Sendable {
    case oldDeviceUnavailable
    case newDeviceAvailable
    case categoryChange
    case other
}

/// 集中管理 iOS `AVAudioSession` 路由、权限与系统打断监听：
/// 采集期切 `.measurement` 绕开系统 AGC/降噪（避免压扁语块评测声学特征），播放期切 `.default` 保证清晰外放。
public final class AudioSessionManager: @unchecked Sendable {
    public static let shared = AudioSessionManager()

    private static let tag = "AudioSessionManager"
    private let lock = NSLock()
    private var interruptionObservers: [UUID: @Sendable (AudioSessionInterruption) -> Void] = [:]
    private var routeObservers: [UUID: @Sendable (AudioRouteChangeEvent) -> Void] = [:]
    private var notificationTokens: [NSObjectProtocol] = []
    private var currentCategory: AVAudioSession.Category?
    private var currentMode: AVAudioSession.Mode?
    private var sessionActive: Bool = false

    public init() {
        registerNotifications()
    }

    deinit {
        for token in notificationTokens {
            NotificationCenter.default.removeObserver(token)
        }
    }

    public var hasRecordPermission: Bool {
        AVAudioApplication.shared.recordPermission == .granted
    }

    public var isRecordPermissionDenied: Bool {
        AVAudioApplication.shared.recordPermission == .denied
    }

    public func requestRecordPermission() async -> Bool {
        let status = AVAudioApplication.shared.recordPermission
        switch status {
        case .granted:
            return true
        case .denied:
            return false
        case .undetermined:
            return await AVAudioApplication.requestRecordPermission()
        @unknown default:
            return false
        }
    }

    /// 采集配置：`.playAndRecord` + `.measurement` + 扬声器外放与蓝牙 HFP/A2DP，首选 48 kHz / 20 ms 缓冲。
    public func configureForCapture() throws {
        try configure(
            category: .playAndRecord,
            mode: .measurement,
            options: [.defaultToSpeaker, .allowBluetoothHFP, .allowBluetoothA2DP],
            preferredSampleRate: 48_000,
            ioBufferDuration: 0.02
        )
    }

    /// 播放配置：切到 `.playback` + `.spokenAudio`，蓝牙耳机走高清 A2DP 而非窄带 HFP，同时熄灭系统麦克风指示点。
    public func configureForPlayback() throws {
        try configure(
            category: .playback,
            mode: .spokenAudio,
            options: [],
            preferredSampleRate: 48_000,
            ioBufferDuration: 0.02
        )
    }

    public func deactivate() {
        let wasActive = lock.withLock { () -> Bool in
            let prev = sessionActive
            currentCategory = nil
            currentMode = nil
            sessionActive = false
            return prev
        }
        guard wasActive else { return }
        do {
            try AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        } catch {
            DiagLog.w(Self.tag, "deactivate failed", error: error)
        }
    }

    @discardableResult
    public func addInterruptionObserver(_ handler: @escaping @Sendable (AudioSessionInterruption) -> Void) -> UUID {
        let id = UUID()
        lock.lock()
        interruptionObservers[id] = handler
        lock.unlock()
        return id
    }

    public func removeInterruptionObserver(_ id: UUID) {
        lock.lock()
        interruptionObservers.removeValue(forKey: id)
        lock.unlock()
    }

    @discardableResult
    public func addRouteChangeObserver(_ handler: @escaping @Sendable (AudioRouteChangeEvent) -> Void) -> UUID {
        let id = UUID()
        lock.lock()
        routeObservers[id] = handler
        lock.unlock()
        return id
    }

    public func removeRouteChangeObserver(_ id: UUID) {
        lock.lock()
        routeObservers.removeValue(forKey: id)
        lock.unlock()
    }

    private func configure(
        category: AVAudioSession.Category,
        mode: AVAudioSession.Mode,
        options: AVAudioSession.CategoryOptions,
        preferredSampleRate: Double,
        ioBufferDuration: TimeInterval
    ) throws {
        let alreadyReady = lock.withLock {
            sessionActive && currentCategory == category && currentMode == mode
        }
        if alreadyReady { return }

        let session = AVAudioSession.sharedInstance()
        try session.setCategory(category, mode: mode, options: options)
        try? session.setPreferredSampleRate(preferredSampleRate)
        try? session.setPreferredIOBufferDuration(ioBufferDuration)
        try session.setActive(true)
        lock.withLock {
            currentCategory = category
            currentMode = mode
            sessionActive = true
        }
    }

    private func registerNotifications() {
        let nc = NotificationCenter.default
        let intToken = nc.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: AVAudioSession.sharedInstance(),
            queue: nil
        ) { [weak self] notification in
            guard let self,
                  let info = notification.userInfo,
                  let rawType = info[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: rawType) else {
                return
            }
            let event: AudioSessionInterruption
            switch type {
            case .began:
                self.lock.withLock { self.sessionActive = false }
                event = .began
            case .ended:
                let rawOpts = info[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
                let opts = AVAudioSession.InterruptionOptions(rawValue: rawOpts)
                event = .ended(shouldResume: opts.contains(.shouldResume))
            @unknown default:
                return
            }
            let handlers = self.lock.withLock { Array(self.interruptionObservers.values) }
            for handler in handlers { handler(event) }
        }

        let routeToken = nc.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: AVAudioSession.sharedInstance(),
            queue: nil
        ) { [weak self] notification in
            guard let self,
                  let info = notification.userInfo,
                  let rawReason = info[AVAudioSessionRouteChangeReasonKey] as? UInt,
                  let reason = AVAudioSession.RouteChangeReason(rawValue: rawReason) else {
                return
            }
            let event: AudioRouteChangeEvent
            switch reason {
            case .oldDeviceUnavailable:
                event = .oldDeviceUnavailable
            case .newDeviceAvailable:
                event = .newDeviceAvailable
            case .categoryChange:
                event = .categoryChange
            default:
                event = .other
            }
            let handlers = self.lock.withLock { Array(self.routeObservers.values) }
            for handler in handlers { handler(event) }
        }

        notificationTokens = [intToken, routeToken]
    }
}
