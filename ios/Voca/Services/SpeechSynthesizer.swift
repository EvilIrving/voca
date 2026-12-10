import Foundation

public enum TtsResult: Hashable, Sendable {
    case done
    case failed(String)
}

/// 流式语音合成会话：边收文本增量边推 24 kHz PCM16 音频，cancel 立即断流。
public protocol StreamingTtsSession: Sendable {
    func pushText(_ delta: String) async
    func finish() async -> TtsResult
    func cancel()
}

/// 语音合成唯一内部接口：主对话边出字边合成与评测/生词单句朗读共用同一套协议。
public protocol SpeechSynthesizer: Sendable {
    func openStream(onAudio: @escaping @Sendable (Data) async -> Void) -> StreamingTtsSession
    func synthesize(text: String, onAudio: @escaping @Sendable (Data) async -> Void) async -> TtsResult
}

public extension SpeechSynthesizer {
    func synthesizeViaStream(
        text: String,
        onAudio: @escaping @Sendable (Data) async -> Void
    ) async -> TtsResult {
        let cleaned = SpeechSanitizer.cleanSentence(text)
        guard !cleaned.isEmpty else { return .done }
        let session = openStream(onAudio: onAudio)
        return await withTaskCancellationHandler {
            await session.pushText(cleaned)
            return await session.finish()
        } onCancel: {
            session.cancel()
        }
    }
}

public enum SpeechSynthesizerFactory {
    public static let sharedSession: URLSession = VocaNet.makeSession(requestTimeout: 30, resourceTimeout: 90)

    public static func create(
        _ settings: TtsSettings,
        session: URLSession = sharedSession
    ) -> SpeechSynthesizer? {
        guard let vendor = settings.provider, settings.ready(vendor) else { return nil }
        let voice = settings.voiceOf(vendor)
        switch vendor {
        case .qwen:
            return QwenRealtimeTts(apiKey: settings.qwenApiKey, voice: voice, session: session)
        case .doubao:
            return DoubaoRealtimeTts(apiKey: settings.doubaoApiKey, voice: voice, session: session)
        case .tencent:
            return TencentRealtimeTts(
                appId: settings.tencentAppId,
                secretId: settings.tencentSecretId,
                secretKey: settings.tencentSecretKey,
                voiceType: voice,
                session: session
            )
        case .gemini:
            return GeminiRestTts(apiKey: settings.geminiKey, voice: voice, session: session)
        case .openAi:
            return OpenAiRealtimeTts(apiKey: settings.openAiKey, voice: voice, session: session)
        case .azure:
            return AzureRestTts(
                key: settings.azureKey,
                region: settings.azureRegion,
                voice: voice,
                session: session
            )
        }
    }
}

// MARK: - Shared TTS Helpers

func ttsFaultNotice(code: Int, hints: String?...) -> String {
    if let mapped = ProviderFault.classifyHttpList(code: code, hints: hints) {
        return "语音合成：\(mapped)"
    }
    return ProviderFault.ttsFailed
}

private func unwrapWavOrRawPcm(_ decoded: Data) -> Data {
    let pcm = Pcm.extractWavPcm(decoded) ?? decoded
    let even = pcm.count & ~1
    return even == pcm.count ? pcm : pcm.prefix(even)
}

private func stripWavHeaderOrNull(_ riff: Data) -> Data? {
    guard riff.count > Pcm.wavHeaderBytes else { return nil }
    let pcm: Data
    if let extracted = Pcm.extractWavPcm(riff), !extracted.isEmpty {
        pcm = extracted
    } else {
        pcm = riff.subdata(in: Pcm.wavHeaderBytes..<riff.count)
    }
    let even = pcm.count & ~1
    guard even > 0 else { return nil }
    return even == pcm.count ? pcm : pcm.prefix(even)
}

// MARK: - Sentence Pipelined Base Helper

/// 按句流水线基类：把 LLM 增量切分成自然句后顺序送入单句合成函数，支持任意时刻 cancel 断流。
open class SentencePipelinedTts: SpeechSynthesizer, @unchecked Sendable {
    public init() {}

    open func synthesizeSentence(
        _ sentence: String,
        onAudio: @escaping @Sendable (Data) async -> Void
    ) async -> TtsResult {
        .failed(ProviderFault.ttsFailed)
    }

    public func synthesize(
        text: String,
        onAudio: @escaping @Sendable (Data) async -> Void
    ) async -> TtsResult {
        let cleaned = SpeechSanitizer.cleanSentence(text)
        guard !cleaned.isEmpty else { return .done }
        let alignerBox = LockedAligner()
        return await synthesizeSentence(cleaned) { chunk in
            let aligned = alignerBox.align(chunk)
            if !aligned.isEmpty {
                await onAudio(aligned)
            }
        }
    }

    public func openStream(onAudio: @escaping @Sendable (Data) async -> Void) -> StreamingTtsSession {
        SentencePipelineSession(owner: self, onAudio: onAudio)
    }
}

private final class LockedAligner: @unchecked Sendable {
    private let lock = NSLock()
    private var aligner = PcmByteAligner()

    func align(_ chunk: Data) -> Data {
        lock.withLock { aligner.align(chunk) }
    }
}

