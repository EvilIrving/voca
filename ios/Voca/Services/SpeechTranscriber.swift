import Foundation

/// 单轮录完提交给语音识别的载荷：同时携带 16 kHz PCM 与 OGG/Opus（编码器不可用时可为空）。
public struct RecordedAudio: Sendable {
    public let pcm16k: Data
    public let oggOpus: Data?

    public var hasOgg: Bool {
        guard let ogg = oggOpus else { return false }
        return !ogg.isEmpty
    }

    public var isEmpty: Bool {
        pcm16k.isEmpty && !hasOgg
    }

    public init(pcm16k: Data, oggOpus: Data? = nil) {
        self.pcm16k = pcm16k
        self.oggOpus = oggOpus
    }
}

public enum TranscribeOutcome: Hashable, Sendable {
    case done(String)
    case empty
    case failed(String)
}

/// 语音识别唯一内部接口：客户端与界面层不写供应商分支。
public protocol SpeechTranscriber: Sendable {
    func transcribe(_ audio: RecordedAudio) async -> TranscribeOutcome
}

public enum SpeechTranscriberFactory {
    public static let sharedSession: URLSession = VocaNet.makeSession(requestTimeout: 45, resourceTimeout: 90)

    public static func create(
        _ settings: AsrSettings,
        session: URLSession = sharedSession
    ) -> SpeechTranscriber? {
        guard let vendor = settings.provider, settings.ready(vendor) else { return nil }
        switch vendor {
        case .qwen:
            return QwenFlashTranscriber(apiKey: settings.qwenApiKey, session: session)
        case .doubao:
            return DoubaoFlashTranscriber(apiKey: settings.doubaoApiKey, session: session)
        case .tencent:
            return TencentRealtimeTranscriber(
                appId: settings.tencentAppId,
                secretId: settings.tencentSecretId,
                secretKey: settings.tencentSecretKey,
                session: session
            )
        case .gemini:
            return GeminiRestTranscriber(
                apiKey: settings.geminiKey,
                model: AsrVendor.gemini.defaultModel,
                session: session
            )
        case .openAi:
            return OpenAiTranscriber(apiKey: settings.openAiKey, session: session)
        }
    }
}

// MARK: - Shared ASR Helpers

private func clipPcmForSpec(_ pcm16k: Data, spec: AsrSpec) -> Data {
    let limit = spec.maxAudioSec * Pcm.uplinkRate * 2
    guard limit > 0, pcm16k.count > limit else { return pcm16k }
    return pcm16k.prefix(limit)
}

func asrFaultNotice(code: Int, hints: String?...) -> String {
    if let mapped = ProviderFault.classifyHttpList(code: code, hints: hints) {
        return "语音识别：\(mapped)"
    }
    return ProviderFault.asrFailed
}

private func failOrThrowTransient(code: Int, hints: String?...) throws -> TranscribeOutcome {
    let notice: String
    if let mapped = ProviderFault.classifyHttpList(code: code, hints: hints) {
        notice = "语音识别：\(mapped)"
    } else {
        notice = ProviderFault.asrFailed
    }
    if code == 502 || code == 503 || code == 504 {
        throw VocaHttpTransientError(statusCode: code, notice: notice)
    }
    return .failed(notice)
}

private func runAsrRequest(
    vendor: String,
    operation: () async throws -> TranscribeOutcome
) async -> TranscribeOutcome {
    do {
        return try await VocaNet.withRetry(
            maxAttempts: 2,
            initialDelayMs: 300,
            shouldRetry: { VocaNet.isTransientNetworkError($0) }
        ) { _ in
            try await operation()
        }
    } catch is CancellationError {
        return .failed(ProviderFault.asrInterrupted)
    } catch let transient as VocaHttpTransientError {
        return .failed(transient.notice)
    } catch {
        DiagLog.i("ASR", "\(vendor) err=\(error.localizedDescription)")
        return .failed(
            ProviderFault.classifyException(
                error,
                networkNotice: ProviderFault.networkFailed,
                fallbackNotice: ProviderFault.asrFailed
            )
        )
    }
}

// MARK: - 1. Qwen Flash ASR

