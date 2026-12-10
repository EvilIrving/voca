import Foundation

public enum HostedDefaults {
    public static let modelId = "voca-hosted"
    public static let sseCreditsPrefix = "voca-credits="

    public static let modelMeta = TextModel(
        id: modelId,
        context: 1_000_000,
        maxOutput: 131_072
    )

    public static let textProvider = TextProvider(
        id: "hosted",
        label: "Voca 托管服务",
        endpoint: "",
        auth: .bearer(),
        jsonMode: true,
        thinkingOff: .none
    )
}

/// 托管语音识别适配器：优先上传 OGG/Opus，回退 16 kHz WAV；实时同步 `X-Voca-Credits` 并在 401 时触发登出检查。
public final class HostedSpeechTranscriber: SpeechTranscriber, @unchecked Sendable {
    private static let tag = "HostedSpeechTranscriber"

    private let baseUrl: String
    private let token: String
    private let session: URLSession
    private let turnId: String?
    private let onAutoRenewed: @Sendable (Int64) -> Void
    private let onCredits: @Sendable (Int64) -> Void

    public init(
        baseUrl: String,
        token: String,
        session: URLSession = HostedHttp.session,
        turnId: String? = nil,
        onAutoRenewed: @escaping @Sendable (Int64) -> Void = { _ in },
        onCredits: @escaping @Sendable (Int64) -> Void = { _ in }
    ) {
        self.baseUrl = baseUrl
        self.token = token
        self.session = session
        self.turnId = turnId
        self.onAutoRenewed = onAutoRenewed
        self.onCredits = onCredits
    }

    public func transcribe(_ audio: RecordedAudio) async -> TranscribeOutcome {
        if audio.isEmpty { return .empty }
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/speech/transcribe") else {
            return .failed("语音识别：\(ProviderFault.hostedUnavailable)")
        }
        let useOgg = audio.hasOgg
        let payload = useOgg ? (audio.oggOpus ?? Data()) : Pcm.wavBytes(pcm: audio.pcm16k)
        let durationMs = audio.pcm16k.count / Pcm.pcmBytesPerMilli

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setBearer(token)
        req.setValue(useOgg ? "audio/ogg" : "audio/wav", forHTTPHeaderField: "Content-Type")
        req.setValue(String(durationMs), forHTTPHeaderField: "X-Audio-Duration-Ms")
        if let tid = turnId?.trimmingCharacters(in: .whitespacesAndNewlines), !tid.isEmpty {
            req.setValue(tid, forHTTPHeaderField: HostedHttp.headerTurnId)
        }
        req.httpBody = payload

        do {
            let (data, http) = try await VocaNet.data(for: req, session: session, hosted: true)
            let headerCredits = http.value(forHTTPHeaderField: HostedHttp.headerCredits).flatMap(Int64.init)
            if let autoRenew = http.value(forHTTPHeaderField: HostedHttp.headerAutoRenewed).flatMap(Int64.init), autoRenew > 0 {
                onAutoRenewed(autoRenew)
            }
            let raw = String(decoding: data, as: UTF8.self)
            if !(200...299).contains(http.statusCode) {
                if let c = headerCredits { onCredits(c) }
                if http.statusCode == 401 { VocaNet.notifyUnauthorized(tokenSnapshot: token) }
                DiagLog.i(Self.tag, "hosted asr \(http.statusCode): \(String(raw.prefix(240)))")
                return .failed(ProviderFault.hostedStageFault(stage: "语音识别", fallback: ProviderFault.asrFailed, code: http.statusCode, hints: raw))
            }
            guard let root = VocaNet.parseJsonObject(raw) else {
                return .failed(ProviderFault.asrInvalidResponse)
            }
            if let c = root.int64Field("credits") ?? headerCredits {
                onCredits(c)
            }
            let text = root.nonBlankStringField("text") ?? ""
            return text.isEmpty ? .empty : .done(text)
        } catch is CancellationError {
            return .failed(ProviderFault.asrInterrupted)
        } catch {
            DiagLog.i(Self.tag, "hosted asr failed: \(error.localizedDescription)")
            return .failed(
                ProviderFault.classifyException(
                    error,
                    networkNotice: ProviderFault.networkFailed,
                    fallbackNotice: ProviderFault.asrFailed
                )
            )
        }
    }
}