private final class SentencePipelineSession: StreamingTtsSession, @unchecked Sendable {
    private let lock = NSLock()
    private let splitter = SentenceSplitter()
    private let aligner = LockedAligner()
    private let continuation: AsyncStream<String>.Continuation
    private var cancelled = false
    private let workerTask: Task<TtsResult, Never>

    init(owner: SentencePipelinedTts, onAudio: @escaping @Sendable (Data) async -> Void) {
        var contRef: AsyncStream<String>.Continuation!
        let stream = AsyncStream<String> { cont in
            contRef = cont
        }
        self.continuation = contRef

        let alignerBox = self.aligner
        self.workerTask = Task<TtsResult, Never> {
            for await sentence in stream {
                if Task.isCancelled { return .done }
                let outcome = await owner.synthesizeSentence(sentence) { chunk in
                    if Task.isCancelled { return }
                    let aligned = alignerBox.align(chunk)
                    if !aligned.isEmpty {
                        await onAudio(aligned)
                    }
                }
                if case .failed = outcome {
                    return outcome
                }
            }
            return .done
        }
    }

    func pushText(_ delta: String) async {
        let segments: [String] = lock.withLock {
            guard !cancelled else { return [] }
            return splitter.push(delta)
        }
        for s in segments {
            continuation.yield(s)
        }
    }

    func finish() async -> TtsResult {
        let (isCancelled, tail): (Bool, String?) = lock.withLock {
            (cancelled, cancelled ? nil : splitter.flush())
        }
        if isCancelled {
            continuation.finish()
            return .done
        }
        if let tail {
            continuation.yield(tail)
        }
        continuation.finish()
        return await withTaskCancellationHandler {
            let outcome = await workerTask.value
            return lock.withLock { cancelled } ? .done : outcome
        } onCancel: {
            self.cancel()
        }
    }

    func cancel() {
        let shouldCancel = lock.withLock { () -> Bool in
            if cancelled { return false }
            cancelled = true
            return true
        }
        guard shouldCancel else { return }
        continuation.finish()
        workerTask.cancel()
    }
}

// MARK: - 1. Qwen Realtime TTS (Duplex WebSocket)

public final class QwenRealtimeTts: SpeechSynthesizer, @unchecked Sendable {
    public static let wsEndpoint = "wss://dashscope.aliyuncs.com/api-ws/v1/inference"
    public static let model = TtsVendor.qwen.defaultModel

    private let apiKey: String
    private let voice: String
    private let session: URLSession

    public init(apiKey: String, voice: String, session: URLSession = VocaNet.streamingSession) {
        self.apiKey = apiKey
        self.voice = voice
        self.session = session
    }

    public func openStream(onAudio: @escaping @Sendable (Data) async -> Void) -> StreamingTtsSession {
        QwenStreamSession(apiKey: apiKey, voice: voice, urlSession: session, onAudio: onAudio)
    }

    public func synthesize(text: String, onAudio: @escaping @Sendable (Data) async -> Void) async -> TtsResult {
        await synthesizeViaStream(text: text, onAudio: onAudio)
    }

    private final class QwenStreamSession: StreamingTtsSession, @unchecked Sendable {
        private let taskId = UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()
        private let voice: String
        private let onAudio: @Sendable (Data) async -> Void
        private let aligner = LockedAligner()
        private let lock = NSLock()

        private var ws: URLSessionWebSocketTask?
        private var pending: [String] = []
        private var ready = false
        private var finishQueued = false
        private var sentAny = false
        private var cancelled = false
        private var closed = false
        private var receiveTask: Task<TtsResult, Never>?

        init(apiKey: String, voice: String, urlSession: URLSession, onAudio: @escaping @Sendable (Data) async -> Void) {
            self.voice = voice
            self.onAudio = onAudio
            guard let url = URL(string: QwenRealtimeTts.wsEndpoint) else { return }
            var req = URLRequest(url: url)
            req.setBearer(apiKey)
            let task = urlSession.webSocketTask(with: req)
            self.ws = task
            task.resume()
            sendString(Self.runTaskJson(taskId: taskId, voice: voice))
            self.receiveTask = Task { [weak self] in
                guard let self else { return .done }
                return await self.receiveLoop()
            }
        }

        func pushText(_ delta: String) async {
            let cleaned = SpeechSanitizer.cleanDelta(delta)
            guard !cleaned.isEmpty else { return }
            let frameToSend: String? = lock.withLock {
                guard !cancelled, !closed, !finishQueued else { return nil }
                if !ready {
                    pending.append(cleaned)
                    return nil
                }
                if !sentAny && cleaned.isBlank { return nil }
                sentAny = true
                return Self.continueTaskJson(taskId: taskId, text: cleaned)
            }
            if let frameToSend {
                sendString(frameToSend)
            }
        }

        func finish() async -> TtsResult {
            enum FinishAction { case cancelled, shortCircuit, sendFinish, waitOnly }
            let action: FinishAction = lock.withLock {
                if cancelled { return .cancelled }
                finishQueued = true
                if !closed && ready {
                    if sentAny { return .sendFinish }
                    closed = true
                    return .shortCircuit
                }
                return .waitOnly
            }
            switch action {
            case .cancelled:
                return .done
            case .shortCircuit:
                ws?.cancel(with: .normalClosure, reason: nil)
                receiveTask?.cancel()
                return .done
            case .sendFinish:
                sendString(Self.finishTaskJson(taskId: taskId))
            case .waitOnly:
                break
            }
            guard let receiveTask else { return .failed(ProviderFault.ttsFailed) }
            return await withTaskCancellationHandler {
                await receiveTask.value
            } onCancel: {
                self.cancel()
            }
        }

