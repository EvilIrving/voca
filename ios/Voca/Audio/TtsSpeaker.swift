import Foundation

public enum TtsOutcome: Hashable, Sendable {
    case played
    case unconfigured
    case failed(String)
}

/// 单次朗读入口：优先复用已开启的托管合成，否则使用设置页配置的 `SpeechSynthesizer`，
/// 收到 24 kHz PCM 即时推入 `AudioPlayer`，界面层不包含任何供应商分支。
public final class TtsSpeaker: @unchecked Sendable {
    private let player: AudioPlayer
    private let settingsProvider: @Sendable () -> AppSettings
    private let onHostedCredits: @Sendable (Int64) -> Void

    public init(
        player: AudioPlayer,
        settings: @escaping @Sendable () -> AppSettings,
        onHostedCredits: @escaping @Sendable (Int64) -> Void = { _ in }
    ) {
        self.player = player
        self.settingsProvider = settings
        self.onHostedCredits = onHostedCredits
    }

    public func speak(
        text: String,
        onChunk: (@Sendable (Data) async -> Void)? = nil
    ) async -> TtsOutcome {
        guard !text.isBlank else { return .failed("朗读内容为空") }
        let current = settingsProvider()
        let synth: SpeechSynthesizer?
        if current.hosted.ready {
            synth = HostedSpeechSynthesizer(
                baseUrl: current.hosted.normalizedBaseUrl,
                token: current.hosted.sessionToken,
                voice: current.hosted.resolvedVoice,
                onCredits: onHostedCredits
            )
        } else {
            synth = SpeechSynthesizerFactory.create(current.tts)
        }
        guard let synth else { return .unconfigured }

        player.flush()
        player.beginSource()
        let tracker = AudioReceiptFlag()
        let outcome = await synth.synthesize(text: text) { [player, onChunk, tracker] pcm in
            guard !pcm.isEmpty else { return }
            tracker.markReceived()
            player.enqueue(pcm: pcm)
            if let onChunk {
                await onChunk(pcm)
            }
        }
        switch outcome {
        case .done:
            return tracker.received ? .played : .failed("语音合成返回为空")
        case .failed(let notice):
            return .failed(notice)
        }
    }
}

private final class AudioReceiptFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var flag = false

    func markReceived() {
        lock.withLock { flag = true }
    }

    var received: Bool {
        lock.withLock { flag }
    }
}