/// 托管语音合成适配器：复用按句流水线与 PCM 字节对齐，流式分块读取 24 kHz 裸流并同步剩余额度。
public final class HostedSpeechSynthesizer: SentencePipelinedTts, @unchecked Sendable {
    private static let tag = "HostedSpeechSynthesizer"
    private static let emitChunkBytes = 4_096

    private let baseUrl: String
    private let token: String
    private let voice: String
    private let session: URLSession
    private let turnId: String?
    private let onAutoRenewed: @Sendable (Int64) -> Void
    private let onCredits: @Sendable (Int64) -> Void

    public init(
        baseUrl: String,
        token: String,
        voice: String = HostedVoiceCatalog.defaultId,
        session: URLSession = HostedHttp.session,
        turnId: String? = nil,
        onAutoRenewed: @escaping @Sendable (Int64) -> Void = { _ in },
        onCredits: @escaping @Sendable (Int64) -> Void = { _ in }
    ) {
        self.baseUrl = baseUrl
        self.token = token
        self.voice = voice.isBlank ? HostedVoiceCatalog.defaultId : voice
        self.session = session
        self.turnId = turnId
        self.onAutoRenewed = onAutoRenewed
        self.onCredits = onCredits
        super.init()
    }

    public override func synthesizeSentence(
        _ sentence: String,
        onAudio: @escaping @Sendable (Data) async -> Void
    ) async -> TtsResult {
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/speech/synthesize") else {
            return .failed("语音合成：\(ProviderFault.hostedUnavailable)")
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setBearer(token)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        if let tid = turnId?.trimmingCharacters(in: .whitespacesAndNewlines), !tid.isEmpty {
            req.setValue(tid, forHTTPHeaderField: HostedHttp.headerTurnId)
        }
        req.httpBody = VocaNet.encodeJson(["text": sentence, "voice": voice])

        do {
            let (stream, http) = try await VocaNet.bytes(for: req, session: session, hosted: true)
            if let c = http.value(forHTTPHeaderField: HostedHttp.headerCredits).flatMap(Int64.init) {
                onCredits(c)
            }
            if let autoRenew = http.value(forHTTPHeaderField: HostedHttp.headerAutoRenewed).flatMap(Int64.init), autoRenew > 0 {
                onAutoRenewed(autoRenew)
            }
            if !(200...299).contains(http.statusCode) {
                if http.statusCode == 401 { VocaNet.notifyUnauthorized(tokenSnapshot: token) }
                var errData = Data()
                for try await b in stream {
                    errData.append(b)
                    if errData.count >= 4_096 { break }
                }
                let raw = String(decoding: errData, as: UTF8.self)
                DiagLog.i(Self.tag, "hosted tts \(http.statusCode): \(String(raw.prefix(240)))")
                return .failed(ProviderFault.hostedStageFault(stage: "语音合成", fallback: ProviderFault.ttsFailed, code: http.statusCode, hints: raw))
            }

            var buffer = Data(capacity: Self.emitChunkBytes)
            for try await byte in stream {
                try Task.checkCancellation()
                buffer.append(byte)
                if buffer.count >= Self.emitChunkBytes {
                    await onAudio(buffer)
                    buffer.removeAll(keepingCapacity: true)
                }
            }
            if !buffer.isEmpty {
                await onAudio(buffer)
            }
            return .done
        } catch is CancellationError {
            return .done
        } catch {
            DiagLog.i(Self.tag, "hosted tts failed: \(error.localizedDescription)")
            return .failed(
                ProviderFault.classifyException(
                    error,
                    networkNotice: ProviderFault.ttsNetworkFailed,
                    fallbackNotice: ProviderFault.ttsFailed
                )
            )
        }
    }
}