        func cancel() {
            let socket: URLSessionWebSocketTask? = lock.withLock {
                if cancelled { return nil }
                cancelled = true
                closed = true
                pending.removeAll()
                return ws
            }
            socket?.cancel(with: .normalClosure, reason: nil)
            receiveTask?.cancel()
        }

        private func sendString(_ text: String) {
            ws?.send(.string(text)) { _ in }
        }

        private func receiveLoop() async -> TtsResult {
            guard let ws else { return .failed(ProviderFault.ttsFailed) }
            while !Task.isCancelled {
                do {
                    let msg = try await receiveWithTimeout(ws: ws, seconds: 20)
                    if lock.withLock({ cancelled }) { return .done }
                    switch msg {
                    case .data(let bytes):
                        let aligned = aligner.align(bytes)
                        if !aligned.isEmpty && !lock.withLock({ cancelled }) {
                            await onAudio(aligned)
                        }
                    case .string(let raw):
                        if let terminal = handleTextEvent(raw) {
                            return terminal
                        }
                    @unknown default:
                        break
                    }
                } catch is TimeoutError {
                    lock.withLock { closed = true }
                    ws.cancel(with: .normalClosure, reason: nil)
                    return .failed(ProviderFault.ttsTimeout)
                } catch {
                    if lock.withLock({ cancelled }) { return .done }
                    let wasReady = lock.withLock {
                        closed = true
                        return ready
                    }
                    if ws.closeCode == .normalClosure && wasReady {
                        return .done
                    }
                    DiagLog.i("TTS", "qwen ws err=\(error.localizedDescription)")
                    return .failed(wasReady ? ProviderFault.ttsInterrupted : ProviderFault.ttsNetworkFailed)
                }
            }
            return .done
        }

        private func handleTextEvent(_ raw: String) -> TtsResult? {
            guard let obj = VocaNet.parseJsonObject(raw),
                  let header = obj.objField("header"),
                  let event = header.stringField("event") else {
                return nil
            }
            switch event {
            case "task-started":
                var framesToSend: [String] = []
                var closeEmpty = false
                lock.withLock {
                    if closed { return }
                    ready = true
                    if !pending.isEmpty {
                        let combined = pending.joined()
                        pending.removeAll()
                        if !combined.isBlank {
                            sentAny = true
                            framesToSend.append(Self.continueTaskJson(taskId: taskId, text: combined))
                        }
                    }
                    if finishQueued {
                        if sentAny {
                            framesToSend.append(Self.finishTaskJson(taskId: taskId))
                        } else {
                            closed = true
                            closeEmpty = true
                        }
                    }
                }
                for frame in framesToSend { sendString(frame) }
                if closeEmpty {
                    ws?.cancel(with: .normalClosure, reason: nil)
                    return .done
                }
                return nil
            case "task-finished":
                lock.withLock { closed = true }
                ws?.cancel(with: .normalClosure, reason: nil)
                return .done
            case "task-failed":
                let code = header.stringField("error_code")
                let msg = header.stringField("error_message")
                DiagLog.i("TTS", "qwen code=\(code ?? "") msg=\(String((msg ?? "").prefix(160)))")
                lock.withLock { closed = true }
                ws?.cancel(with: .normalClosure, reason: nil)
                return .failed(ttsFaultNotice(code: 0, hints: code, msg))
            default:
                return nil
            }
        }

        private static func runTaskJson(taskId: String, voice: String) -> String {
            let obj: [String: Any] = [
                "header": ["action": "run-task", "task_id": taskId, "streaming": "duplex"],
                "payload": [
                    "task_group": "audio",
                    "task": "tts",
                    "function": "SpeechSynthesizer",
                    "model": QwenRealtimeTts.model,
                    "parameters": [
                        "text_type": "PlainText",
                        "voice": voice,
                        "format": "pcm",
                        "sample_rate": Pcm.downlinkRate,
                    ],
                    "input": [String: Any](),
                ],
            ]
            return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
        }

        private static func continueTaskJson(taskId: String, text: String) -> String {
            let obj: [String: Any] = [
                "header": ["action": "continue-task", "task_id": taskId, "streaming": "duplex"],
                "payload": ["input": ["text": text]],
            ]
            return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
        }

        private static func finishTaskJson(taskId: String) -> String {
            let obj: [String: Any] = [
                "header": ["action": "finish-task", "task_id": taskId, "streaming": "duplex"],
                "payload": ["input": [String: Any]()],
            ]
            return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
        }
    }
}

// MARK: - 2. Doubao Seed-TTS 3.0 (Duplex WebSocket)

public final class DoubaoRealtimeTts: SpeechSynthesizer, @unchecked Sendable {
    public static let wsBase = "wss://voice.cn-beijing.volces.com/api/v3/text-to-speech"
    public static let model = "doubao-seed-tts-3.0"
    public static let reasonClosed = "TTS_STREAM_FINAL_REASON_CLOSED"
    private static let closeJson = #"{"event":"close"}"#