public final class QwenFlashTranscriber: SpeechTranscriber, @unchecked Sendable {
    public static let endpoint = "https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation"
    public static let model = AsrVendor.qwen.defaultModel
    private static let oggSampleRate = 48_000

    private let apiKey: String
    private let session: URLSession

    public init(apiKey: String, session: URLSession = VocaNet.sharedSession) {
        self.apiKey = apiKey
        self.session = session
    }

    public func transcribe(_ audio: RecordedAudio) async -> TranscribeOutcome {
        if audio.isEmpty { return .empty }
        guard let request = buildRequest(audio: audio) else {
            return .failed(ProviderFault.asrFailed)
        }
        return await runAsrRequest(vendor: "qwen") { [session] in
            let (data, http) = try await VocaNet.data(for: request, session: session)
            let raw = String(decoding: data, as: UTF8.self)
            if !(200...299).contains(http.statusCode) {
                if Self.isNoWordsResponse(raw) { return .empty }
                DiagLog.i("ASR", "qwen http=\(http.statusCode) body=\(String(raw.prefix(180)))")
                return try failOrThrowTransient(code: http.statusCode, hints: raw)
            }
            return Self.parseResponse(raw)
        }
    }

    private func buildRequest(audio: RecordedAudio) -> URLRequest? {
        guard let url = URL(string: Self.endpoint) else { return nil }
        let spec = ProviderRegistry.asr(.qwen)
        let useOgg = spec.supportsOpus && audio.hasOgg
        let mime = useOgg ? "audio/ogg" : "audio/wav"
        let format = useOgg ? "ogg" : "wav"
        let sampleRate = useOgg ? Self.oggSampleRate : Pcm.uplinkRate
        let payload = useOgg ? (audio.oggOpus ?? Data()) : Pcm.wavBytes(pcm: clipPcmForSpec(audio.pcm16k, spec: spec))
        let dataUri = "data:\(mime);base64,\(Pcm.encodeBase64(payload))"

        let bodyObj: [String: Any] = [
            "model": Self.model,
            "input": [
                "messages": [
                    [
                        "role": "user",
                        "content": [["audio": dataUri]],
                    ]
                ]
            ],
            "parameters": [
                "format": format,
                "sample_rate": sampleRate,
            ],
        ]
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setBearer(apiKey)
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("disable", forHTTPHeaderField: "X-DashScope-SSE")
        req.httpBody = VocaNet.encodeJson(bodyObj)
        return req
    }

    private static func isNoWordsResponse(_ raw: String) -> Bool {
        guard let root = VocaNet.parseJsonObject(raw) else { return false }
        let msg = root.stringField("message") ?? ""
        return msg.localizedCaseInsensitiveContains("ASR_RESPONSE_HAVE_NO_WORDS")
    }

    public static func parseResponse(_ raw: String) -> TranscribeOutcome {
        guard let root = VocaNet.parseJsonObject(raw) else {
            return .failed(ProviderFault.asrInvalidResponse)
        }
        if let errCode = root.nonBlankStringField("code") {
            let errMsg = root.stringField("message")
            if errMsg?.localizedCaseInsensitiveContains("ASR_RESPONSE_HAVE_NO_WORDS") == true {
                return .empty
            }
            DiagLog.i("ASR", "qwen code=\(errCode) msg=\(String((errMsg ?? "").prefix(160)))")
            return .failed(asrFaultNotice(code: 0, hints: errCode, errMsg))
        }
        guard let output = root.objField("output") else { return .empty }
        let text = extractOutputText(output) ?? extractOutputText(output.objField("output")) ?? ""
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? .empty : .done(trimmed)
    }

    private static func extractOutputText(_ node: [String: Any]?) -> String? {
        guard let node else { return nil }
        if let direct = node.nonBlankStringField("text") { return direct }
        if let sentence = node.objField("sentence")?.nonBlankStringField("text") { return sentence }
        if let sentences = node.arrayField("sentences") {
            let joined = sentences.compactMap { item in
                (item as? [String: Any])?.nonBlankStringField("text")
            }.joined(separator: " ").trimmingCharacters(in: .whitespacesAndNewlines)
            if !joined.isEmpty { return joined }
        }
        return nil
    }
}

// MARK: - 2. Doubao Flash ASR