/// 托管发音评测适配器：直传 16 kHz 单声道 16 位 PCM，支持无参考文本，含汉字时省略 ref_text。
public final class HostedSpeechAssessor: SpeechAssessor, @unchecked Sendable {
    private static let tag = "HostedSpeechAssessor"
    public let requiresReferenceText: Bool = false
    public let maxAudioMillis: Int = 60_000

    private let baseUrl: String
    private let token: String
    private let session: URLSession
    private let turnId: String?
    private let onAutoRenewed: @Sendable (Int64) -> Void
    private let onCredits: @Sendable (Int64) -> Void

    public init(
        baseUrl: String,
        token: String,
        session: URLSession = HostedHttp.session,
        turnId: String? = nil,
        onAutoRenewed: @escaping @Sendable (Int64) -> Void = { _ in },
        onCredits: @escaping @Sendable (Int64) -> Void = { _ in }
    ) {
        self.baseUrl = baseUrl
        self.token = token
        self.session = session
        self.turnId = turnId
        self.onAutoRenewed = onAutoRenewed
        self.onCredits = onCredits
    }

    public func assess(pcm16k: Data, referenceText: String?, locale: String) async -> AssessOutcome {
        guard !baseUrl.isBlank && !token.isBlank else { return .failed(.key) }
        guard !pcm16k.isEmpty else { return .failed(.audio) }
        guard let base = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/speech/assess"),
              var comps = URLComponents(url: base, resolvingAgainstBaseURL: false) else {
            return .failed(.key)
        }
        var items = [URLQueryItem(name: "locale", value: locale.isBlank ? "en-US" : locale)]
        let ref = referenceText?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !ref.isEmpty && scorableText(ref) {
            items.append(URLQueryItem(name: "ref_text", value: ref))
        }
        comps.queryItems = items
        guard let url = comps.url else { return .failed(.key) }

        let limit = Pcm.pcmBytesPerMilli * maxAudioMillis
        let clipped = pcm16k.count <= limit ? pcm16k : pcm16k.prefix(limit)

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setBearer(token)
        req.setValue("audio/pcm", forHTTPHeaderField: "Content-Type")
        if let tid = turnId?.trimmingCharacters(in: .whitespacesAndNewlines), !tid.isEmpty {
            req.setValue(tid, forHTTPHeaderField: HostedHttp.headerTurnId)
        }
        req.httpBody = clipped

        do {
            let (data, http) = try await VocaNet.data(for: req, session: session, hosted: true)
            let headerCredits = http.value(forHTTPHeaderField: HostedHttp.headerCredits).flatMap(Int64.init)
            if let autoRenew = http.value(forHTTPHeaderField: HostedHttp.headerAutoRenewed).flatMap(Int64.init), autoRenew > 0 {
                onAutoRenewed(autoRenew)
            }
            let raw = String(decoding: data, as: UTF8.self)
            if !(200...299).contains(http.statusCode) {
                if let c = headerCredits { onCredits(c) }
                if http.statusCode == 401 { VocaNet.notifyUnauthorized(tokenSnapshot: token) }
                DiagLog.i(Self.tag, "hosted assess \(http.statusCode): \(String(raw.prefix(240)))")
                return .failed(assessHttpFailure(http.statusCode))
            }
            guard let root = VocaNet.parseJsonObject(raw) else { return .failed(.service) }
            if let c = root.int64Field("credits") ?? headerCredits {
                onCredits(c)
            }
            let issues: [PhonemeIssue] = (root.arrayField("issues") ?? []).compactMap { elem in
                guard let obj = elem as? [String: Any],
                      let word = obj.nonBlankStringField("word") else { return nil }
                return PhonemeIssue(
                    word: word,
                    phonetic: obj.stringField("phonetic") ?? "",
                    note: obj.stringField("note") ?? ""
                )
            }
            let words: [WordScore] = (root.arrayField("words") ?? []).compactMap { elem in
                guard let obj = elem as? [String: Any],
                      let word = obj.nonBlankStringField("word"),
                      let score = obj.doubleField("score") else { return nil }
                return WordScore(word: word, score: max(0, min(100, Int(score.rounded()))))
            }
            let result = AssessResult(
                accuracy: root.doubleField("accuracy"),
                fluency: root.doubleField("fluency"),
                prosody: root.doubleField("prosody"),
                completeness: root.doubleField("completeness"),
                total: root.doubleField("total"),
                issues: issues,
                words: words
            )
            return (result.total != nil || result.accuracy != nil) ? .scored(result) : .failed(.service)
        } catch is CancellationError {
            return .failed(.offline)
        } catch is URLError {
            return .failed(.offline)
        } catch {
            DiagLog.i(Self.tag, "hosted assess err: \(error.localizedDescription)")
            return .failed(.service)
        }
    }
}

