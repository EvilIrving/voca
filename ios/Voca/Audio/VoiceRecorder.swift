import AVFoundation
import Foundation

/// 一段语音消息的采集与编码：
/// 通过 `AVAudioEngine` 采集输入并转换到 48 kHz 单声道 PCM16（960 采样 / 20 ms 帧），
/// 先计算增益前 RMS 与实时电平表（-55..-20 dBFS，0.6 起振 / 0.15 衰减），再经 `InputGain` 调平，
/// 同步输出三路产物：100 ms 波形桶、CoreAudio Opus + `OggOpusWriter`（`Caches/voice/<uuid>.ogg`）、
/// 以及 `Resampler` 降采样后的 16 kHz PCM16（320 采样 / 20 ms 上行帧与预览缓冲）。
public final class VoiceRecorder: @unchecked Sendable {
    public static let directoryName = "voice"
    public static let sampleRate: Int = 48_000
    public static let frameMs: Int = 20
    public static let frameSamples: Int = sampleRate * frameMs / 1_000 // 960
    public static let uplinkSamples: Int = 16_000 * frameMs / 1_000    // 320
    public static let waveformSamples: Int = sampleRate / 10           // 4800 (100 ms)
    public static let defaultOrphanAgeMs: Int64 = 10 * 60 * 1_000

    private static let dbFloor: Double = 55.0
    private static let dbSpan: Double = 35.0
    private static let attack: Float = 0.6
    private static let release: Float = 0.15
    private static let tag = "VoiceRecorder"

    private static let activeLock = NSLock()
    private static weak var activeRecorder: VoiceRecorder?

    public static func isCapturing() -> Bool {
        activeLock.withLock { activeRecorder?.isRunning ?? false }
    }

    private final class CaptureSession {
        let fileURL: URL
        let fileHandle: FileHandle
        var writer: OggOpusWriter!
        let encoder: OpusEncoder?
        let resampler = Resampler()
        let gain = InputGain()

        var oggBytes = Data()
        var pcm16kBytes = Data()
        var fedSamples: Int64 = 0
        var encodedGranule: Int64 = 0
        var broken: Bool = false
        var inputLevels: [Float] = []
        var waveformRms: [Float] = []
        var windowSquares: Double = 0
        var windowCount: Int = 0
        var pending48k: [Int16] = []

        init(fileURL: URL, fileHandle: FileHandle, encoder: OpusEncoder?) {
            self.fileURL = fileURL
            self.fileHandle = fileHandle
            self.encoder = encoder
            self.encodedGranule = Int64(encoder?.preSkip ?? 0)
        }
    }

    private let audioSession: AudioSessionManager
    private let lock = NSLock()
    private let processQueue = DispatchQueue(label: "cain.com.voca.recorder", qos: .userInteractive)

    private var engine: AVAudioEngine?
    private var tapConverter: AVAudioConverter?
    private var tapInputFormat: AVAudioFormat?
    private var targetFormat48k: AVAudioFormat?
    private var session: CaptureSession?
    private var capturing: Bool = false
    private var smoothedLevel: Float = 0
    private var interruptionToken: UUID?
    private var routeToken: UUID?
    private var configChangeToken: NSObjectProtocol?

    private var onFrame: (@Sendable ([Int16]) -> Void)?
    private var onLevel: (@Sendable (Float) -> Void)?
    private var onInterrupted: (@Sendable (CaptureFailure) -> Void)?

    public private(set) var lastFailure: CaptureFailure?

    public var isRunning: Bool {
        lock.withLock { capturing }
    }