public final class DoubaoFlashTranscriber: SpeechTranscriber, @unchecked Sendable {
    public static let endpoint = "https://openspeech.bytedance.com/api/v3/auc/bigmodel/recognize/flash"
    public static let resourceId = AsrVendor.doubao.defaultModel
    public static let statusOk = "20000000"
    public static let statusSilent = "20000003"

    private let apiKey: String
    private let session: URLSession

    public init(apiKey: String, session: URLSession = VocaNet.sharedSession) {
        self.apiKey = apiKey
        self.session = session
    }

    public func transcribe(_ audio: RecordedAudio) async -> TranscribeOutcome {
        if audio.isEmpty { return .empty }
        guard let request = buildRequest(audio: audio) else {
            return .failed(ProviderFault.asrFailed)
        }
        return await runAsrRequest(vendor: "doubao") { [session] in
            let (data, http) = try await VocaNet.data(for: request, session: session)
            let raw = String(decoding: data, as: UTF8.self)
            let apiStatus = http.value(forHTTPHeaderField: "X-Api-Status-Code")
            let apiMessage = http.value(forHTTPHeaderField: "X-Api-Message")
            if !(200...299).contains(http.statusCode) {
                DiagLog.i("ASR", "doubao http=\(http.statusCode) status=\(apiStatus ?? "") msg=\(String((apiMessage ?? "").prefix(120)))")
                return try failOrThrowTransient(code: http.statusCode, hints: apiStatus, apiMessage, raw)
            }
            return Self.parseResponse(raw: raw, apiStatus: apiStatus, apiMessage: apiMessage)
        }
    }

    private func buildRequest(audio: RecordedAudio) -> URLRequest? {
        guard let url = URL(string: Self.endpoint) else { return nil }
        let spec = ProviderRegistry.asr(.doubao)
        let useOgg = spec.supportsOpus && audio.hasOgg
        let format = useOgg ? "ogg" : "wav"
        let payload = useOgg ? (audio.oggOpus ?? Data()) : Pcm.wavBytes(pcm: clipPcmForSpec(audio.pcm16k, spec: spec))
        let bodyObj: [String: Any] = [
            "user": ["uid": "voca"],
            "audio": [
                "format": format,
                "data": Pcm.encodeBase64(payload),
            ],
            "request": [
                "model_name": "bigmodel",
                "enable_itn": true,
                "enable_punc": true,
            ],
        ]
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue(apiKey.trimmingCharacters(in: .whitespacesAndNewlines), forHTTPHeaderField: "X-Api-Key")
        req.setValue(Self.resourceId, forHTTPHeaderField: "X-Api-Resource-Id")
        req.setValue(UUID().uuidString.lowercased(), forHTTPHeaderField: "X-Api-Request-Id")
        req.setValue("-1", forHTTPHeaderField: "X-Api-Sequence")
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(bodyObj)
        return req
    }

    public static func parseResponse(raw: String, apiStatus: String?, apiMessage: String?) -> TranscribeOutcome {
        if apiStatus == statusSilent { return .empty }
        if let st = apiStatus, !st.isBlank, st != statusOk {
            DiagLog.i("ASR", "doubao status=\(st) msg=\(String((apiMessage ?? "").prefix(120)))")
            return .failed(asrFaultNotice(code: 0, hints: st, apiMessage, raw))
        }
        guard let root = VocaNet.parseJsonObject(raw) else {
            return .failed(ProviderFault.asrInvalidResponse)
        }
        let text = root.objField("result")?.nonBlankStringField("text") ?? ""
        return text.isEmpty ? .empty : .done(text)
    }
}

// MARK: - 3. Tencent Realtime ASR (HMAC-SHA1 WebSocket)

public final class TencentRealtimeTranscriber: SpeechTranscriber, @unchecked Sendable {
    public static let host = "asr.cloud.tencent.com"
    public static let pathPrefix = "/asr/v2/"
    public static let engineModelType = AsrVendor.tencent.defaultModel
    public static let voiceFormatPcm = "1"
    public static let endFrame = #"{"type":"end"}"#
    public static let chunkBytes = 6_400

    private let appId: String
    private let secretId: String
    private let secretKey: String
    private let session: URLSession

