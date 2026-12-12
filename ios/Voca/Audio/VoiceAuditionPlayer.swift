import AVFoundation
import Foundation

/// 音色试听播放器：优先拉取官网静态短音频并缓存到 Caches/voice_previews，
/// 静态样例缺席且已填凭据时复用现有合成引擎实时合成固定短句并缓存播放。
@MainActor
public final class VoiceAuditionPlayer: NSObject, ObservableObject, AVAudioPlayerDelegate {
    public static let sampleText =
        "Hey! Ready to practice some natural English today? Take your time, and just say whatever comes to mind."

    @Published public private(set) var activeKey: String?
    @Published public private(set) var loading: Bool = false

    private var task: Task<Void, Never>?
    private var player: AVAudioPlayer?
    private let session: URLSession

    public init(session: URLSession = VocaNet.makeSession(requestTimeout: 15, resourceTimeout: 30)) {
        self.session = session
        super.init()
    }

    public static func keyOf(vendorKey: String, voiceId: String) -> String {
        "\(vendorKey.lowercased()):\(voiceId.trimmingCharacters(in: .whitespacesAndNewlines))"
    }

    public func toggle(
        vendorKey: String,
        voiceId: String,
        fallbackSettings: TtsSettings? = nil,
        onNotice: ((String) -> Void)? = nil
    ) {
        let key = Self.keyOf(vendorKey: vendorKey, voiceId: voiceId)
        if activeKey == key {
            stop()
            return
        }
        stop()
        activeKey = key
        loading = true

        task = Task { [weak self] in
            guard let self else { return }
            let url = await self.resolveAudioURL(
                vendorKey: vendorKey,
                voiceId: voiceId,
                fallbackSettings: fallbackSettings
            )
            guard !Task.isCancelled, self.activeKey == key else { return }
            guard let url else {
                self.activeKey = nil
                self.loading = false
                onNotice?(fallbackSettings != nil ? "试听生成失败，请稍后重试" : "请先填写凭据试听")
                return
            }
            self.playFile(key: key, url: url, onNotice: onNotice)
        }
    }

    public func stop() {
        task?.cancel()
        task = nil
        player?.stop()
        player = nil
        activeKey = nil
        loading = false
    }

    public nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        Task { @MainActor [weak self] in
            guard let self, self.player === player else { return }
            self.player = nil
            self.activeKey = nil
            self.loading = false
        }
    }

    private func cacheDirectory() -> URL? {
        guard let root = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first else {
            return nil
        }
        let dir = root.appendingPathComponent("voice_previews", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private func resolveAudioURL(
        vendorKey: String,
        voiceId: String,
        fallbackSettings: TtsSettings?
    ) async -> URL? {
        guard let dir = cacheDirectory() else { return nil }
        let safeId = voiceId.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: ":", with: "_")
        let base = "\(vendorKey.lowercased())_\(safeId)"
        let mp3URL = dir.appendingPathComponent("\(base).mp3")
        if let size = fileSize(mp3URL), size > 1024 { return mp3URL }
        let wavURL = dir.appendingPathComponent("\(base).wav")
        if let size = fileSize(wavURL), size > 1024 { return wavURL }

        if let remoteURL = TtsVoiceCatalog.previewUrl(vendorKey: vendorKey, id: voiceId),
           let data = await fetchStaticPreview(remoteURL),
           data.count > 1024 {
            try? data.write(to: mp3URL, options: .atomic)
            return mp3URL
        }

        guard let fallbackSettings,
              let synth = SpeechSynthesizerFactory.create(fallbackSettings) else {
            return nil
        }
        let collector = AuditionPcmBuffer()
        let result = await synth.synthesize(text: Self.sampleText) { chunk in
            await collector.append(chunk)
        }
        guard result == .done else { return nil }
        let pcm = await collector.snapshot()
        guard pcm.count > 1024 else { return nil }
        let wav = Pcm.wavBytes(pcm: pcm, sampleRate: Pcm.downlinkRate)
        try? wav.write(to: wavURL, options: .atomic)
        return wavURL
    }

    private func fetchStaticPreview(_ url: URL) async -> Data? {
        do {
            let (data, response) = try await session.data(from: url)
            guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
                return nil
            }
            return data
        } catch {
            return nil
        }
    }

    private func fileSize(_ url: URL) -> Int? {
        (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? NSNumber)?.intValue
    }

    private func playFile(key: String, url: URL, onNotice: ((String) -> Void)?) {
        do {
            #if os(iOS)
            let audioSession = AVAudioSession.sharedInstance()
            try? audioSession.setCategory(.playback, mode: .spokenAudio, options: [.duckOthers])
            try? audioSession.setActive(true)
            #endif
            let audioPlayer = try AVAudioPlayer(contentsOf: url)
            audioPlayer.delegate = self
            audioPlayer.prepareToPlay()
            audioPlayer.play()
            self.player = audioPlayer
            self.activeKey = key
            self.loading = false
        } catch {
            self.activeKey = nil
            self.loading = false
            onNotice?("试听播放失败")
        }
    }
}

private actor AuditionPcmBuffer {
    private var data = Data()
    func append(_ chunk: Data) { data.append(chunk) }
    func snapshot() -> Data { data }
}
