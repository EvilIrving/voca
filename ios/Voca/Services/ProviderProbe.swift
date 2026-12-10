import Foundation

public enum ProbeResult: Hashable, Sendable {
    case ok(latencyMs: Int64)
    case failed(String)
}

/// 设置页四路供应商轻量连通探针：发最小有效载荷验证真实鉴权与端点，返回端到端耗时或归类后单句错误。
public enum ProviderProbe {
    public static let asrTimeoutMs: Int64 = 12_000
    public static let textTimeoutMs: Int64 = 15_000
    public static let ttsTimeoutMs: Int64 = 15_000
    public static let assessorTimeoutMs: Int64 = 12_000
    public static let defaultLocale = "en-US"

    /// 400 ms 16 kHz 单声道 16 位静音 PCM（12800 字节）。
    public static let probePcmBytes = Pcm.uplinkRate * 2 * 4 / 10
    private static let probeText = "Hi"
    private static let textProbeSystemPrompt = "Reply with OK."
    private static let textProbeHistory = [DialogueMessage(role: "user", content: "Hi")]

    public static func probeAsr(
        _ transcriber: SpeechTranscriber?,
        timeoutMs: Int64 = asrTimeoutMs
    ) async -> ProbeResult {
        guard let transcriber else { return .failed("请先配置语音识别") }
        return await runProbe(
            stage: "asr",
            timeoutMs: timeoutMs,
            timeoutNotice: ProviderFault.asrTimeout
        ) { start in
            let audio = RecordedAudio(pcm16k: Data(count: probePcmBytes), oggOpus: nil)
            switch await transcriber.transcribe(audio) {
            case .done, .empty:
                return .ok(latencyMs: elapsedMs(since: start))
            case .failed(let notice):
                return .failed(notice.isBlank ? ProviderFault.asrFailed : notice)
            }
        }
    }

    public static func probeText(
        _ analyzer: TurnAnalyzer?,
        timeoutMs: Int64 = textTimeoutMs
    ) async -> ProbeResult {
        guard let analyzer else { return .failed("请先配置对话模型") }
        return await runProbe(
            stage: "text",
            timeoutMs: timeoutMs,
            timeoutNotice: "对话模型响应超时，请稍后重试"
        ) { start in
            let sawDelta = ProbeFlag()
            let res = await analyzer.streamReply(
                systemPrompt: textProbeSystemPrompt,
                history: textProbeHistory
            ) { delta in
                if !delta.isBlank { sawDelta.set() }
            }
            switch res {
            case .done(let text):
                if !text.isBlank || sawDelta.value {
                    return .ok(latencyMs: elapsedMs(since: start))
                }
                return .failed("对话模型未返回内容")
            case .failed(let notice):
                return .failed(notice.isBlank ? "对话模型未返回内容" : notice)
            }
        }
    }

    public static func probeTts(
        _ synthesizer: SpeechSynthesizer?,
        timeoutMs: Int64 = ttsTimeoutMs
    ) async -> ProbeResult {
        guard let synthesizer else { return .failed("请先配置语音合成") }
        return await runProbe(
            stage: "tts",
            timeoutMs: timeoutMs,
            timeoutNotice: ProviderFault.ttsTimeout
        ) { start in
            let counter = ProbeByteCounter()
            let res = await synthesizer.synthesize(text: probeText) { chunk in
                counter.add(chunk.count)
            }
            switch res {
            case .done:
                if counter.total > 0 {
                    return .ok(latencyMs: elapsedMs(since: start))
                }
                return .failed("语音合成未返回音频")
            case .failed(let notice):
                return .failed(notice.isBlank ? ProviderFault.ttsFailed : notice)
            }
        }
    }

    public static func probeAssessor(
        _ assessor: SpeechAssessor?,
        locale: String = defaultLocale,
        timeoutMs: Int64 = assessorTimeoutMs
    ) async -> ProbeResult {
        guard let assessor else { return .failed("请先选择发音评测") }
        let targetLocale = locale.isBlank ? defaultLocale : locale
        return await runProbe(
            stage: "assessor",
            timeoutMs: timeoutMs,
            timeoutNotice: AssessFailure.offline.notice
        ) { start in
            let pcm = Data(count: probePcmBytes)
            switch await assessor.assess(pcm16k: pcm, referenceText: probeText, locale: targetLocale) {
            case .scored:
                return .ok(latencyMs: elapsedMs(since: start))
            case .failed(let failure):
                // 静音探针仅报音频无效时，说明鉴权与端点均已通过服务端校验
                if failure == .audio {
                    return .ok(latencyMs: elapsedMs(since: start))
                }
                return .failed(failure.notice)
            }
        }
    }

    private static func runProbe(
        stage: String,
        timeoutMs: Int64,
        timeoutNotice: String,
        operation: @escaping @Sendable (Date) async -> ProbeResult
    ) async -> ProbeResult {
        let start = Date()
        let result: ProbeResult = await withTaskGroup(of: ProbeResult.self) { group in
            group.addTask {
                await operation(start)
            }
            group.addTask {
                try? await Task.sleep(nanoseconds: UInt64(max(1, timeoutMs)) * 1_000_000)
                return .failed(timeoutNotice)
            }
            let first = await group.next() ?? .failed(timeoutNotice)
            group.cancelAll()
            return first
        }
        switch result {
        case .ok(let ms):
            DiagLog.i("Probe", "\(stage) ok ms=\(ms)")
        case .failed(let notice):
            DiagLog.w("Probe", "\(stage) fail notice=\(notice)")
        }
        return result
    }

    private static func elapsedMs(since start: Date) -> Int64 {
        max(0, Int64(Date().timeIntervalSince(start) * 1_000))
    }
}

private final class ProbeFlag: @unchecked Sendable {
    private let lock = NSLock()
    private var flag = false
    func set() { lock.withLock { flag = true } }
    var value: Bool { lock.withLock { flag } }
}

private final class ProbeByteCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var bytes: Int64 = 0
    func add(_ n: Int) { lock.withLock { bytes += Int64(n) } }
    var total: Int64 { lock.withLock { bytes } }
}