    private let apiKey: String
    private let voice: String
    private let session: URLSession

    public init(apiKey: String, voice: String, session: URLSession = VocaNet.streamingSession) {
        self.apiKey = apiKey
        self.voice = voice
        self.session = session
    }

    public func openStream(onAudio: @escaping @Sendable (Data) async -> Void) -> StreamingTtsSession {
        DoubaoStreamSession(apiKey: apiKey, voice: voice, urlSession: session, onAudio: onAudio)
    }

    public func synthesize(text: String, onAudio: @escaping @Sendable (Data) async -> Void) async -> TtsResult {
        await synthesizeViaStream(text: text, onAudio: onAudio)
    }

    private final class DoubaoStreamSession: StreamingTtsSession, @unchecked Sendable {
        private let onAudio: @Sendable (Data) async -> Void
        private let aligner = LockedAligner()
        private let lock = NSLock()

        private var ws: URLSessionWebSocketTask?
        private var pending: [String] = []
        private var ready = false
        private var finishQueued = false
        private var sentAny = false
        private var cancelled = false
        private var closed = false
        private var receiveTask: Task<TtsResult, Never>?

        init(apiKey: String, voice: String, urlSession: URLSession, onAudio: @escaping @Sendable (Data) async -> Void) {
            self.onAudio = onAudio
            let encodedVoice = VocaNet.rfc3986Encode(voice.trimmingCharacters(in: .whitespacesAndNewlines))
            guard let url = URL(string: "\(DoubaoRealtimeTts.wsBase)/\(encodedVoice)/streaming-input") else { return }
            var req = URLRequest(url: url)
            req.setValue(apiKey.trimmingCharacters(in: .whitespacesAndNewlines), forHTTPHeaderField: "X-Api-Key")
            req.setValue(UUID().uuidString.lowercased(), forHTTPHeaderField: "X-Request-Id")
            let task = urlSession.webSocketTask(with: req)
            self.ws = task
            task.resume()
            sendString(Self.initJson())
            self.receiveTask = Task { [weak self] in
                guard let self else { return .done }
                return await self.receiveLoop()
            }
        }

        func pushText(_ delta: String) async {
            let cleaned = SpeechSanitizer.cleanDelta(delta)
            guard !cleaned.isEmpty else { return }
            let frameToSend: String? = lock.withLock {
                guard !cancelled, !closed, !finishQueued else { return nil }
                if !ready {
                    pending.append(cleaned)
                    return nil
                }
                if !sentAny && cleaned.isBlank { return nil }
                sentAny = true
                return Self.textJson(cleaned)
            }
            if let frameToSend { sendString(frameToSend) }
        }

        func finish() async -> TtsResult {
            enum FinishAction { case cancelled, shortCircuit, sendClose, waitOnly }
            let action: FinishAction = lock.withLock {
                if cancelled { return .cancelled }
                finishQueued = true
                if !closed && ready {
                    if sentAny { return .sendClose }
                    closed = true
                    return .shortCircuit
                }
                return .waitOnly
            }
            switch action {
            case .cancelled:
                return .done
            case .shortCircuit:
                ws?.cancel(with: .normalClosure, reason: nil)
                receiveTask?.cancel()
                return .done
            case .sendClose:
                sendString(DoubaoRealtimeTts.closeJson)
            case .waitOnly:
                break
            }
            guard let receiveTask else { return .failed(ProviderFault.ttsFailed) }
            return await withTaskCancellationHandler {
                await receiveTask.value
            } onCancel: {
                self.cancel()
            }
        }

        func cancel() {
            let socket: URLSessionWebSocketTask? = lock.withLock {
                if cancelled { return nil }
                cancelled = true
                closed = true
                pending.removeAll()
                return ws
            }
            socket?.cancel(with: .normalClosure, reason: nil)
            receiveTask?.cancel()
        }

        private func sendString(_ text: String) {
            ws?.send(.string(text)) { _ in }
        }

