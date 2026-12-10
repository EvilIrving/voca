import Foundation

/// 发音评测唯一内部接口：Azure、腾讯智聆、讯飞与托管评测均落在此协议后面。
public protocol SpeechAssessor: Sendable {
    var requiresReferenceText: Bool { get }
    var maxAudioMillis: Int { get }
    func assess(pcm16k: Data, referenceText: String?, locale: String) async -> AssessOutcome
}

public enum AssessOutcome: Hashable, Sendable {
    case scored(AssessResult)
    case failed(AssessFailure)
}

public enum AssessFailure: String, Hashable, Sendable {
    case key
    case quota
    case busy
    case offline
    case audio
    case service

    public var notice: String {
        switch self {
        case .key: return "发音评测：\(ProviderFault.key)"
        case .quota: return "发音评测：\(ProviderFault.quota)"
        case .busy: return "发音评测：\(ProviderFault.busy)"
        case .offline: return "评测服务未连通，请检查网络"
        case .audio: return "评测失败，请重录"
        case .service: return "评测服务异常，请稍后重试"
        }
    }
}

public struct AssessResult: Hashable, Sendable {
    public let accuracy: Double?
    public let fluency: Double?
    public let prosody: Double?
    public let completeness: Double?
    public let total: Double?
    public let issues: [PhonemeIssue]
    public let words: [WordScore]

    public init(
        accuracy: Double? = nil,
        fluency: Double? = nil,
        prosody: Double? = nil,
        completeness: Double? = nil,
        total: Double? = nil,
        issues: [PhonemeIssue] = [],
        words: [WordScore] = []
    ) {
        self.accuracy = accuracy
        self.fluency = fluency
        self.prosody = prosody
        self.completeness = completeness
        self.total = total
        self.issues = issues
        self.words = words
    }
}

public struct XfyunCredentials: Hashable, Sendable {
    public let appId: String
    public let apiKey: String
    public let apiSecret: String

    public var isComplete: Bool {
        !appId.isBlank && !apiKey.isBlank && !apiSecret.isBlank
    }

    public init(appId: String = "", apiKey: String = "", apiSecret: String = "") {
        self.appId = appId
        self.apiKey = apiKey
        self.apiSecret = apiSecret
    }
}

public struct TencentCredentials: Hashable, Sendable {
    public let appId: String
    public let secretId: String
    public let secretKey: String

    public var isComplete: Bool {
        !appId.isBlank && !secretId.isBlank && !secretKey.isBlank
    }

    public init(appId: String = "", secretId: String = "", secretKey: String = "") {
        self.appId = appId
        self.secretId = secretId
        self.secretKey = secretKey
    }
}

public func assessHttpFailure(_ status: Int) -> AssessFailure {
    switch status {
    case 402: return .quota
    case 401, 403: return .key
    case 429: return .busy
    case 400, 413: return .audio
    default: return .service
    }
}

/// 英文评测准入：过滤空白与含汉字句子，避免英文评测引擎收到中文报参数错。
public func scorableText(_ text: String) -> Bool {
    guard !text.isBlank else { return false }
    return !text.unicodeScalars.contains(where: isHanScalar)
}

private func isHanScalar(_ scalar: Unicode.Scalar) -> Bool {
    let v = scalar.value
    return (0x4E00...0x9FFF).contains(v)
        || (0x3400...0x4DBF).contains(v)
        || (0xF900...0xFAFF).contains(v)
}

private func slicePcm(_ pcm16k: Data, maxMillis: Int) -> Data {
    let limit = Pcm.pcmBytesPerMilli * maxMillis
    guard limit > 0, pcm16k.count > limit else { return pcm16k }
    return pcm16k.prefix(limit)
}