    public init(audioSession: AudioSessionManager = .shared) {
        self.audioSession = audioSession
        self.interruptionToken = audioSession.addInterruptionObserver { [weak self] event in
            guard let self else { return }
            if case .began = event {
                self.handleAudioInterruption()
            }
        }
        self.routeToken = audioSession.addRouteChangeObserver { [weak self] event in
            guard let self else { return }
            switch event {
            case .oldDeviceUnavailable, .newDeviceAvailable:
                self.handleRouteOrConfigChange()
            case .categoryChange, .other:
                break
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
        if let token = configChangeToken {
            NotificationCenter.default.removeObserver(token)
        }
        cancel()
    }

    /// 开始新一轮采集：默认写入系统 `Caches/voice/<uuid>.ogg`。
    @discardableResult
    public func start(
        cacheDir: URL? = nil,
        onFrame: @escaping @Sendable ([Int16]) -> Void,
        onLevel: @escaping @Sendable (Float) -> Void,
        onInterrupted: @escaping @Sendable (CaptureFailure) -> Void = { _ in }
    ) -> Bool {
        lock.lock()
        if session != nil || capturing {
            lastFailure = .busy
            lock.unlock()
            return false
        }
        lock.unlock()

        if audioSession.isRecordPermissionDenied || !audioSession.hasRecordPermission {
            lock.withLock { lastFailure = .permission }
            return false
        }

        let baseDir = cacheDir ?? Self.defaultCacheRoot()
        let voiceDir = baseDir.appendingPathComponent(Self.directoryName, isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: voiceDir, withIntermediateDirectories: true)
        } catch {
            DiagLog.w(Self.tag, "create voice cache dir failed", error: error)
            lock.withLock { lastFailure = .device }
            return false
        }

        let fileURL = voiceDir.appendingPathComponent("\(UUID().uuidString.lowercased()).ogg")
        guard FileManager.default.createFile(atPath: fileURL.path, contents: nil),
              let handle = try? FileHandle(forWritingTo: fileURL) else {
            DiagLog.w(Self.tag, "create ogg cache file failed")
            lock.withLock { lastFailure = .device }
            return false
        }

        let encoder = OpusEncoder()
        if encoder == nil {
            DiagLog.w(Self.tag, "opus encoder unavailable, uplink PCM fallback active")
        }

        let owner = CaptureSession(fileURL: fileURL, fileHandle: handle, encoder: encoder)
        // 弱引用 owner 打破 CaptureSession -> OggOpusWriter -> closure -> CaptureSession 强引用循环。
        let writer = OggOpusWriter(
            channels: 1,
            inputRate: Self.sampleRate,
            preSkip: encoder?.preSkip ?? 0,
            write: { [weak owner] data in
                try handle.write(contentsOf: data)
                owner?.oggBytes.append(data)
            },
            flush: {
                try? handle.synchronize()
            }
        )
        owner.writer = writer

        do {
            try writer.writeHeaders()
        } catch {
            DiagLog.w(Self.tag, "write ogg headers failed", error: error)
            try? handle.close()
            try? FileManager.default.removeItem(at: fileURL)
            lock.withLock { lastFailure = .device }
            return false
        }

        lock.lock()
        session = owner
        capturing = true
        lastFailure = nil
        self.onFrame = onFrame
        self.onLevel = onLevel
        self.onInterrupted = onInterrupted
        smoothedLevel = 0
        lock.unlock()

        Self.activeLock.withLock { Self.activeRecorder = self }
        DiagLog.i(Self.tag, "recording", fields: ["file": fileURL.lastPathComponent, "encoder": encoder != nil])

        // AVAudioSession 激活与引擎启动放到串行采集队列异步执行，杜绝蓝牙 HFP 路由切换卡死主线程触控动画。
        processQueue.async { [weak self, weak owner] in
            guard let self, let owner else { return }
            let stillActive = self.lock.withLock { self.session === owner && self.capturing }
            guard stillActive else { return }

            do {
                try self.audioSession.configureForCapture()
            } catch {
                DiagLog.w(Self.tag, "configure audio session failed", error: error)
                let failure = self.mapAudioError(error)
                self.failAsyncStart(for: owner, failure: failure)
                return
            }

            if !self.startEngine(for: owner) {
                let failure = self.lock.withLock { self.lastFailure ?? .device }
                self.failAsyncStart(for: owner, failure: failure)
            }
        }
        return true
    }

    /// 暂停采集但保留编码器、状态与文件句柄，返回当前已录片段快照供试听。
    public func hold() async -> VoiceClip? {
        await withCheckedContinuation { continuation in
            processQueue.async { [weak self] in
                guard let self else {
                    continuation.resume(returning: nil)
                    return
                }
                self.stopEngine()
                let clip: VoiceClip? = self.lock.withLock {
                    guard let owner = self.session else { return nil }
                    if owner.broken {
                        self.abandonLocked(owner)
                        return nil
                    }
                    try? owner.fileHandle.synchronize()
                    return self.buildClip(owner)
                }
                continuation.resume(returning: clip)
            }
        }
    }

    /// 从暂停态恢复同一段录音，沿用原编码器、OGG 文件与重采样历史。
    @discardableResult
    public func resume() -> Bool {
        let owner: CaptureSession? = lock.withLock {
            guard let existing = session, !capturing, !existing.broken else { return nil }
            capturing = true
            smoothedLevel = 0
            return existing
        }
        guard let owner else { return false }

        processQueue.async { [weak self, weak owner] in
            guard let self, let owner else { return }
            let stillActive = self.lock.withLock { self.session === owner && self.capturing }
            guard stillActive else { return }
            do {
                try self.audioSession.configureForCapture()
            } catch {
                DiagLog.w(Self.tag, "resume audio session failed", error: error)
                let failure = self.mapAudioError(error)
                self.failAsyncStart(for: owner, failure: failure)
                return
            }
            if self.startEngine(for: owner) {
                DiagLog.i(Self.tag, "recording resumed")
            } else {
                let failure = self.lock.withLock { self.lastFailure ?? .device }
                self.failAsyncStart(for: owner, failure: failure)
            }
        }
        return true
    }

    /// 结束采集、抽干 Opus 尾包并写入 EOS 页，关闭文件后返回完整 `VoiceClip`。
    public func finish() async -> VoiceClip? {
        await withCheckedContinuation { continuation in
            processQueue.async { [weak self] in
                guard let self else {
                    continuation.resume(returning: nil)
                    return
                }
                self.stopEngine()
                let clip: VoiceClip? = self.lock.withLock {
                    guard let owner = self.session else { return nil }
                    defer {
                        self.closeSessionLocked(owner)
                        self.session = nil
                        self.onFrame = nil
                        self.onLevel = nil
                        self.onInterrupted = nil
                    }
                    if owner.broken {
                        try? FileManager.default.removeItem(at: owner.fileURL)
                        return nil
                    }
                    if !owner.pending48k.isEmpty {
                        // 末尾不足 20 ms 的残帧补零送编码，避免尾字被截断
                        var padded = owner.pending48k
                        if padded.count < Self.frameSamples {
                            padded.append(contentsOf: repeatElement(Int16(0), count: Self.frameSamples - padded.count))
                        }
                        self.processFixed48kFrameLocked(owner: owner, frame: &padded)
                        owner.pending48k.removeAll(keepingCapacity: false)
                    }
                    let tail16k = owner.resampler.flushRemaining()
                    if !tail16k.isEmpty {
                        owner.pcm16kBytes.append(Pcm.shortsToBytes(tail16k))
                    }
                    if let encoder = owner.encoder {
                        let tailPackets = encoder.flush()
                        for packet in tailPackets {
                            owner.encodedGranule += Int64(OpusEncoder.frameSamples)
                            do {
                                try owner.writer.writePacket(packet, granulePosition: owner.encodedGranule)
                            } catch {
                                owner.broken = true
                                break
                            }
                        }
                    }
                    if !owner.broken {
                        do {
                            try owner.writer.finish()
                        } catch {
                            DiagLog.w(Self.tag, "write eos failed", error: error)
                        }
                    }
                    if owner.encoder == nil || owner.broken {
                        // 若 Opus 不可用但已采到 16 kHz PCM，仍返回 clip（oggData 为空）让上层走 WAV 上行
                        if owner.pcm16kBytes.isEmpty {
                            try? FileManager.default.removeItem(at: owner.fileURL)
                            return nil
                        }
                    }
                    return self.buildClip(owner)
                }
                continuation.resume(returning: clip)
            }
        }
    }

    /// 作废当前录音并清理缓存文件。
    public func cancel() {
        let removed: CaptureSession? = lock.withLock {
            let held = session
            session = nil
            capturing = false
            onFrame = nil
            onLevel = nil
            onInterrupted = nil
            return held
        }
        processQueue.async { [weak self] in
            self?.stopEngine()
            if let target = removed {
                try? target.fileHandle.close()
                try? FileManager.default.removeItem(at: target.fileURL)
            }
        }
    }

    /// 返回增益前逐帧 RMS 序列副本供 `LocalSpeechVad` 与 `SpeechGate.longestLoudMs` 判定。
    public func peekLevels() -> [Float] {
        lock.withLock { session?.inputLevels ?? [] }
    }

    /// 清理缓存目录里残留的孤儿 `.ogg` 文件；默认清除超过 10 分钟且不属于当前活动/暂停会话的文件。
    @discardableResult
    public static func pruneOrphanCache(
        cacheDir: URL? = nil,
        maxAgeMs: Int64 = defaultOrphanAgeMs,
        nowMs: Int64 = SessionStore.nowMs()
    ) -> Int {
        let dir = (cacheDir ?? defaultCacheRoot()).appendingPathComponent(directoryName, isDirectory: true)
        guard let entries = try? FileManager.default.contentsOfDirectory(
            at: dir,
            includingPropertiesForKeys: [.contentModificationDateKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else {
            return 0
        }
        let activePath = activeLock.withLock { activeRecorder?.activeFilePath() }
        let cutoffSec = Double(nowMs - max(0, maxAgeMs)) / 1000.0
        var removed = 0
        for file in entries {
            guard file.pathExtension.lowercased() == "ogg" else { continue }
            if let activePath, file.path == activePath { continue }
            let values = try? file.resourceValues(forKeys: [.contentModificationDateKey, .isRegularFileKey])
            guard values?.isRegularFile == true else { continue }
            let modTime = values?.contentModificationDate?.timeIntervalSince1970 ?? 0
            if maxAgeMs <= 0 || modTime < cutoffSec {
                if (try? FileManager.default.removeItem(at: file)) != nil {
                    removed += 1
                }
            }
        }
        if removed > 0 {
            DiagLog.i(tag, "pruned orphan cache", fields: ["removed": removed])
        }
        return removed
    }

    public static func defaultCacheRoot() -> URL {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
    }

    // MARK: - Internal Engine Control

    private func activeFilePath() -> String? {
        lock.withLock { session?.fileURL.path }
    }

    private func startEngine(for owner: CaptureSession) -> Bool {
        let newEngine = AVAudioEngine()
        let inputNode = newEngine.inputNode
        let hwFormat = inputNode.outputFormat(forBus: 0)
        guard hwFormat.sampleRate > 0 && hwFormat.channelCount > 0 else {
            DiagLog.w(Self.tag, "invalid hardware input format", fields: ["rate": hwFormat.sampleRate, "ch": hwFormat.channelCount])
            lock.withLock { lastFailure = .device }
            return false
        }

        guard let targetFmt = AVAudioFormat(
            commonFormat: .pcmFormatInt16,
            sampleRate: Double(Self.sampleRate),
            channels: 1,
            interleaved: true
        ) else {
            DiagLog.w(Self.tag, "create 48k format failed")
            lock.withLock { lastFailure = .device }
            return false
        }

        let oldToken: NSObjectProtocol? = lock.withLock {
            let prev = configChangeToken
            self.engine = newEngine
            self.tapConverter = nil
            self.tapInputFormat = nil
            self.targetFormat48k = targetFmt
            self.capturing = true
            self.lastFailure = nil
            return prev
        }
        if let oldToken {
            NotificationCenter.default.removeObserver(oldToken)
        }

        let token = NotificationCenter.default.addObserver(
            forName: .AVAudioEngineConfigurationChange,
            object: newEngine,
            queue: nil
        ) { [weak self] _ in
            self?.handleRouteOrConfigChange()
        }
        lock.withLock { configChangeToken = token }

        // 传入 format: nil 让系统按当前真实输入格式回调，规避蓝牙 HFP/外接麦采样率切换触发不可捕获 NSException。
        let tapBufferFrames = AVAudioFrameCount(max(512, Int(hwFormat.sampleRate * 0.02)))
        inputNode.installTap(onBus: 0, bufferSize: tapBufferFrames, format: nil) { [weak self, weak owner] buffer, _ in
            guard let self, let owner else { return }
            guard let copied = Self.copyPCMBuffer(buffer) else { return }
            self.processQueue.async { [weak self, weak owner] in
                guard let self, let owner else { return }
                self.handleTapBuffer(copied, owner: owner)
            }
        }

        newEngine.prepare()
        do {
            try newEngine.start()
            return true
        } catch {
            DiagLog.w(Self.tag, "AVAudioEngine start failed", error: error)
            inputNode.removeTap(onBus: 0)
            newEngine.stop()
            let removeTok: NSObjectProtocol? = lock.withLock {
                let t = configChangeToken
                configChangeToken = nil
                self.engine = nil
                self.tapConverter = nil
                self.tapInputFormat = nil
                self.capturing = false
                self.lastFailure = mapAudioError(error)
                return t
            }
            if let removeTok {
                NotificationCenter.default.removeObserver(removeTok)
            }
            return false
        }
    }

    private func stopEngine() {
        let (activeEngine, removeTok): (AVAudioEngine?, NSObjectProtocol?) = lock.withLock {
            capturing = false
            let e = engine
            let t = configChangeToken
            engine = nil
            configChangeToken = nil
            tapConverter = nil
            tapInputFormat = nil
            return (e, t)
        }
        if let removeTok {
            NotificationCenter.default.removeObserver(removeTok)
        }
        if let e = activeEngine {
            e.inputNode.removeTap(onBus: 0)
            e.stop()
        }
    }

    private func failAsyncStart(for owner: CaptureSession, failure: CaptureFailure) {
        stopEngine()
        let sink: (@Sendable (CaptureFailure) -> Void)? = lock.withLock {
            guard session === owner else { return nil }
            lastFailure = failure
            let cb = onInterrupted
            abandonLocked(owner)
            return cb
        }
        if let sink {
            DispatchQueue.main.async {
                sink(failure)
            }
        }
    }

    private func handleRouteOrConfigChange() {
        processQueue.async { [weak self] in
            guard let self else { return }
            let activeOwner: CaptureSession? = self.lock.withLock {
                guard self.capturing, let current = self.session, !current.broken else { return nil }
                return current
            }
            guard let owner = activeOwner else { return }
            DiagLog.i(Self.tag, "audio route/config changed during capture, reconnecting engine")
            self.stopEngine()
            // 仅在仍属于同一未中断会话时重建引擎续录，保证 5 分钟免手持切换蓝牙不丢前文。
            let stillSame = self.lock.withLock { self.session === owner && !owner.broken }
            guard stillSame else { return }
            do {
                try self.audioSession.configureForCapture()
            } catch {
                DiagLog.w(Self.tag, "reconnect audio session failed", error: error)
                self.failAsyncStart(for: owner, failure: self.mapAudioError(error))
                return
            }
            if !self.startEngine(for: owner) {
                let failure = self.lock.withLock { self.lastFailure ?? .device }
                self.failAsyncStart(for: owner, failure: failure)
            }
        }
    }

    private func handleTapBuffer(_ inputBuffer: AVAudioPCMBuffer, owner: CaptureSession) {
        guard inputBuffer.frameLength > 0 else { return }
        let converterAndFormat: (AVAudioConverter, AVAudioFormat)? = lock.withLock {
            guard capturing, session === owner, let fmt = targetFormat48k else {
                return nil
            }
            if tapConverter == nil || tapInputFormat != inputBuffer.format {
                guard let rebuilt = AVAudioConverter(from: inputBuffer.format, to: fmt) else {
                    return nil
                }
                tapConverter = rebuilt
                tapInputFormat = inputBuffer.format
            }
            guard let conv = tapConverter else { return nil }
            return (conv, fmt)
        }
        guard let (converter, targetFmt) = converterAndFormat else { return }

        let ratio = targetFmt.sampleRate / max(1.0, inputBuffer.format.sampleRate)
        let capacity = AVAudioFrameCount(ceil(Double(inputBuffer.frameLength) * ratio)) + 64
        guard let converted = AVAudioPCMBuffer(pcmFormat: targetFmt, frameCapacity: capacity) else { return }

        var consumed = false
        var err: NSError?
        let status = converter.convert(to: converted, error: &err) { _, outStatus in
            if consumed {
                outStatus.pointee = .noDataNow
                return nil
            }
            consumed = true
            outStatus.pointee = .haveData
            return inputBuffer
        }
        guard status != .error, err == nil, converted.frameLength > 0,
              let int16Ptr = converted.int16ChannelData?[0] else {
            return
        }

        let sampleCount = Int(converted.frameLength)
        let incoming = Array(UnsafeBufferPointer(start: int16Ptr, count: sampleCount))

        var emittedFrames: [[Int16]] = []
        var latestLevel: Float?
        var frameSink: (@Sendable ([Int16]) -> Void)?
        var levelSink: (@Sendable (Float) -> Void)?

        lock.lock()
        if session === owner && capturing {
            owner.pending48k.append(contentsOf: incoming)
            while owner.pending48k.count >= Self.frameSamples {
                var frame = Array(owner.pending48k.prefix(Self.frameSamples))
                owner.pending48k.removeFirst(Self.frameSamples)
                let (uplinkChunks, level) = processFixed48kFrameLocked(owner: owner, frame: &frame)
                emittedFrames.append(contentsOf: uplinkChunks)
                latestLevel = level
            }
            frameSink = onFrame
            levelSink = onLevel
        }
        lock.unlock()

        if let frameSink {
            for chunk in emittedFrames {
                frameSink(chunk)
            }
        }
        if let levelSink, let level = latestLevel {
            DispatchQueue.main.async {
                levelSink(level)
            }
        }
    }

    @discardableResult
    private func processFixed48kFrameLocked(
        owner: CaptureSession,
        frame: inout [Int16]
    ) -> ([[Int16]], Float) {
        // 增益前 RMS 留作电平表与静音闸门兜底（避免把自动增益爬坡画成呼吸波形）
        var rawSquares = 0.0
        for s in frame {
            let v = Double(s)
            rawSquares += v * v
        }
        let rawRms = sqrt(rawSquares / Double(max(1, frame.count)))
        owner.inputLevels.append(Float(rawRms))
        let level = computeSmoothedLevelLocked(rawRms: rawRms)

        // 语音门控自动增益 + 软限幅
        owner.gain.apply(&frame)

        // 增益后 100 ms 波形桶
        var postSquares = 0.0
        for s in frame {
            let v = Double(s)
            postSquares += v * v
        }
        owner.windowSquares += postSquares
        owner.windowCount += frame.count
        if owner.windowCount >= Self.waveformSamples {
            let bucketRms = Float(sqrt(owner.windowSquares / Double(owner.windowCount)))
            owner.waveformRms.append(bucketRms)
            owner.windowSquares = 0
            owner.windowCount = 0
        }

        // Opus 编码写入 OGG（RFC 7845 要求颗粒位置含 preSkip 且随每包单调递增）
        owner.fedSamples += Int64(frame.count)
        if let encoder = owner.encoder, !owner.broken {
            let packets = encoder.encode(pcm48k: frame)
            for packet in packets {
                owner.encodedGranule += Int64(OpusEncoder.frameSamples)
                do {
                    try owner.writer.writePacket(packet, granulePosition: owner.encodedGranule)
                } catch {
                    DiagLog.w(Self.tag, "write opus packet failed", error: error)
                    owner.broken = true
                    break
                }
            }
        }

        // 48 kHz -> 16 kHz 33-tap FIR 降采样输出 320 采样帧
        let uplinkChunks = owner.resampler.processFrames(frame)
        for chunk in uplinkChunks {
            owner.pcm16kBytes.append(Pcm.shortsToBytes(chunk))
        }
        return (uplinkChunks, level)
    }

    private func computeSmoothedLevelLocked(rawRms: Double) -> Float {
        let db = 20.0 * log10(max(rawRms, 1.0) / 32_768.0)
        let target = Float(max(0.0, min(1.0, (db + Self.dbFloor) / Self.dbSpan)))
        smoothedLevel += (target - smoothedLevel) * (target > smoothedLevel ? Self.attack : Self.release)
        return smoothedLevel
    }

    private func handleAudioInterruption() {
        let sink: (@Sendable (CaptureFailure) -> Void)? = lock.withLock {
            guard capturing else { return nil }
            lastFailure = .busy
            return onInterrupted
        }
        guard let sink else { return }
        processQueue.async { [weak self] in
            self?.stopEngine()
        }
        DispatchQueue.main.async {
            sink(.busy)
        }
    }

    private func buildClip(_ owner: CaptureSession) -> VoiceClip {
        if owner.windowCount > 0 {
            let tailRms = Float(sqrt(owner.windowSquares / Double(owner.windowCount)))
            owner.waveformRms.append(tailRms)
            owner.windowSquares = 0
            owner.windowCount = 0
        }
        let durationMs = owner.fedSamples * 1_000 / Int64(Self.sampleRate)
        let packed = Waveform.pack(Waveform.peaks(rms: owner.waveformRms, bars: Waveform.bars))
        let oggData = (owner.encoder != nil && !owner.broken) ? owner.oggBytes : Data()
        DiagLog.i(
            Self.tag,
            "clip \(owner.fileURL.lastPathComponent) \(owner.gain.describe()) durMs=\(durationMs) oggBytes=\(oggData.count)"
        )
        return VoiceClip(
            fileURL: owner.fileURL,
            durationMs: durationMs,
            waveform: packed,
            oggData: oggData,
            pcm16k: owner.pcm16kBytes
        )
    }

    private func abandonLocked(_ owner: CaptureSession) {
        closeSessionLocked(owner)
        try? FileManager.default.removeItem(at: owner.fileURL)
        session = nil
        onFrame = nil
        onLevel = nil
        onInterrupted = nil
    }

    private func closeSessionLocked(_ owner: CaptureSession) {
        try? owner.fileHandle.synchronize()
        try? owner.fileHandle.close()
    }

    private func mapAudioError(_ error: Error) -> CaptureFailure {
        let ns = error as NSError
        if ns.domain == NSOSStatusErrorDomain {
            // kAudioSessionInsufficientPriority / kAudioSessionNotActiveError / busy codes
            if ns.code == Int(AVAudioSession.ErrorCode.insufficientPriority.rawValue)
                || ns.code == Int(AVAudioSession.ErrorCode.resourceNotAvailable.rawValue) {
                return .busy
            }
        }
        if audioSession.isRecordPermissionDenied || !audioSession.hasRecordPermission {
            return .permission
        }
        return .device
    }

    private static func copyPCMBuffer(_ src: AVAudioPCMBuffer) -> AVAudioPCMBuffer? {
        guard let copy = AVAudioPCMBuffer(pcmFormat: src.format, frameCapacity: src.frameLength) else {
            return nil
        }
        copy.frameLength = src.frameLength
        let frames = Int(src.frameLength)
        let channels = Int(src.format.channelCount)
        if let srcFloat = src.floatChannelData, let dstFloat = copy.floatChannelData {
            if src.format.isInterleaved {
                memcpy(dstFloat[0], srcFloat[0], frames * channels * MemoryLayout<Float>.size)
            } else {
                for ch in 0..<channels {
                    memcpy(dstFloat[ch], srcFloat[ch], frames * MemoryLayout<Float>.size)
                }
            }
            return copy
        }
        if let srcInt16 = src.int16ChannelData, let dstInt16 = copy.int16ChannelData {
            if src.format.isInterleaved {
                memcpy(dstInt16[0], srcInt16[0], frames * channels * MemoryLayout<Int16>.size)
            } else {
                for ch in 0..<channels {
                    memcpy(dstInt16[ch], srcInt16[ch], frames * MemoryLayout<Int16>.size)
                }
            }
            return copy
        }
        return nil
    }
}