        private func receiveLoop() async -> TtsResult {
            guard let ws else { return .failed(ProviderFault.ttsFailed) }
            while !Task.isCancelled {
                do {
                    let msg = try await receiveWithTimeout(ws: ws, seconds: 45)
                    if lock.withLock({ cancelled }) { return .done }
                    guard case .string(let raw) = msg, let obj = VocaNet.parseJsonObject(raw) else { continue }
                    switch obj.stringField("event") {
                    case "ready":
                        var frames: [String] = []
                        var closeEmpty = false
                        lock.withLock {
                            if closed { return }
                            ready = true
                            if !pending.isEmpty {
                                let combined = pending.joined()
                                pending.removeAll()
                                if !combined.isBlank {
                                    sentAny = true
                                    frames.append(Self.textJson(combined))
                                }
                            }
                            if finishQueued {
                                if sentAny {
                                    frames.append(DoubaoRealtimeTts.closeJson)
                                } else {
                                    closed = true
                                    closeEmpty = true
                                }
                            }
                        }
                        for f in frames { sendString(f) }
                        if closeEmpty {
                            ws.cancel(with: .normalClosure, reason: nil)
                            return .done
                        }
                    case "audio":
                        if let b64 = obj.nonBlankStringField("audio") {
                            let pcm = Pcm.decodeBase64(b64)
                            let aligned = aligner.align(pcm)
                            if !aligned.isEmpty && !lock.withLock({ cancelled }) {
                                await onAudio(aligned)
                            }
                        }
                    case "final":
                        if obj.stringField("reason") == DoubaoRealtimeTts.reasonClosed {
                            lock.withLock { closed = true }
                            ws.cancel(with: .normalClosure, reason: nil)
                            return .done
                        }
                    case "error":
                        let err = obj.objField("error")
                        let code = err?.stringField("code")
                        let message = err?.stringField("message")
                        DiagLog.i("TTS", "doubao code=\(code ?? "") msg=\(String((message ?? "").prefix(160)))")
                        lock.withLock { closed = true }
                        ws.cancel(with: .normalClosure, reason: nil)
                        return .failed(ttsFaultNotice(code: 0, hints: code, message))
                    default:
                        break
                    }
                } catch is TimeoutError {
                    lock.withLock { closed = true }
                    ws.cancel(with: .normalClosure, reason: nil)
                    return .failed(ProviderFault.ttsTimeout)
                } catch {
                    if lock.withLock({ cancelled }) { return .done }
                    lock.withLock { closed = true }
                    if ws.closeCode == .normalClosure { return .done }
                    DiagLog.i("TTS", "doubao ws err=\(error.localizedDescription)")
                    return .failed(ProviderFault.ttsNetworkFailed)
                }
            }
            return .done
        }

        private static func initJson() -> String {
            let obj: [String: Any] = [
                "event": "init",
                "model_id": DoubaoRealtimeTts.model,
                "output_format": [
                    "format": "pcm",
                    "sample_rate": Pcm.downlinkRate,
                ],
            ]
            return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
        }

        private static func textJson(_ content: String) -> String {
            let obj: [String: Any] = ["event": "text", "content": content]
            return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
        }
    }
}

// MARK: - 3. Tencent Realtime TTS (HMAC-SHA1 WebSocket)

public final class TencentRealtimeTts: SpeechSynthesizer, @unchecked Sendable {
    public static let host = "tts.cloud.tencent.com"
    public static let path = "/stream_wsv2"
    public static let action = "TextToStreamAudioWSv2"

    private let appId: String
    private let secretId: String
    private let secretKey: String
    private let voiceType: String
    private let session: URLSession

    public init(
        appId: String,
        secretId: String,
        secretKey: String,
        voiceType: String,
        session: URLSession = VocaNet.streamingSession
    ) {
        self.appId = appId
        self.secretId = secretId
        self.secretKey = secretKey
        self.voiceType = voiceType
        self.session = session
    }

    public func openStream(onAudio: @escaping @Sendable (Data) async -> Void) -> StreamingTtsSession {
        TencentStreamSession(
            appId: appId,
            secretId: secretId,
            secretKey: secretKey,
            voiceType: voiceType,
            urlSession: session,
            onAudio: onAudio
        )
    }

    public func synthesize(text: String, onAudio: @escaping @Sendable (Data) async -> Void) async -> TtsResult {
        await synthesizeViaStream(text: text, onAudio: onAudio)
    }

    public static func buildUrl(
        appId: String,
        secretId: String,
        secretKey: String,
        voiceType: String,
        sessionId: String = UUID().uuidString.lowercased(),
        nowSeconds: Int64 = Int64(Date().timeIntervalSince1970)
    ) -> URL? {
        let params: [String: String] = [
            "Action": action,
            "AppId": appId.trimmingCharacters(in: .whitespacesAndNewlines),
            "Codec": "pcm",
            "Expired": String(nowSeconds + 3_600),
            "SampleRate": String(Pcm.downlinkRate),
            "SecretId": secretId.trimmingCharacters(in: .whitespacesAndNewlines),
            "SessionId": sessionId,
            "Timestamp": String(nowSeconds),
            "VoiceType": voiceType.trimmingCharacters(in: .whitespacesAndNewlines),
        ]
        let sorted = params.sorted { $0.key < $1.key }
        let signQuery = sorted.map { "\($0.key)=\($0.value)" }.joined(separator: "&")
        let origin = "GET\(host)\(path)?\(signQuery)"
        let signature = VocaNet.hmacSha1Base64(secret: secretKey.trimmingCharacters(in: .whitespacesAndNewlines), message: origin)
        let encodedQuery = sorted.map { "\($0.key)=\(VocaNet.rfc3986Encode($0.value))" }.joined(separator: "&")
        return URL(string: "wss://\(host)\(path)?\(encodedQuery)&Signature=\(VocaNet.rfc3986Encode(signature))")
    }

    private final class TencentStreamSession: StreamingTtsSession, @unchecked Sendable {
        private let sessionId = UUID().uuidString.lowercased()
        private let onAudio: @Sendable (Data) async -> Void
        private let aligner = LockedAligner()
        private let lock = NSLock()

        private var ws: URLSessionWebSocketTask?
        private var pending: [String] = []
        private var ready = false
        private var finishQueued = false
        private var sentAny = false
        private var cancelled = false
        private var closed = false
        private var receiveTask: Task<TtsResult, Never>?