public enum AssessorFactory {
    public static func create(_ settings: AssessorSettings) -> SpeechAssessor? {
        switch settings.resolvedProvider {
        case .none:
            return nil
        case .azure:
            return AzureAssessor(subscriptionKey: settings.azureKey, region: settings.azureRegion)
        case .tencent:
            return TencentAssessor(
                credentials: TencentCredentials(
                    appId: settings.tencentAppId,
                    secretId: settings.tencentSecretId,
                    secretKey: settings.tencentSecretKey
                )
            )
        case .xfyun:
            return XfyunAssessor(
                credentials: XfyunCredentials(
                    appId: settings.xfyunAppId,
                    apiKey: settings.xfyunApiKey,
                    apiSecret: settings.xfyunApiSecret
                )
            )
        }
    }
}

// MARK: - 1. Azure REST Pronunciation Assessor

public final class AzureAssessor: SpeechAssessor, @unchecked Sendable {
    private static let tag = "AzureAssessor"
    public static let sharedSession = VocaNet.makeSession(requestTimeout: 30, resourceTimeout: 45)

    private let subscriptionKey: String
    private let region: String
    private let session: URLSession
    public let requiresReferenceText: Bool
    public let maxAudioMillis: Int

    public init(
        subscriptionKey: String,
        region: String,
        session: URLSession = AzureAssessor.sharedSession
    ) {
        let spec = ProviderRegistry.assessor(.azure)
        self.subscriptionKey = subscriptionKey
        self.region = region
        self.session = session
        self.requiresReferenceText = spec.requiresReferenceText
        self.maxAudioMillis = spec.maxAudioSec * 1_000
    }

    public func assess(pcm16k: Data, referenceText: String?, locale: String) async -> AssessOutcome {
        guard !subscriptionKey.isBlank && !region.isBlank else { return .failed(.key) }
        guard !pcm16k.isEmpty else { return .failed(.audio) }

        let cleanRegion = region.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let cleanLocale = locale.isBlank ? "en-US" : locale
        guard let url = URL(
            string: "https://\(cleanRegion).stt.speech.microsoft.com/speech/recognition/conversation/cognitiveservices/v1?language=\(VocaNet.rfc3986Encode(cleanLocale))"
        ) else {
            return .failed(.service)
        }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue(subscriptionKey.trimmingCharacters(in: .whitespacesAndNewlines), forHTTPHeaderField: "Ocp-Apim-Subscription-Key")
        req.setValue(Self.assessmentHeader(referenceText: referenceText), forHTTPHeaderField: "Pronunciation-Assessment")
        req.setValue("audio/wav; codecs=\"audio/pcm\"; samplerate=16000", forHTTPHeaderField: "Content-Type")
        req.httpBody = Pcm.wavBytes(pcm: slicePcm(pcm16k, maxMillis: maxAudioMillis), sampleRate: Pcm.uplinkRate, channels: 1)

        do {
            let (data, http) = try await VocaNet.data(for: req, session: session)
            let raw = String(decoding: data, as: UTF8.self)
            if !(200...299).contains(http.statusCode) {
                DiagLog.i(Self.tag, "assess \(http.statusCode): \(String(raw.prefix(200)))")
                return .failed(assessHttpFailure(http.statusCode))
            }
            return Self.parseOutcome(raw)
        } catch is CancellationError {
            return .failed(.offline)
        } catch is URLError {
            return .failed(.offline)
        } catch {
            DiagLog.i(Self.tag, "assess failed: \(error.localizedDescription)")
            return .failed(.service)
        }
    }

    public static func assessmentHeader(referenceText: String?) -> String {
        var params: [String: Any] = [
            "GradingSystem": "HundredMark",
            "Granularity": "Phoneme",
            "Dimension": "Comprehensive",
            "EnableProsodyAssessment": true,
        ]
        if let ref = referenceText, !ref.isBlank {
            params["ReferenceText"] = ref
        }
        return VocaNet.encodeJson(params).base64EncodedString()
    }