    public init(
        appId: String,
        secretId: String,
        secretKey: String,
        session: URLSession = VocaNet.sharedSession
    ) {
        self.appId = appId
        self.secretId = secretId
        self.secretKey = secretKey
        self.session = session
    }

    public static func buildUrl(
        appId: String,
        secretId: String,
        secretKey: String,
        voiceId: String = UUID().uuidString.lowercased(),
        nowSeconds: Int64 = Int64(Date().timeIntervalSince1970),
        nonce: Int = Int.random(in: 100_000...999_999)
    ) -> URL? {
        let cleanAppId = appId.trimmingCharacters(in: .whitespacesAndNewlines)
        let params: [String: String] = [
            "engine_model_type": engineModelType,
            "expired": String(nowSeconds + 3_600),
            "nonce": String(nonce),
            "secretid": secretId.trimmingCharacters(in: .whitespacesAndNewlines),
            "timestamp": String(nowSeconds),
            "voice_format": voiceFormatPcm,
            "voice_id": voiceId,
        ]
        let sorted = params.sorted { $0.key < $1.key }
        let signQuery = sorted.map { "\($0.key)=\($0.value)" }.joined(separator: "&")
        let origin = "\(host)\(pathPrefix)\(cleanAppId)?\(signQuery)"
        let signature = VocaNet.hmacSha1Base64(secret: secretKey.trimmingCharacters(in: .whitespacesAndNewlines), message: origin)
        let encodedQuery = sorted.map { "\($0.key)=\(VocaNet.rfc3986Encode($0.value))" }.joined(separator: "&")
        return URL(string: "wss://\(host)\(pathPrefix)\(cleanAppId)?\(encodedQuery)&signature=\(VocaNet.rfc3986Encode(signature))")
    }

    public func transcribe(_ audio: RecordedAudio) async -> TranscribeOutcome {
        let pcm = clipPcmForSpec(audio.pcm16k, spec: ProviderRegistry.asr(.tencent))
        if pcm.isEmpty { return .empty }
        guard let url = Self.buildUrl(appId: appId, secretId: secretId, secretKey: secretKey) else {
            return .failed(ProviderFault.asrFailed)
        }

        let ws = session.webSocketTask(with: url)
        ws.resume()
        defer { ws.cancel(with: .normalClosure, reason: nil) }

        var slices: [Int: (sliceType: Int, text: String)] = [:]

        // 1. 等待握手回执 code == 0
        do {
            let handshake = try await receiveWithTimeout(ws: ws, seconds: 10)
            if case .string(let text) = handshake, let root = VocaNet.parseJsonObject(text) {
                if let code = root.intField("code"), code != 0 {
                    let msg = root.stringField("message")
                    DiagLog.i("ASR", "tencent handshake code=\(code) msg=\(String((msg ?? "").prefix(160)))")
                    return .failed(Self.faultNotice(code: code, message: msg))
                }
                Self.mergeResult(root: root, slices: &slices)
                if root.intField("final") == 1 {
                    return Self.finalize(slices: slices)
                }
            }
        } catch is CancellationError {
            return .failed(ProviderFault.asrInterrupted)
        } catch {
            DiagLog.i("ASR", "tencent handshake err=\(error.localizedDescription)")
            return .failed(ProviderFault.networkFailed)
        }

        // 2. 启动后台收包任务，并行按 6400 字节分片发送音频 + end 帧
        let receiveTask = Task<TranscribeOutcome, Never> {
            var localSlices = slices
            while !Task.isCancelled {
                do {
                    let msg = try await receiveWithTimeout(ws: ws, seconds: 25)
                    guard case .string(let text) = msg, let root = VocaNet.parseJsonObject(text) else { continue }
                    if let code = root.intField("code"), code != 0 {
                        let m = root.stringField("message")
                        DiagLog.i("ASR", "tencent code=\(code) msg=\(String((m ?? "").prefix(160)))")
                        return .failed(Self.faultNotice(code: code, message: m))
                    }
                    Self.mergeResult(root: root, slices: &localSlices)
                    if root.intField("final") == 1 {
                        return Self.finalize(slices: localSlices)
                    }
                } catch is TimeoutError {
                    return .failed(ProviderFault.asrTimeout)
                } catch {
                    let joined = Self.joinedText(localSlices)
                    if !joined.isEmpty { return .done(joined) }
                    return .failed(ProviderFault.asrInterrupted)
                }
            }
            return .failed(ProviderFault.asrInterrupted)
        }

        do {
            var offset = 0
            while offset < pcm.count {
                try Task.checkCancellation()
                let end = min(offset + Self.chunkBytes, pcm.count)
                let chunk = pcm.subdata(in: offset..<end)
                try await ws.send(.data(chunk))
                offset = end
                if offset < pcm.count {
                    try await Task.sleep(nanoseconds: 10_000_000)
                }
            }
            try await ws.send(.string(Self.endFrame))
        } catch is CancellationError {
            receiveTask.cancel()
            return .failed(ProviderFault.asrInterrupted)
        } catch {
            DiagLog.i("ASR", "tencent send err=\(error.localizedDescription)")
        }

        return await receiveTask.value
    }