        init(
            appId: String,
            secretId: String,
            secretKey: String,
            voiceType: String,
            urlSession: URLSession,
            onAudio: @escaping @Sendable (Data) async -> Void
        ) {
            self.onAudio = onAudio
            guard let url = TencentRealtimeTts.buildUrl(
                appId: appId,
                secretId: secretId,
                secretKey: secretKey,
                voiceType: voiceType,
                sessionId: sessionId
            ) else {
                return
            }
            let task = urlSession.webSocketTask(with: url)
            self.ws = task
            task.resume()
            self.receiveTask = Task { [weak self] in
                guard let self else { return .done }
                return await self.receiveLoop()
            }
        }

        func pushText(_ delta: String) async {
            let cleaned = SpeechSanitizer.cleanDelta(delta)
            guard !cleaned.isEmpty else { return }
            let frameToSend: String? = lock.withLock {
                guard !cancelled, !closed, !finishQueued else { return nil }
                if !ready {
                    pending.append(cleaned)
                    return nil
                }
                if !sentAny && cleaned.isBlank { return nil }
                sentAny = true
                return Self.synthesisFrame(sessionId: sessionId, data: cleaned)
            }
            if let frameToSend { sendString(frameToSend) }
        }

        func finish() async -> TtsResult {
            enum FinishAction { case cancelled, shortCircuit, sendComplete, waitOnly }
            let action: FinishAction = lock.withLock {
                if cancelled { return .cancelled }
                finishQueued = true
                if !closed && ready {
                    if sentAny { return .sendComplete }
                    closed = true
                    return .shortCircuit
                }
                return .waitOnly
            }
            switch action {
            case .cancelled:
                return .done
            case .shortCircuit:
                ws?.cancel(with: .normalClosure, reason: nil)
                receiveTask?.cancel()
                return .done
            case .sendComplete:
                sendString(Self.completeFrame(sessionId: sessionId))
            case .waitOnly:
                break
            }
            guard let receiveTask else { return .failed(ProviderFault.ttsFailed) }
            return await withTaskCancellationHandler {
                await receiveTask.value
            } onCancel: {
                self.cancel()
            }
        }

        func cancel() {
            let socket: URLSessionWebSocketTask? = lock.withLock {
                if cancelled { return nil }
                cancelled = true
                closed = true
                pending.removeAll()
                return ws
            }
            socket?.cancel(with: .normalClosure, reason: nil)
            receiveTask?.cancel()
        }

        private func sendString(_ text: String) {
            ws?.send(.string(text)) { _ in }
        }

        private func receiveLoop() async -> TtsResult {
            guard let ws else { return .failed(ProviderFault.ttsFailed) }
            while !Task.isCancelled {
                do {
                    let msg = try await receiveWithTimeout(ws: ws, seconds: 20)
                    if lock.withLock({ cancelled }) { return .done }
                    switch msg {
                    case .data(let bytes):
                        let aligned = aligner.align(bytes)
                        if !aligned.isEmpty && !lock.withLock({ cancelled }) {
                            await onAudio(aligned)
                        }
                    case .string(let raw):
                        if let terminal = handleText(raw) {
                            return terminal
                        }
                    @unknown default:
                        break
                    }
                } catch is TimeoutError {
                    lock.withLock { closed = true }
                    ws.cancel(with: .normalClosure, reason: nil)
                    return .failed(ProviderFault.ttsTimeout)
                } catch {
                    if lock.withLock({ cancelled }) { return .done }
                    let wasReady = lock.withLock {
                        closed = true
                        return ready
                    }
                    if ws.closeCode == .normalClosure && wasReady { return .done }
                    DiagLog.i("TTS", "tencent ws err=\(error.localizedDescription)")
                    return .failed(wasReady ? ProviderFault.ttsInterrupted : ProviderFault.ttsNetworkFailed)
                }
            }
            return .done
        }

        private func handleText(_ raw: String) -> TtsResult? {
            guard let obj = VocaNet.parseJsonObject(raw) else { return nil }
            if let code = obj.intField("code"), code != 0 {
                let msg = obj.stringField("message")
                DiagLog.i("TTS", "tencent code=\(code) msg=\(String((msg ?? "").prefix(160)))")
                lock.withLock { closed = true }
                ws?.cancel(with: .normalClosure, reason: nil)
                return .failed(Self.faultNotice(code: code, message: msg))
            }
            if obj.intField("ready") == 1 {
                var frames: [String] = []
                var closeEmpty = false
                lock.withLock {
                    if closed { return }
                    ready = true
                    if !pending.isEmpty {
                        let combined = pending.joined()
                        pending.removeAll()
                        if !combined.isBlank {
                            sentAny = true
                            frames.append(Self.synthesisFrame(sessionId: sessionId, data: combined))
                        }
                    }
                    if finishQueued {
                        if sentAny {
                            frames.append(Self.completeFrame(sessionId: sessionId))
                        } else {
                            closed = true
                            closeEmpty = true
                        }
                    }
                }
                for f in frames { sendString(f) }
                if closeEmpty {
                    ws?.cancel(with: .normalClosure, reason: nil)
                    return .done
                }
            }
            if obj.intField("final") == 1 {
                lock.withLock { closed = true }
                ws?.cancel(with: .normalClosure, reason: nil)
                return .done
            }
            return nil
        }

        private static func synthesisFrame(sessionId: String, data: String) -> String {
            let obj: [String: Any] = [
                "session_id": sessionId,
                "message_id": UUID().uuidString.lowercased(),
                "action": "ACTION_SYNTHESIS",
                "data": data,
            ]
            return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
        }