    public static func parseOutcome(_ raw: String) -> AssessOutcome {
        guard let root = VocaNet.parseJsonObject(raw) else { return .failed(.service) }
        if let status = root.stringField("RecognitionStatus") {
            switch status {
            case "InitialSilenceTimeout", "BabbleTimeout", "NoMatch":
                return .failed(.audio)
            case "Success":
                break
            default:
                return .failed(.service)
            }
        }
        guard let result = parseResult(root), result.total != nil || result.accuracy != nil else {
            return .failed(.service)
        }
        return .scored(result)
    }

    public static func parseResult(_ root: [String: Any]) -> AssessResult? {
        if let status = root.stringField("RecognitionStatus"), status != "Success" { return nil }
        guard let best = root.arrayField("NBest")?.first as? [String: Any] else { return nil }
        let assessment = best.objField("PronunciationAssessment")
        let rawWords = best.arrayField("Words") ?? []

        var issues: [PhonemeIssue] = []
        var words: [WordScore] = []
        for elem in rawWords {
            guard let wordObj = elem as? [String: Any] else { continue }
            let wordText = (wordObj.stringField("Word") ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let wordAssess = wordObj.objField("PronunciationAssessment")
            if let errorType = wordAssess?.stringField("ErrorType"), errorType != "None" {
                let phones = (wordObj.arrayField("Phonemes") ?? [])
                    .compactMap { ($0 as? [String: Any])?.stringField("Phoneme") }
                let ipa = phones.isEmpty ? "" : "/\(phones.joined(separator: " "))/"
                issues.append(PhonemeIssue(word: wordText, phonetic: ipa, note: errorLabel(errorType)))
            }
            if !wordText.isEmpty,
               let acc = wordAssess?.doubleField("AccuracyScore") ?? wordObj.doubleField("AccuracyScore") {
                words.append(WordScore(word: wordText, score: max(0, min(100, Int(acc.rounded())))))
            }
        }

        return AssessResult(
            accuracy: assessment?.doubleField("AccuracyScore"),
            fluency: assessment?.doubleField("FluencyScore"),
            prosody: assessment?.doubleField("ProsodyScore"),
            completeness: assessment?.doubleField("CompletenessScore"),
            total: assessment?.doubleField("PronScore"),
            issues: issues,
            words: words
        )
    }

    private static func errorLabel(_ errorType: String) -> String {
        switch errorType {
        case "Mispronunciation": return "误读"
        case "UnexpectedBreak": return "多停"
        case "MissingBreak": return "少停"
        case "Monotone": return "平调"
        default: return errorType
        }
    }
}

// MARK: - 2. Tencent SOE WebSocket Pronunciation Assessor

public final class TencentAssessor: SpeechAssessor, @unchecked Sendable {
    private static let tag = "TencentAssessor"
    private static let host = "soe.cloud.tencent.com"
    private static let path = "/soe/api/"
    private static let endFrame = #"{"type":"end"}"#
    private static let scoreCoeff = "2.5"
    private static let sentenceWords = 20
    private static let paragraphWords = 120
    private static let phonemeFloor = 60.0
    private static let ipaPrefix = "{::cmd{F_IPA=true}}"
    public static let sharedSession = VocaNet.makeSession(requestTimeout: 90, resourceTimeout: 120)

    private let credentials: TencentCredentials
    private let session: URLSession
    public let requiresReferenceText: Bool
    public let maxAudioMillis: Int

    public init(
        credentials: TencentCredentials,
        session: URLSession = TencentAssessor.sharedSession
    ) {
        let spec = ProviderRegistry.assessor(.tencent)
        self.credentials = credentials
        self.session = session
        self.requiresReferenceText = spec.requiresReferenceText
        self.maxAudioMillis = spec.maxAudioSec * 1_000
    }