    private static func mergeResult(root: [String: Any], slices: inout [Int: (sliceType: Int, text: String)]) {
        guard let res = root.objField("result") else { return }
        let idx = res.intField("index") ?? 0
        let sliceType = res.intField("slice_type") ?? 0
        guard let str = res.nonBlankStringField("voice_text_str") else { return }
        if let prev = slices[idx] {
            if sliceType >= prev.sliceType {
                slices[idx] = (sliceType, str)
            }
        } else {
            slices[idx] = (sliceType, str)
        }
    }

    private static func joinedText(_ slices: [Int: (sliceType: Int, text: String)]) -> String {
        slices.sorted { $0.key < $1.key }
            .map { $0.value.text }
            .joined(separator: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func finalize(slices: [Int: (sliceType: Int, text: String)]) -> TranscribeOutcome {
        let joined = joinedText(slices)
        return joined.isEmpty ? .empty : .done(joined)
    }

    private static func faultNotice(code: Int, message: String?) -> String {
        switch code {
        case 4001, 4002, 4003: return "语音识别：\(ProviderFault.key)"
        case 4004, 4005: return "语音识别：\(ProviderFault.quota)"
        case 4006: return "语音识别：\(ProviderFault.busy)"
        default: return asrFaultNotice(code: 0, hints: String(code), message)
        }
    }
}

// MARK: - 4. Gemini REST ASR

public final class GeminiRestTranscriber: SpeechTranscriber, @unchecked Sendable {
    public static let endpointBase = "https://generativelanguage.googleapis.com/v1beta/models"
    public static let prompt = "Transcribe this speech accurately verbatim. Output only the spoken words without commentary."

    private let apiKey: String
    private let model: String
    private let session: URLSession

    public init(
        apiKey: String,
        model: String = AsrVendor.gemini.defaultModel,
        session: URLSession = VocaNet.sharedSession
    ) {
        self.apiKey = apiKey
        self.model = model
        self.session = session
    }

    public func transcribe(_ audio: RecordedAudio) async -> TranscribeOutcome {
        if audio.isEmpty { return .empty }
        guard let request = buildRequest(audio: audio) else {
            return .failed(ProviderFault.asrFailed)
        }
        return await runAsrRequest(vendor: "gemini") { [session] in
            let (data, http) = try await VocaNet.data(for: request, session: session)
            let raw = String(decoding: data, as: UTF8.self)
            if !(200...299).contains(http.statusCode) {
                DiagLog.i("ASR", "gemini http=\(http.statusCode) body=\(String(raw.prefix(180)))")
                return try failOrThrowTransient(code: http.statusCode, hints: raw)
            }
            return Self.parseResponse(raw)
        }
    }

    private func buildRequest(audio: RecordedAudio) -> URLRequest? {
        let cleanKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: "\(Self.endpointBase)/\(model):generateContent?key=\(VocaNet.rfc3986Encode(cleanKey))") else {
            return nil
        }
        let spec = ProviderRegistry.asr(.gemini)
        let useOgg = spec.supportsOpus && audio.hasOgg
        let mime = useOgg ? "audio/ogg" : "audio/wav"
        let payload = useOgg ? (audio.oggOpus ?? Data()) : Pcm.wavBytes(pcm: clipPcmForSpec(audio.pcm16k, spec: spec))
        let bodyObj: [String: Any] = [
            "contents": [
                [
                    "parts": [
                        [
                            "inlineData": [
                                "mimeType": mime,
                                "data": Pcm.encodeBase64(payload),
                            ]
                        ],
                        ["text": Self.prompt],
                    ]
                ]
            ]
        ]
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(bodyObj)
        return req
    }

    public static func parseResponse(_ raw: String) -> TranscribeOutcome {
        guard let root = VocaNet.parseJsonObject(raw) else {
            return .failed(ProviderFault.asrInvalidResponse)
        }
        if let err = root.objField("error") {
            let code = err.intField("code") ?? 0
            let status = err.stringField("status")
            let msg = err.stringField("message")
            DiagLog.i("ASR", "gemini err=\(code)/\(status ?? "") msg=\(String((msg ?? "").prefix(160)))")
            return .failed(asrFaultNotice(code: code, hints: status, msg))
        }
        guard let candidates = root.arrayField("candidates"),
              let first = candidates.first as? [String: Any],
              let content = first.objField("content"),
              let parts = content.arrayField("parts") else {
            return .empty
        }

        let transcribed = parts.compactMap { part in
            (part as? [String: Any])?.objField("audioTranscription")?.stringField("text")
        }.joined().trimmingCharacters(in: .whitespacesAndNewlines)
        if !transcribed.isEmpty { return .done(transcribed) }

        let plain = parts.compactMap { part -> String? in
            guard let obj = part as? [String: Any] else { return nil }
            if obj.boolField("thought") == true { return nil }
            return obj.stringField("text")
        }.joined().trimmingCharacters(in: .whitespacesAndNewlines)
        return plain.isEmpty ? .empty : .done(plain)
    }
}

// MARK: - 5. OpenAI Multipart WAV ASR

public final class OpenAiTranscriber: SpeechTranscriber, @unchecked Sendable {
    public static let endpoint = "https://api.openai.com/v1/audio/transcriptions"