        private static func completeFrame(sessionId: String) -> String {
            let obj: [String: Any] = [
                "session_id": sessionId,
                "message_id": UUID().uuidString.lowercased(),
                "action": "ACTION_COMPLETE",
                "data": "",
            ]
            return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
        }

        private static func faultNotice(code: Int, message: String?) -> String {
            switch code {
            case 4001, 4002, 4003, 10003: return "语音合成：\(ProviderFault.key)"
            case 3022, 4004, 4005: return "语音合成：\(ProviderFault.quota)"
            case 4006, 10002: return "语音合成：\(ProviderFault.busy)"
            case 3009, 10001: return "语音合成：\(ProviderFault.config)"
            default: return ttsFaultNotice(code: 0, hints: String(code), message)
            }
        }
    }
}

// MARK: - 4. Gemini REST TTS

public final class GeminiRestTts: SentencePipelinedTts, @unchecked Sendable {
    public static let endpointBase = "https://generativelanguage.googleapis.com/v1beta/models"

    private let apiKey: String
    private let voice: String
    private let model: String
    private let session: URLSession

    public init(
        apiKey: String,
        voice: String,
        model: String = TtsVendor.gemini.defaultModel,
        session: URLSession = VocaNet.sharedSession
    ) {
        self.apiKey = apiKey
        self.voice = voice
        self.model = model
        self.session = session
        super.init()
    }

    public override func synthesizeSentence(
        _ sentence: String,
        onAudio: @escaping @Sendable (Data) async -> Void
    ) async -> TtsResult {
        let key = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: "\(Self.endpointBase)/\(model):generateContent?key=\(VocaNet.rfc3986Encode(key))") else {
            return .failed(ProviderFault.ttsFailed)
        }
        let bodyObj: [String: Any] = [
            "contents": [["parts": [["text": sentence]]]],
            "generationConfig": [
                "responseModalities": ["AUDIO"],
                "speechConfig": [
                    "voiceConfig": [
                        "prebuiltVoiceConfig": ["voiceName": voice]
                    ]
                ],
            ],
        ]
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(bodyObj)

        do {
            let (data, http) = try await VocaNet.data(for: req, session: session)
            let raw = String(decoding: data, as: UTF8.self)
            if !(200...299).contains(http.statusCode) {
                DiagLog.i("TTS", "gemini http=\(http.statusCode) body=\(String(raw.prefix(180)))")
                return .failed(ttsFaultNotice(code: http.statusCode, hints: raw))
            }
            guard let pcm = Self.extractPcm(raw), !pcm.isEmpty else {
                return .failed(ProviderFault.ttsInvalidResponse)
            }
            await onAudio(pcm)
            return .done
        } catch is CancellationError {
            return .done
        } catch {
            DiagLog.i("TTS", "gemini err=\(error.localizedDescription)")
            return .failed(
                ProviderFault.classifyException(
                    error,
                    networkNotice: ProviderFault.ttsNetworkFailed,
                    fallbackNotice: ProviderFault.ttsFailed
                )
            )
        }
    }

    public static func extractPcm(_ raw: String) -> Data? {
        guard let root = VocaNet.parseJsonObject(raw),
              let candidates = root.arrayField("candidates"),
              let first = candidates.first as? [String: Any],
              let parts = first.objField("content")?.arrayField("parts") else {
            return nil
        }
        for item in parts {
            if let b64 = (item as? [String: Any])?.objField("inlineData")?.nonBlankStringField("data") {
                let decoded = Pcm.decodeBase64(b64)
                guard !decoded.isEmpty else { return nil }
                return unwrapWavOrRawPcm(decoded)
            }
        }
        return nil
    }
}

// MARK: - 5. OpenAI Realtime TTS (Per-Sentence WebSocket)

public final class OpenAiRealtimeTts: SentencePipelinedTts, @unchecked Sendable {
    public static let wsEndpointBase = "wss://api.openai.com/v1/realtime"
    private static let verbatimInstructions =
        "You are a text-to-speech narrator. Read the exact user text verbatim in a natural spoken voice. Do not add, omit, or reply."

    private let apiKey: String
    private let voice: String
    private let model: String
    private let session: URLSession

    public init(
        apiKey: String,
        voice: String,
        model: String = TtsVendor.openAi.defaultModel,
        session: URLSession = VocaNet.streamingSession
    ) {
        self.apiKey = apiKey
        self.voice = voice
        self.model = model
        self.session = session
        super.init()
    }