    public func assess(pcm16k: Data, referenceText: String?, locale: String) async -> AssessOutcome {
        guard credentials.isComplete else { return .failed(.key) }
        let pcm = slicePcm(pcm16k, maxMillis: maxAudioMillis)
        guard !pcm.isEmpty else { return .failed(.audio) }

        let params = Self.buildParams(referenceText: referenceText)
        let wantsIpa = params["ref_text"]?.hasPrefix(Self.ipaPrefix) == true
        guard let url = Self.buildUrl(credentials: credentials, params: params) else {
            return .failed(.service)
        }

        let ws = session.webSocketTask(with: url)
        ws.resume()
        defer { ws.cancel(with: .normalClosure, reason: nil) }

        var lastScored: AssessResult?

        // 1. 等待握手回执 code == 0
        do {
            let handshake = try await receiveWithTimeout(ws: ws, seconds: 15)
            if case .string(let text) = handshake, let body = VocaNet.parseJsonObject(text) {
                if let code = body.intField("code"), code != 0 {
                    DiagLog.i(Self.tag, "soe \(code) \(String((body.stringField("message") ?? "").prefix(120)))")
                    return .failed(Self.mapFailure(code))
                }
                if let parsed = Self.parseResult(raw: text, withPhonemes: wantsIpa),
                   parsed.total != nil || parsed.accuracy != nil {
                    lastScored = parsed
                }
                if body.intField("final") == 1 {
                    return lastScored.map { .scored($0) } ?? .failed(.service)
                }
            }
        } catch is CancellationError {
            return .failed(.offline)
        } catch {
            DiagLog.i(Self.tag, "soe handshake err=\(error.localizedDescription)")
            return .failed(.offline)
        }

        // 2. 录音识别模式（rec_mode=1）一次性发送整段 PCM + end 帧
        do {
            try await ws.send(.data(pcm))
            try await ws.send(.string(Self.endFrame))
        } catch {
            DiagLog.i(Self.tag, "soe send err=\(error.localizedDescription)")
            return .failed(.offline)
        }

        // 3. 持续读取直到 final == 1
        while !Task.isCancelled {
            do {
                let msg = try await receiveWithTimeout(ws: ws, seconds: 120)
                guard case .string(let text) = msg, let body = VocaNet.parseJsonObject(text) else { continue }
                if let code = body.intField("code"), code != 0 {
                    DiagLog.i(Self.tag, "soe \(code) \(String((body.stringField("message") ?? "").prefix(120)))")
                    return .failed(Self.mapFailure(code))
                }
                if let parsed = Self.parseResult(raw: text, withPhonemes: wantsIpa),
                   parsed.total != nil || parsed.accuracy != nil {
                    lastScored = parsed
                }
                if body.intField("final") == 1 {
                    return lastScored.map { .scored($0) } ?? .failed(.service)
                }
            } catch is TimeoutError {
                return .failed(.service)
            } catch {
                return lastScored.map { .scored($0) } ?? .failed(.offline)
            }
        }
        return .failed(.offline)
    }

    public static func buildParams(referenceText: String?) -> [String: String] {
        let cleaned = cleanRefText(referenceText)
        let words = cleaned.split(separator: " ").filter { !$0.isEmpty }
        let mode: Int
        if words.isEmpty {
            mode = 3 // free
        } else if words.count <= sentenceWords {
            mode = 1 // sentence
        } else {
            mode = 2 // paragraph
        }
        var params: [String: String] = [
            "eval_mode": String(mode),
            "server_engine_type": "16k_en",
            "voice_format": "0",
            "score_coeff": scoreCoeff,
            "rec_mode": "1",
            "sentence_info_enabled": "0",
            "voice_id": UUID().uuidString.lowercased(),
            "text_mode": "0",
        ]
        if mode != 3 {
            let limit = mode == 1 ? sentenceWords : paragraphWords
            let body = words.prefix(limit).joined(separator: " ")
            if !body.isEmpty {
                params["ref_text"] = mode == 1 ? "\(ipaPrefix)\(body)" : body
            }
        }
        return params
    }