/// 托管文本对话与分析引擎：复用 `OpenAiCompatibleEngine`，同步 `X-Voca-Credits` 头、SSE `: voca-credits=` 尾注与 401 失效事件。
public func hostedTurnAnalyzer(
    hosted: HostedSettings,
    session: URLSession = HostedHttp.session,
    turnId: String? = nil,
    modelMeta: TextModel = HostedDefaults.modelMeta,
    onAutoRenewed: (@Sendable (Int64) -> Void)? = nil,
    onCredits: (@Sendable (Int64) -> Void)? = nil
) -> TurnAnalyzer {
    let base = hosted.normalizedBaseUrl
    let tokenSnapshot = hosted.sessionToken.trimmingCharacters(in: .whitespacesAndNewlines)
    var headers: [String: String] = [:]
    if let tid = turnId?.trimmingCharacters(in: .whitespacesAndNewlines), !tid.isEmpty {
        headers[HostedHttp.headerTurnId] = tid
    }
    let config = TextEngineConfig(
        provider: HostedDefaults.textProvider,
        model: HostedDefaults.modelId,
        endpoint: base.isBlank ? "" : "\(base)/v1/chat/completions",
        auth: .bearer(),
        apiKey: tokenSnapshot,
        thinking: false,
        headers: headers,
        modelMeta: modelMeta
    )
    return OpenAiCompatibleEngine(
        config: config,
        session: session,
        hosted: true,
        onResponse: { response in
            if let c = response.value(forHTTPHeaderField: HostedHttp.headerCredits).flatMap(Int64.init) {
                onCredits?(c)
            }
            if let autoRenew = response.value(forHTTPHeaderField: HostedHttp.headerAutoRenewed).flatMap(Int64.init), autoRenew > 0 {
                onAutoRenewed?(autoRenew)
            }
            if response.statusCode == 401 && !tokenSnapshot.isEmpty {
                VocaNet.notifyUnauthorized(tokenSnapshot: tokenSnapshot)
            }
        },
        onSseComment: onCredits.map { cb in
            { @Sendable comment in
                if let credits = parseHostedSseCredits(comment) {
                    cb(credits)
                }
            }
        }
    )
}

public func parseHostedSseCredits(_ comment: String) -> Int64? {
    var body = comment.trimmingCharacters(in: .whitespacesAndNewlines)
    if body.hasPrefix(":") {
        body = String(body.dropFirst()).trimmingCharacters(in: .whitespacesAndNewlines)
    }
    guard body.hasPrefix(HostedDefaults.sseCreditsPrefix) else { return nil }
    let numStr = String(body.dropFirst(HostedDefaults.sseCreditsPrefix.count)).trimmingCharacters(in: .whitespacesAndNewlines)
    return Int64(numStr)
}