    private let apiKey: String
    private let model: String
    private let session: URLSession

    public init(
        apiKey: String,
        model: String = AsrVendor.openAi.defaultModel,
        session: URLSession = VocaNet.sharedSession
    ) {
        self.apiKey = apiKey
        self.model = model
        self.session = session
    }

    public func transcribe(_ audio: RecordedAudio) async -> TranscribeOutcome {
        let pcm = clipPcmForSpec(audio.pcm16k, spec: ProviderRegistry.asr(.openAi))
        if pcm.isEmpty { return .empty }
        guard let url = URL(string: Self.endpoint) else {
            return .failed(ProviderFault.asrFailed)
        }

        let wav = Pcm.wavBytes(pcm: pcm)
        let boundary = "VocaBoundary-\(UUID().uuidString.replacingOccurrences(of: "-", with: ""))"
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setBearer(apiKey)
        req.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.makeMultipartBody(
            boundary: boundary,
            fields: [(name: "model", value: model)],
            files: [(name: "file", filename: "speech.wav", mimeType: "audio/wav", data: wav)]
        )

        return await runAsrRequest(vendor: "openai") { [session] in
            let (data, http) = try await VocaNet.data(for: req, session: session)
            let raw = String(decoding: data, as: UTF8.self)
            if !(200...299).contains(http.statusCode) {
                DiagLog.i("ASR", "openai http=\(http.statusCode) body=\(String(raw.prefix(180)))")
                return try failOrThrowTransient(code: http.statusCode, hints: raw)
            }
            guard let root = VocaNet.parseJsonObject(raw) else {
                return .failed(ProviderFault.asrInvalidResponse)
            }
            let text = root.nonBlankStringField("text") ?? ""
            return text.isEmpty ? .empty : .done(text)
        }
    }
}

// MARK: - WebSocket Timeout Helper

struct TimeoutError: Error {}

func receiveWithTimeout(
    ws: URLSessionWebSocketTask,
    seconds: TimeInterval
) async throws -> URLSessionWebSocketTask.Message {
    try await withThrowingTaskGroup(of: URLSessionWebSocketTask.Message.self) { group in
        group.addTask {
            try await ws.receive()
        }
        group.addTask {
            try await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            throw TimeoutError()
        }
        guard let first = try await group.next() else {
            throw TimeoutError()
        }
        group.cancelAll()
        return first
    }
}