    public override func synthesizeSentence(
        _ sentence: String,
        onAudio: @escaping @Sendable (Data) async -> Void
    ) async -> TtsResult {
        guard let url = URL(string: "\(Self.wsEndpointBase)?model=\(VocaNet.rfc3986Encode(model))") else {
            return .failed(ProviderFault.ttsFailed)
        }
        var req = URLRequest(url: url)
        req.setBearer(apiKey)
        let ws = session.webSocketTask(with: req)
        ws.resume()
        defer { ws.cancel(with: .normalClosure, reason: nil) }

        do {
            try await ws.send(.string(Self.sessionUpdateJson(voice: voice, model: model)))
            try await ws.send(.string(Self.userItemJson(text: sentence)))
            try await ws.send(.string(Self.responseCreateJson()))

            while !Task.isCancelled {
                let msg = try await receiveWithTimeout(ws: ws, seconds: 20)
                guard case .string(let raw) = msg, let obj = VocaNet.parseJsonObject(raw) else { continue }
                switch obj.stringField("type") {
                case "response.output_audio.delta", "response.audio.delta":
                    if let b64 = obj.nonBlankStringField("delta") {
                        let pcm = Pcm.decodeBase64(b64)
                        if !pcm.isEmpty { await onAudio(pcm) }
                    }
                case "response.done":
                    if let resp = obj.objField("response"), resp.stringField("status") == "failed" {
                        let err = resp.objField("status_details")?.objField("error")
                        let code = err?.stringField("code")
                        let message = err?.stringField("message")
                        DiagLog.i("TTS", "openai code=\(code ?? "") msg=\(String((message ?? "").prefix(160)))")
                        return .failed(ttsFaultNotice(code: 0, hints: code, message))
                    }
                    return .done
                case "error":
                    let err = obj.objField("error")
                    let code = err?.stringField("code")
                    let message = err?.stringField("message")
                    DiagLog.i("TTS", "openai code=\(code ?? "") msg=\(String((message ?? "").prefix(160)))")
                    return .failed(ttsFaultNotice(code: 0, hints: code, message))
                default:
                    break
                }
            }
            return .done
        } catch is CancellationError {
            return .done
        } catch is TimeoutError {
            return .failed(ProviderFault.ttsTimeout)
        } catch {
            DiagLog.i("TTS", "openai ws err=\(error.localizedDescription)")
            return .failed(ProviderFault.ttsNetworkFailed)
        }
    }

    private static func sessionUpdateJson(voice: String, model: String) -> String {
        let obj: [String: Any] = [
            "type": "session.update",
            "session": [
                "type": "realtime",
                "model": model,
                "output_modalities": ["audio"],
                "instructions": verbatimInstructions,
                "audio": [
                    "output": [
                        "format": ["type": "audio/pcm", "rate": Pcm.downlinkRate],
                        "voice": voice,
                    ]
                ],
            ],
        ]
        return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
    }

    private static func userItemJson(text: String) -> String {
        let obj: [String: Any] = [
            "type": "conversation.item.create",
            "item": [
                "type": "message",
                "role": "user",
                "content": [["type": "input_text", "text": text]],
            ],
        ]
        return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
    }

    private static func responseCreateJson() -> String {
        let obj: [String: Any] = [
            "type": "response.create",
            "response": ["output_modalities": ["audio"]],
        ]
        return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
    }
}

// MARK: - 6. Azure Neural REST TTS (SSML)

public final class AzureRestTts: SentencePipelinedTts, @unchecked Sendable {
    public static let outputFormat = "riff-24khz-16bit-mono-pcm"

    private let key: String
    private let region: String
    private let voice: String
    private let session: URLSession

    public init(
        key: String,
        region: String,
        voice: String,
        session: URLSession = VocaNet.sharedSession
    ) {
        self.key = key
        self.region = region
        self.voice = voice
        self.session = session
        super.init()
    }

    public override func synthesizeSentence(
        _ sentence: String,
        onAudio: @escaping @Sendable (Data) async -> Void
    ) async -> TtsResult {
        let reg = region.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard let url = URL(string: "https://\(reg).tts.speech.microsoft.com/cognitiveservices/v1") else {
            return .failed(ProviderFault.ttsFailed)
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue(key.trimmingCharacters(in: .whitespacesAndNewlines), forHTTPHeaderField: "Ocp-Apim-Subscription-Key")
        req.setValue("application/ssml+xml", forHTTPHeaderField: "Content-Type")
        req.setValue(Self.outputFormat, forHTTPHeaderField: "X-Microsoft-OutputFormat")
        req.setValue("voca", forHTTPHeaderField: "User-Agent")
        req.httpBody = Data(Self.ssml(voice: voice, text: sentence).utf8)

        do {
            let (data, http) = try await VocaNet.data(for: req, session: session)
            if !(200...299).contains(http.statusCode) {
                let raw = String(decoding: data, as: UTF8.self)
                DiagLog.i("TTS", "azure http=\(http.statusCode) body=\(String(raw.prefix(180)))")
                return .failed(ttsFaultNotice(code: http.statusCode, hints: raw))
            }
            guard let pcm = stripWavHeaderOrNull(data) else {
                return .failed(ProviderFault.ttsInvalidResponse)
            }
            await onAudio(pcm)
            return .done
        } catch is CancellationError {
            return .done
        } catch {
            DiagLog.i("TTS", "azure err=\(error.localizedDescription)")
            return .failed(
                ProviderFault.classifyException(
                    error,
                    networkNotice: ProviderFault.ttsNetworkFailed,
                    fallbackNotice: ProviderFault.ttsFailed
                )
            )
        }
    }

    public static func ssml(voice: String, text: String) -> String {
        let escaped = text
            .replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
        return "<speak version=\"1.0\" xmlns=\"http://www.w3.org/2001/10/synthesis\" xml:lang=\"en-US\">"
            + "<voice name=\"\(voice)\">\(escaped)</voice></speak>"
    }
}