    private static func cleanRefText(_ raw: String?) -> String {
        let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !trimmed.isEmpty, !trimmed.unicodeScalars.contains(where: isHanScalar) else { return "" }
        let noCmd = trimmed.replacingOccurrences(of: #"\{::[^}]*\}\}"#, with: " ", options: .regularExpression)
        let filtered = String(noCmd.filter { !"{}|@".contains($0) })
        return filtered
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public static func buildUrl(
        credentials: TencentCredentials,
        params: [String: String],
        nowSeconds: Int64 = Int64(Date().timeIntervalSince1970)
    ) -> URL? {
        let ts = nowSeconds - 60
        var signed = params
        signed["secretid"] = credentials.secretId.trimmingCharacters(in: .whitespacesAndNewlines)
        signed["timestamp"] = String(ts)
        signed["expired"] = String(ts + 3_600)
        signed["nonce"] = String(Int.random(in: 1_000...9_999_999))

        let cleanAppId = credentials.appId.trimmingCharacters(in: .whitespacesAndNewlines)
        let sorted = signed.sorted { $0.key < $1.key }
        let originQuery = sorted.map { "\($0.key)=\($0.value)" }.joined(separator: "&")
        let origin = "\(host)\(path)\(cleanAppId)?\(originQuery)"
        let sig = VocaNet.hmacSha1Base64(secret: credentials.secretKey.trimmingCharacters(in: .whitespacesAndNewlines), message: origin)
        let encodedQuery = sorted.map { "\($0.key)=\(VocaNet.rfc3986Encode($0.value))" }.joined(separator: "&")
        return URL(string: "wss://\(host)\(path)\(cleanAppId)?\(encodedQuery)&signature=\(VocaNet.rfc3986Encode(sig))")
    }

    public static func parseResult(raw: String, withPhonemes: Bool = true) -> AssessResult? {
        guard let root = VocaNet.parseJsonObject(raw) else { return nil }
        let resultObj: [String: Any]
        if let obj = root.objField("result") {
            resultObj = obj
        } else if let str = root.stringField("result"), let loose = parseLooseScores(str) {
            resultObj = loose
        } else {
            return nil
        }

        let accuracy = nonNegativeCap(resultObj.doubleField("PronAccuracy"))
        let total = nonNegativeCap(resultObj.doubleField("SuggestedScore")) ?? accuracy
        let fluency = nonNegativeRatio(resultObj.doubleField("PronFluency"))
        let completeness = nonNegativeRatio(resultObj.doubleField("PronCompletion"))

        let issues = withPhonemes ? extractIssues(resultObj) : []
        let words = extractWords(resultObj)

        return AssessResult(
            accuracy: accuracy,
            fluency: fluency,
            prosody: nil,
            completeness: completeness,
            total: total,
            issues: issues,
            words: words
        )
    }

    private static func nonNegativeCap(_ val: Double?) -> Double? {
        guard let val, val >= 0 else { return nil }
        return min(100.0, val)
    }

    private static func nonNegativeRatio(_ val: Double?) -> Double? {
        guard let val, val >= 0 else { return nil }
        return min(100.0, val * 100.0)
    }

    private static func parseLooseScores(_ raw: String) -> [String: Any]? {
        guard !raw.isBlank else { return nil }
        let fields = ["SuggestedScore", "PronAccuracy", "PronFluency", "PronCompletion"]
        var out: [String: Any] = [:]
        let ns = raw as NSString
        for field in fields {
            let pattern = "\(field)\\s*:\\s*(-?\\d+(?:\\.\\d+)?)"
            if let regex = try? NSRegularExpression(pattern: pattern),
               let match = regex.firstMatch(in: raw, range: NSRange(location: 0, length: ns.length)),
               match.numberOfRanges > 1,
               let num = Double(ns.substring(with: match.range(at: 1))) {
                out[field] = num
            }
        }
        return out.isEmpty ? nil : out
    }

    private static func extractIssues(_ result: [String: Any]) -> [PhonemeIssue] {
        guard let words = result.arrayField("Words") else { return [] }
        var issues: [PhonemeIssue] = []
        for elem in words {
            guard let word = elem as? [String: Any], word.intField("MatchTag") != 5 else { continue }
            let wordText = word.stringField("Word") ?? ""
            guard let phones = word.arrayField("PhoneInfos") else { continue }
            for pElem in phones {
                guard let phone = pElem as? [String: Any] else { continue }
                let acc = phone.doubleField("PronAccuracy") ?? 100.0
                if acc < phonemeFloor && phone.nonBlankStringField("ReferencePhone") == nil {
                    issues.append(
                        PhonemeIssue(
                            word: wordText,
                            phonetic: "/\(phone.stringField("Phone") ?? "")/",
                            note: "音素偏误"
                        )
                    )
                    if issues.count >= 6 { return issues }
                }
            }
        }
        return issues
    }

    private static func extractWords(_ result: [String: Any]) -> [WordScore] {
        guard let words = result.arrayField("Words") else { return [] }
        return words.compactMap { elem in
            guard let word = elem as? [String: Any],
                  word.intField("MatchTag") != 5,
                  let text = word.nonBlankStringField("Word"),
                  let score = nonNegativeCap(word.doubleField("PronAccuracy")) else {
                return nil
            }
            return WordScore(word: text, score: max(0, min(100, Int(score.rounded()))))
        }
    }

    private static func mapFailure(_ code: Int) -> AssessFailure {
        switch code {
        case 4002, 4003: return .key
        case 4004, 4005: return .quota
        case 4006: return .busy
        case 4000, 4001, 4007, 4011, 4014, 4102, 4103, 4104, 4105, 4107, 4108, 4110, 4111, 4112, 4113, 4114, 4115:
            return .audio
        case 4008, 4009: return .offline
        default: return .service
        }
    }
}

// MARK: - 3. Xfyun ISE Streaming WebSocket Assessor + XMLParser

public final class XfyunAssessor: SpeechAssessor, @unchecked Sendable {
    private static let tag = "XfyunAssessor"
    private static let host = "ise-api.xfyun.cn"
    private static let path = "/v2/open-ise"
    private static let frameBytes = 1_280
    private static let frameIntervalNs: UInt64 = 40_000_000 // 40 ms
    public static let sharedSession = VocaNet.makeSession(requestTimeout: 30, resourceTimeout: 360)

    private let credentials: XfyunCredentials
    private let session: URLSession
    public let requiresReferenceText: Bool
    public let maxAudioMillis: Int

    public init(
        credentials: XfyunCredentials,
        session: URLSession = XfyunAssessor.sharedSession
    ) {
        let spec = ProviderRegistry.assessor(.xfyun)
        self.credentials = credentials
        self.session = session
        self.requiresReferenceText = spec.requiresReferenceText
        self.maxAudioMillis = spec.maxAudioSec * 1_000
    }

    public func assess(pcm16k: Data, referenceText: String?, locale: String) async -> AssessOutcome {
        guard credentials.isComplete else { return .failed(.key) }
        let text = referenceText?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let pcm = slicePcm(pcm16k, maxMillis: maxAudioMillis)
        guard !text.isEmpty && !pcm.isEmpty else { return .failed(.audio) }

        guard let url = Self.buildUrl(credentials: credentials) else {
            return .failed(.service)
        }

        let ws = session.webSocketTask(with: url)
        ws.resume()
        defer { ws.cancel(with: .normalClosure, reason: nil) }

        let receiveTask = Task<AssessOutcome, Never> {
            while !Task.isCancelled {
                do {
                    let msg = try await receiveWithTimeout(ws: ws, seconds: 180)
                    guard case .string(let raw) = msg, let body = VocaNet.parseJsonObject(raw) else { continue }
                    if let code = body.intField("code"), code != 0 {
                        DiagLog.i(Self.tag, "ise \(code) \(String((body.stringField("message") ?? "").prefix(120)))")
                        return .failed(Self.mapFailure(code))
                    }
                    if body.objField("data")?.intField("status") == 2 {
                        return Self.parseOutcome(raw)
                    }
                } catch is TimeoutError {
                    return .failed(.service)
                } catch {
                    DiagLog.i(Self.tag, "ise ws err=\(error.localizedDescription)")
                    return .failed(.offline)
                }
            }
            return .failed(.offline)
        }

        do {
            // 首帧（参数 + 原文本）
            try await ws.send(.string(Self.firstFrameJson(appId: credentials.appId, text: text)))

            // 音频分帧（1280 字节 / 40 ms 实时速率）
            var offset = 0
            var isFirst = true
            while offset < pcm.count {
                try Task.checkCancellation()
                let end = min(offset + Self.frameBytes, pcm.count)
                let chunk = pcm.subdata(in: offset..<end)
                let aus = isFirst ? 1 : 2
                try await ws.send(.string(Self.audioFrameJson(aus: aus, status: 1, chunk: chunk)))
                isFirst = false
                offset = end
                try await Task.sleep(nanoseconds: Self.frameIntervalNs)
            }
            // 收尾空帧（aus=4, status=2）
            try await ws.send(.string(Self.audioFrameJson(aus: 4, status: 2, chunk: Data())))
        } catch is CancellationError {
            receiveTask.cancel()
            return .failed(.offline)
        } catch {
            DiagLog.i(Self.tag, "ise send err=\(error.localizedDescription)")
        }

        return await receiveTask.value
    }

    public static func buildUrl(credentials: XfyunCredentials, date: Date = Date()) -> URL? {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(secondsFromGMT: 0)
        formatter.dateFormat = "EEE, dd MMM yyyy HH:mm:ss 'GMT'"
        let rfcDate = formatter.string(from: date)

        let origin = "host: \(host)\ndate: \(rfcDate)\nGET \(path) HTTP/1.1"
        let sig = VocaNet.hmacSha256Base64(secret: credentials.apiSecret.trimmingCharacters(in: .whitespacesAndNewlines), message: origin)
        let authRaw = "api_key=\"\(credentials.apiKey.trimmingCharacters(in: .whitespacesAndNewlines))\", algorithm=\"hmac-sha256\", headers=\"host date request-line\", signature=\"\(sig)\""
        let authorization = Data(authRaw.utf8).base64EncodedString()

        let query = "authorization=\(VocaNet.rfc3986Encode(authorization))&date=\(VocaNet.rfc3986Encode(rfcDate))&host=\(VocaNet.rfc3986Encode(host))"
        return URL(string: "wss://\(host)\(path)?\(query)")
    }

    private static func firstFrameJson(appId: String, text: String) -> String {
        let obj: [String: Any] = [
            "common": ["app_id": appId.trimmingCharacters(in: .whitespacesAndNewlines)],
            "business": [
                "sub": "ise",
                "ent": "en_vip",
                "category": "read_sentence",
                "cmd": "ssb",
                "auf": "audio/L16;rate=16000",
                "aue": "raw",
                "tte": "utf-8",
                "rstcd": "utf8",
                "text": "\u{FEFF}[content]\n\(text)",
                "ttp_skip": true,
                "ise_unite": "1",
                "rst": "entirety",
                "extra_ability": "syll_phone_err_msg;multi_dimension",
            ],
            "data": ["status": 0],
        ]
        return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
    }

    private static func audioFrameJson(aus: Int, status: Int, chunk: Data) -> String {
        let obj: [String: Any] = [
            "business": ["cmd": "auw", "aus": aus, "aue": "raw"],
            "data": ["status": status, "data": chunk.base64EncodedString()],
        ]
        return String(decoding: VocaNet.encodeJson(obj), as: UTF8.self)
    }

    public static func parseOutcome(_ raw: String) -> AssessOutcome {
        guard let result = parseResult(raw), result.total != nil || result.accuracy != nil else {
            return .failed(.service)
        }
        return .scored(result)
    }

    public static func parseResult(_ raw: String) -> AssessResult? {
        guard let root = VocaNet.parseJsonObject(raw) else { return nil }
        if let code = root.intField("code"), code != 0 { return nil }
        guard let b64 = root.objField("data")?.nonBlankStringField("data") else { return nil }
        let xmlData = Pcm.decodeBase64(b64)
        guard !xmlData.isEmpty else { return nil }
        let delegate = XfyunXmlParserDelegate()
        let parser = XMLParser(data: xmlData)
        parser.delegate = delegate
        guard parser.parse() else { return nil }
        return delegate.buildResult()
    }

    private static func mapFailure(_ code: Int) -> AssessFailure {
        switch code {
        case 10313, 11200: return .key
        case 11201, 42306: return .quota
        case 60114, 68676, 40037, 40038, 40007, 10043, 10114: return .audio
        case 10200: return .offline
        default: return .service
        }
    }
}

private final class XfyunXmlParserDelegate: NSObject, XMLParserDelegate {
    private static let scoreTags: Set<String> = ["read_word", "read_sentence", "read_chapter", "read_syllable"]

    private var scoreAttrs: [String: String]?
    private var inScoreTagDepth = 0
    private var currentWord: String = ""
    private var issues: [PhonemeIssue] = []
    private var words: [WordScore] = []

    func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        if scoreAttrs == nil && Self.scoreTags.contains(elementName) {
            if attributeDict["accuracy_score"] != nil || attributeDict["total_score"] != nil {
                scoreAttrs = attributeDict
                inScoreTagDepth = 1
                return
            }
        } else if inScoreTagDepth > 0 {
            inScoreTagDepth += 1
        }

        guard inScoreTagDepth > 0 else { return }
        if elementName == "word" {
            let content = (attributeDict["content"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            currentWord = content
            if !content.isEmpty, let scoreStr = attributeDict["total_score"], let score = Double(scoreStr) {
                words.append(WordScore(word: content, score: max(0, min(100, Int(score.rounded())))))
            }
        } else if elementName == "syll" {
            let dp = Int(attributeDict["dp_message"] ?? "") ?? 0
            let serr = Int(attributeDict["serr_msg"] ?? "") ?? 0
            if dp != 0 || serr != 0 {
                let syllText = attributeDict["content"] ?? ""
                issues.append(
                    PhonemeIssue(
                        word: currentWord,
                        phonetic: "/\(syllText)/",
                        note: Self.noteOf(dp: dp, serr: serr)
                    )
                )
            }
        }
    }

    func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        if inScoreTagDepth > 0 {
            inScoreTagDepth -= 1
            if elementName == "word" {
                currentWord = ""
            }
        }
    }

    func buildResult() -> AssessResult? {
        guard let attrs = scoreAttrs else { return nil }
        let accuracy = attrs["accuracy_score"].flatMap(Double.init)
        let fluency = attrs["fluency_score"].flatMap(Double.init)
        let standard = attrs["standard_score"].flatMap(Double.init)
        let integrity = attrs["integrity_score"].flatMap(Double.init)
        let total = attrs["total_score"].flatMap(Double.init)
            ?? Self.weightedTotal(accuracy: accuracy, fluency: fluency, standard: standard, integrity: integrity)
        return AssessResult(
            accuracy: accuracy,
            fluency: fluency,
            prosody: nil,
            completeness: integrity,
            total: total,
            issues: issues,
            words: words
        )
    }

    private static func weightedTotal(accuracy: Double?, fluency: Double?, standard: Double?, integrity: Double?) -> Double? {
        guard let accuracy, let fluency, let standard else { return nil }
        let coeff = (integrity ?? 100.0) / 100.0
        return (accuracy * 0.6 + fluency * 0.3 + standard * 0.1) * coeff
    }

    private static func noteOf(dp: Int, serr: Int) -> String {
        if dp == 16 { return "漏读" }
        if dp == 32 { return "增读" }
        if dp == 64 { return "回读" }
        if dp == 128 { return "替换" }
        if serr != 0 { return "误读" }
        return "音素偏误"
    }
}
