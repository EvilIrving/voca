import Foundation

public struct TurnAnalysis: Hashable, Sendable {
    public let review: Review
    public let vocab: [VocabCard]

    public init(review: Review, vocab: [VocabCard]) {
        self.review = review
        self.vocab = vocab
    }
}

public enum AnalysisOutcome: Hashable, Sendable {
    case done(TurnAnalysis)
    case failed(String)
}

public struct DialogueMessage: Hashable, Sendable {
    public let role: String
    public let content: String

    public init(role: String, content: String) {
        self.role = role
        self.content = content
    }
}

public enum DialogueOutcome: Hashable, Sendable {
    case done(String)
    case failed(String)
}

/// 异步文本分析与流式口语对话统一接口。
public protocol TurnAnalyzer: Sendable {
    func streamReply(
        systemPrompt: String,
        history: [DialogueMessage],
        onDelta: @escaping @Sendable (String) async -> Void
    ) async -> DialogueOutcome

    func analyze(text: String, turnId: String, context: String?) async -> TurnAnalysis?

    func analyzeOutcome(text: String, turnId: String, context: String?) async -> AnalysisOutcome

    func translate(text: String) async -> String?

    func name(transcript: String) async -> String?

    func memorize(memory: String, material: String) async -> String?
}

public extension TurnAnalyzer {
    func streamReply(
        systemPrompt: String,
        history: [DialogueMessage],
        onDelta: @escaping @Sendable (String) async -> Void
    ) async -> DialogueOutcome {
        .failed("未配置文本模型")
    }

    func analyze(text: String, turnId: String, context: String? = nil) async -> TurnAnalysis? {
        if case .done(let analysis) = await analyzeOutcome(text: text, turnId: turnId, context: context) {
            return analysis
        }
        return nil
    }

    func analyzeOutcome(text: String, turnId: String, context: String? = nil) async -> AnalysisOutcome {
        if let result = await analyze(text: text, turnId: turnId, context: context) {
            return .done(result)
        }
        return .failed("")
    }
}

public func rewriteOf(register: Register, text: String?, gloss: String?) -> Rewrite? {
    guard let text, !text.isBlank else { return nil }
    return Rewrite(register: register, text: text, gloss: gloss ?? "")
}

public func reviewOf(
    original: String,
    score: Int,
    note: String,
    rewrites: [Rewrite],
    issues: [GrammarFix] = []
) -> Review {
    Review(
        original: original,
        grammar: GrammarReview(score: max(0, min(100, score)), note: note, issues: issues),
        pronunciation: nil,
        rewrites: rewrites
    )
}

// MARK: - Engine Config & Prompts

public enum TextEngineConstants {
    public static let charsPerToken: Int = 2
    public static let analysisMaxOutput: Int = 4_096
    public static let dialogueMaxOutput: Int = 512
    public static let textMaxNameChars: Int = 12
    public static let defaultSession: URLSession = VocaNet.makeSession(requestTimeout: 45, resourceTimeout: 120)
}

enum TextTask {
    case analysis
    case plain

    var systemPrompt: String {
        switch self {
        case .analysis:
            return "你是英语口语教练，只输出调用方要求的 JSON，不输出解释、代码块标记或多余字段。"
        case .plain:
            return "你是英语口语助手，只输出要求的正文本身，不要 JSON、引号、代码块或多余解释。"
        }
    }

    var jsonMode: Bool { self == .analysis }
    var allowsThinking: Bool { self == .analysis }
}

public struct TextEngineConfig: Hashable, Sendable {
    public let provider: TextProvider
    public let model: String
    public let endpoint: String
    public let auth: AuthSpec
    public let apiKey: String
    public let thinking: Bool
    public let headers: [String: String]
    public let modelMeta: TextModel?

    public init(
        provider: TextProvider,
        model: String,
        endpoint: String,
        auth: AuthSpec,
        apiKey: String,
        thinking: Bool = false,
        headers: [String: String]? = nil,
        modelMeta: TextModel? = nil
    ) {
        self.provider = provider
        self.model = model
        self.endpoint = endpoint
        self.auth = auth
        self.apiKey = apiKey
        self.thinking = thinking
        self.headers = headers ?? provider.headers
        self.modelMeta = modelMeta
    }

    public var chatUrl: String { TextProvider.appendPath(endpoint, "chat/completions") }
    public var responsesUrl: String { TextProvider.appendPath(endpoint, "responses") }
    public var modelsUrl: String { TextProvider.modelsUrl(endpoint) }
    public var ready: Bool { !apiKey.isBlank && !endpoint.isBlank && !model.isBlank }

    public var maxOutputTokens: Int {
        guard let mo = modelMeta?.maxOutput, mo > 0 else { return 0 }
        return min(mo, TextEngineConstants.analysisMaxOutput)
    }

    public static func of(
        provider: TextProvider,
        model: String,
        apiKey: String,
        thinking: Bool = false,
        meta: TextModel? = nil
    ) -> TextEngineConfig {
        TextEngineConfig(
            provider: provider,
            model: model.isBlank ? (meta?.id ?? "") : model,
            endpoint: provider.endpoint,
            auth: provider.auth,
            apiKey: apiKey,
            thinking: thinking,
            modelMeta: meta
        )
    }

    public static func of(_ settings: AnalysisSettings, models: [TextModel] = []) -> TextEngineConfig {
        let provider = TextProviderCatalog.of(settings.provider) ?? TextProviderCatalog.gemini
        let model = settings.model.isBlank ? (models.first?.id ?? "") : settings.model
        return TextEngineConfig(
            provider: provider,
            model: model,
            endpoint: settings.endpoint.isBlank ? provider.endpoint : settings.endpoint,
            auth: settings.active.resolvedAuthSpec(for: provider),
            apiKey: settings.apiKey,
            thinking: settings.thinking,
            modelMeta: ModelCatalog.find(models, modelId: model)
        )
    }

    public func promptWithinContext(_ prompt: String) -> String {
        guard let ctx = modelMeta?.context, ctx > 0 else { return prompt }
        let budget = max(ctx / 2, ctx - maxOutputTokens) * TextEngineConstants.charsPerToken
        return prompt.count <= budget ? prompt : String(prompt.prefix(budget))
    }

    public func historyWithinContext(
        systemPrompt: String,
        history: [DialogueMessage]
    ) -> [DialogueMessage] {
        let valid = history.filter { !$0.content.isBlank }
        guard !valid.isEmpty else { return [] }
        guard let ctx = modelMeta?.context, ctx > 0 else { return valid }
        let totalCharsBudget = max(ctx / 2, ctx - TextEngineConstants.dialogueMaxOutput) * TextEngineConstants.charsPerToken
        var remaining = max(1_024, totalCharsBudget - systemPrompt.count)
        var kept: [DialogueMessage] = []
        for msg in valid.reversed() {
            if !kept.isEmpty && msg.content.count > remaining { break }
            kept.insert(msg, at: 0)
            remaining -= msg.content.count
        }
        return kept
    }

    func signedUrl(_ raw: String) -> URL? {
        guard VocaNet.isSafeEndpointUrl(raw),
              var comps = URLComponents(string: raw.trimmingCharacters(in: .whitespacesAndNewlines)) else {
            return nil
        }
        if auth.kind == .query {
            var items = comps.queryItems ?? []
            let paramName = auth.name.isBlank ? "key" : auth.name
            items.append(URLQueryItem(name: paramName, value: apiKey.trimmingCharacters(in: .whitespacesAndNewlines)))
            comps.queryItems = items
        }
        return comps.url
    }

    func baseRequest(url: URL, method: String = "POST") -> URLRequest {
        var req = URLRequest(url: url)
        req.httpMethod = method
        for (k, v) in headers {
            req.setValue(v, forHTTPHeaderField: k)
        }
        switch auth.kind {
        case .bearer:
            let name = auth.name.isBlank ? "Authorization" : auth.name
            let prefix = auth.prefix.isBlank ? "Bearer " : auth.prefix
            req.setValue("\(prefix)\(apiKey.trimmingCharacters(in: .whitespacesAndNewlines))", forHTTPHeaderField: name)
        case .header:
            let name = auth.name.isBlank ? "x-api-key" : auth.name
            req.setValue("\(auth.prefix)\(apiKey.trimmingCharacters(in: .whitespacesAndNewlines))", forHTTPHeaderField: name)
        case .query:
            break
        }
        return req
    }
}

public extension AnalysisCredentials {
    func resolvedAuthSpec(for provider: TextProvider) -> AuthSpec {
        guard let kind = authKind else { return provider.auth }
        switch kind {
        case .bearer:
            return .bearer()
        case .header:
            return .header(authName.isBlank ? provider.auth.name : authName, prefix: authPrefix)
        case .query:
            return .query(authName.isBlank ? "key" : authName)
        }
    }
}

// MARK: - Shared Prompts & Fault Helpers

public func analysisPrompt(text: String, context: String? = nil) -> String {
    let prior = context?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    let dialogue = prior.isEmpty ? "学生原句：\(text)" : "助教上一句：\(prior)\n学生原句：\(text)"
    return """
    学生说了一句话，可能中英混说。结合语境只输出一个 JSON 对象。

    硬性要求：
    1. vocab 最多三条，优先收录本轮值得主动积累的高频、现代、可跨场景迁移的英文语块（整块搭配或可替换表达框架）及学生用中文表达对应的自然英文语块；不收录生僻俚语、过时习语或极低频难词；若整句只是极简寒暄且没有值得收录的新表达，vocab 返回空数组 []。
    2. 学生用中文说的部分，把最自然的英文语块收进 vocab。
    3. 每条 highlight 必须是同一条 example 的子串，逐字一致；register 填 口语、中性 或 正式 之一。
    4. phonetic 写在两个斜杠之间，meaning 用中文，只写释义本身，不加括号注释，不写语体、场景与用法说明。
    5. idiomatic 给母语者日常最自然的口语说法；advanced 给更精准凝练的自然母语表达，严禁为了显得高级而堆砌生僻词或不自然的书面语。
    6. note 用通俗中文把本轮的语法与表达问题讲清楚，不限制字数：结合具体生活画面与搭配直觉指出哪里不准确或不地道、为什么改成改写句更自然以及背后的用法规律，不用枯燥术语堆砌；如果原句本身已经准确自然，直接肯定其表达即可，不必强行纠错。

    {"score": 0 到 100 的整数,
     "note": "通俗清晰的中文语法与表达讲解，讲透画面感、搭配习惯与改法原因，不限制字数",
     "idiomatic": {"text": "母语者日常会这么说的英文", "gloss": "对应中文"},
     "advanced": {"text": "更精准凝练的自然英文说法", "gloss": "对应中文"},
     "vocab": [{"word": "高频可迁移语块或核心词", "phonetic": "/音标/", "meaning": "中文释义",
                "example": "含该语块的英文例句", "highlight": "example 里要突出的片段",
                "register": "口语/中性/正式"}]}

    \(dialogue)
    """
}

public func translatePrompt(_ text: String) -> String {
    """
    把下面这句话译成自然的中文，只输出译文，不要引号，不要解释：
    \(text)
    """
}

public func sessionNamePrompt(_ transcript: String) -> String {
    """
    给下面这段英语口语练习取一个能指认内容的中文短语，不超过十个字，只输出短语本身，不要引号，不要解释：
    \(transcript)
    """
}

public func memoryPrompt(memory: String, material: String) -> String {
    """
    你在维护一场英语口语练习的记忆。下面是现在的记忆与刚刚发生的一轮对话。
    把这一轮的新内容并进记忆，只输出改写后的记忆正文。

    硬性要求：
    1. 输出的是整段记忆，不是追加的片段；不写标题、编号、条目、时间戳，也不写修改说明。
    2. 被新内容推翻的说法直接改写或删掉，前后矛盾时以最近一次为准。
    3. 只留后面还用得上的事：身份、当前口语水平、想练的方向、提过的人与地点、正在准备的事，以及评测暴露出的高频语法弱项、高频音素偏误、容易混淆的时态或搭配和卡住过的语块；如果对方后续已经稳定用对之前出错的语法点、音素或语块，就把旧毛病删掉或更新为已掌握。
    4. 用连贯的中文叙述，不分行，不超过 \(MemoryMaxChars) 个字符。
    5. 只给正文本身，不要 JSON、不要字段名、不要引号，也不要代码块围栏。

    现在的记忆：
    \(memory)

    刚刚这一轮：
    \(material)
    """
}

func classifyTextFault(code: Int, body: String) -> String {
    ProviderFault.classifyHttp(code: code, hints: body) ?? ProviderFault.serviceFailed
}

private func trimQuotesAndDecorations(_ raw: String, chars: String) -> String {
    let set = CharacterSet(charactersIn: chars)
    return raw.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: set)
}

private enum SseLine {
    case delta(String)
    case error(String)
    case done
    case skip
}

private enum TextPostResult {
    case ok(String)
    case err(String)
}

private func executeTextPost(
    request: URLRequest,
    session: URLSession,
    tag: String,
    providerId: String,
    hosted: Bool = false,
    onResponse: (@Sendable (HTTPURLResponse) -> Void)? = nil
) async -> TextPostResult {
    do {
        let body: String = try await VocaNet.withRetry(
            maxAttempts: 2,
            initialDelayMs: 250,
            shouldRetry: { VocaNet.isTransientNetworkError($0) }
        ) { _ in
            let (data, http) = try await VocaNet.data(for: request, session: session, hosted: hosted)
            onResponse?(http)
            let raw = String(decoding: data, as: UTF8.self)
            if (200...299).contains(http.statusCode) {
                return raw
            }
            if http.statusCode == 502 || http.statusCode == 503 || http.statusCode == 504 {
                DiagLog.i(tag, "\(providerId) transient \(http.statusCode): \(String(raw.prefix(200)))")
                throw VocaHttpTransientError(statusCode: http.statusCode, notice: classifyTextFault(code: http.statusCode, body: raw))
            }
            DiagLog.i(tag, "\(providerId) \(http.statusCode): \(String(raw.prefix(200)))")
            throw TextFatalHttpError(notice: classifyTextFault(code: http.statusCode, body: raw))
        }
        return .ok(body)
    } catch is CancellationError {
        return .err("")
    } catch let fatal as TextFatalHttpError {
        return .err(fatal.notice)
    } catch let transient as VocaHttpTransientError {
        return .err(transient.notice)
    } catch {
        DiagLog.i(tag, "\(providerId) request failed: \(error.localizedDescription)")
        return .err(ProviderFault.classifyException(error))
    }
}

private struct TextFatalHttpError: Error {
    let notice: String
}

// MARK: - 1. OpenAI Compatible Engine (Chat Completions)

public final class OpenAiCompatibleEngine: TurnAnalyzer, @unchecked Sendable {
    private static let tag = "OpenAiCompatibleEngine"

    private let config: TextEngineConfig
    private let session: URLSession
    private let hosted: Bool
    private let onResponse: (@Sendable (HTTPURLResponse) -> Void)?
    private let onSseComment: (@Sendable (String) -> Void)?

    public init(
        config: TextEngineConfig,
        session: URLSession = TextEngineConstants.defaultSession,
        hosted: Bool = false,
        onResponse: (@Sendable (HTTPURLResponse) -> Void)? = nil,
        onSseComment: (@Sendable (String) -> Void)? = nil
    ) {
        self.config = config
        self.session = session
        self.hosted = hosted
        self.onResponse = onResponse
        self.onSseComment = onSseComment
    }

    public func streamReply(
        systemPrompt: String,
        history: [DialogueMessage],
        onDelta: @escaping @Sendable (String) async -> Void
    ) async -> DialogueOutcome {
        guard config.ready else { return .failed("请先在设置中配置对话与分析模型") }
        guard !history.isEmpty else { return .failed("对话内容为空") }
        let chatUrl = config.chatUrl
        if URL(string: chatUrl) != nil && !VocaNet.isSafeEndpointUrl(chatUrl) {
            return .failed(ProviderFault.unsafeEndpoint)
        }
        guard let request = buildDialogueRequest(systemPrompt: systemPrompt, history: history) else {
            return .failed(ProviderFault.config)
        }

        do {
            let (stream, http) = try await VocaNet.bytes(for: request, session: session, hosted: hosted)
            onResponse?(http)
            if !(200...299).contains(http.statusCode) {
                var errData = Data()
                for try await byte in stream {
                    errData.append(byte)
                    if errData.count >= 4_096 { break }
                }
                let body = String(decoding: errData, as: UTF8.self)
                DiagLog.i(Self.tag, "\(config.provider.id) stream \(http.statusCode): \(String(body.prefix(240)))")
                return .failed("对话模型：\(classifyTextFault(code: http.statusCode, body: body))")
            }

            let contentType = (http.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased()
            if !contentType.contains("event-stream") && contentType.contains("application/json") {
                var all = Data()
                for try await byte in stream { all.append(byte) }
                let raw = String(decoding: all, as: UTF8.self)
                let full = AnalysisReportParser.replyText(raw)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                if full.isEmpty { return .failed(ProviderFault.chatEmpty) }
                await onDelta(full)
                return .done(full)
            }

            var full = ""
            var doneSeen = false
            var streamError: String?
            for try await line in stream.lines {
                try Task.checkCancellation()
                let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
                if trimmed.hasPrefix(":") {
                    let comment = String(trimmed.dropFirst()).trimmingCharacters(in: .whitespacesAndNewlines)
                    onSseComment?(comment)
                    continue
                }
                if doneSeen { continue }
                switch Self.parseSseLine(trimmed) {
                case .delta(let text):
                    full += text
                    await onDelta(text)
                case .error(let raw):
                    DiagLog.i(Self.tag, "\(config.provider.id) sse error: \(String(raw.prefix(240)))")
                    streamError = "对话模型：\(classifyTextFault(code: 0, body: raw))"
                case .done:
                    if onSseComment == nil {
                        doneSeen = true
                    } else {
                        doneSeen = true
                    }
                case .skip:
                    break
                }
                if streamError != nil || (doneSeen && onSseComment == nil) {
                    break
                }
            }
            if let err = streamError { return .failed(err) }
            let trimmed = full.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? .failed(ProviderFault.chatEmpty) : .done(trimmed)
        } catch is CancellationError {
            return .failed("")
        } catch {
            DiagLog.i(Self.tag, "\(config.provider.id) stream failed: \(error.localizedDescription)")
            return .failed(
                ProviderFault.classifyException(
                    error,
                    networkNotice: ProviderFault.networkFailed,
                    fallbackNotice: ProviderFault.chatFailed
                )
            )
        }
    }

    public func analyzeOutcome(text: String, turnId: String, context: String?) async -> AnalysisOutcome {
        guard config.ready, !text.isBlank else { return .failed("") }
        let chatUrl = config.chatUrl
        if URL(string: chatUrl) != nil && !VocaNet.isSafeEndpointUrl(chatUrl) {
            return .failed(ProviderFault.unsafeEndpoint)
        }
        guard let request = buildRequest(prompt: analysisPrompt(text: text, context: context), task: .analysis) else {
            return .failed(ProviderFault.config)
        }
        let body: String
        switch await executeTextPost(
            request: request,
            session: session,
            tag: Self.tag,
            providerId: config.provider.id,
            hosted: hosted,
            onResponse: onResponse
        ) {
        case .ok(let raw): body = raw
        case .err(let notice): return .failed(notice)
        }
        guard let content = AnalysisReportParser.replyText(body),
              let parsed = AnalysisReportParser.parseAnalysisReport(raw: content, original: text, turnId: turnId) else {
            return .failed("返回格式异常，请稍后重试")
        }
        return .done(parsed)
    }

    public func translate(text: String) async -> String? {
        guard config.ready, !text.isBlank,
              let request = buildRequest(prompt: translatePrompt(text), task: .plain) else {
            return nil
        }
        guard case .ok(let body) = await executeTextPost(
            request: request, session: session, tag: Self.tag, providerId: config.provider.id, hosted: hosted, onResponse: onResponse
        ) else {
            return nil
        }
        let res = AnalysisReportParser.replyText(body)?.trimmingCharacters(in: .whitespacesAndNewlines)
        return res?.isEmpty == false ? res : nil
    }

    public func name(transcript: String) async -> String? {
        guard config.ready, !transcript.isBlank,
              let request = buildRequest(prompt: sessionNamePrompt(transcript), task: .plain) else {
            return nil
        }
        guard case .ok(let body) = await executeTextPost(
            request: request, session: session, tag: Self.tag, providerId: config.provider.id, hosted: hosted, onResponse: onResponse
        ),
              let raw = AnalysisReportParser.replyText(body) else {
            return nil
        }
        let cleaned = trimQuotesAndDecorations(raw, chars: "\"「」。\n")
        return cleaned.isEmpty ? nil : String(cleaned.prefix(TextEngineConstants.textMaxNameChars))
    }

    public func memorize(memory: String, material: String) async -> String? {
        guard config.ready, !material.isBlank,
              let request = buildRequest(prompt: memoryPrompt(memory: memory, material: material), task: .plain) else {
            return nil
        }
        guard case .ok(let body) = await executeTextPost(
            request: request, session: session, tag: Self.tag, providerId: config.provider.id, hosted: hosted, onResponse: onResponse
        ),
              let raw = AnalysisReportParser.replyText(body),
              let parsed = AnalysisReportParser.parseMemory(raw) else {
            return nil
        }
        let cleaned = trimQuotesAndDecorations(parsed, chars: "\"「」\n`")
        return cleaned.isEmpty ? nil : cleaned
    }

    private func buildRequest(prompt: String, task: TextTask) -> URLRequest? {
        guard let url = config.signedUrl(config.chatUrl) else { return nil }
        var body: [String: Any] = [
            "model": config.model,
            "messages": [
                ["role": "system", "content": task.systemPrompt],
                ["role": "user", "content": config.promptWithinContext(prompt)],
            ],
            "temperature": 0.3,
            "stream": false,
        ]
        if config.maxOutputTokens > 0 {
            body["max_tokens"] = config.maxOutputTokens
        }
        if task.jsonMode && config.provider.jsonMode {
            body["response_format"] = ["type": "json_object"]
        }
        if task.allowsThinking && config.thinking && config.modelMeta?.thinking != false {
            switch config.provider.thinkingOff {
            case .enableThinkingFalse:
                body["enable_thinking"] = true
            case .thinkingDisabled, .none:
                body["thinking"] = ["type": "enabled"]
                if let effort = config.modelMeta?.effort {
                    body["reasoning_effort"] = effort
                }
            }
        } else {
            Self.applyThinkingOff(&body, mode: config.provider.thinkingOff)
        }

        var req = config.baseRequest(url: url)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(body)
        return req
    }

    private func buildDialogueRequest(systemPrompt: String, history: [DialogueMessage]) -> URLRequest? {
        guard let url = config.signedUrl(config.chatUrl) else { return nil }
        let kept = config.historyWithinContext(systemPrompt: systemPrompt, history: history)
        var messages: [[String: String]] = []
        if !systemPrompt.isBlank {
            messages.append(["role": "system", "content": systemPrompt])
        }
        for msg in kept {
            messages.append(["role": msg.role, "content": msg.content])
        }
        let cap: Int
        if let mo = config.modelMeta?.maxOutput, mo > 0 {
            cap = min(mo, TextEngineConstants.dialogueMaxOutput)
        } else {
            cap = TextEngineConstants.dialogueMaxOutput
        }
        var body: [String: Any] = [
            "model": config.model,
            "messages": messages,
            "temperature": 0.7,
            "stream": true,
            "max_tokens": cap,
        ]
        Self.applyThinkingOff(&body, mode: config.provider.thinkingOff)

        var req = config.baseRequest(url: url)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        req.httpBody = VocaNet.encodeJson(body)
        return req
    }

    private static func applyThinkingOff(_ body: inout [String: Any], mode: ThinkingOffMode) {
        switch mode {
        case .none: break
        case .thinkingDisabled: body["thinking"] = ["type": "disabled"]
        case .enableThinkingFalse: body["enable_thinking"] = false
        }
    }

    private static func parseSseLine(_ line: String) -> SseLine {
        guard line.hasPrefix("data:") else { return .skip }
        let payload = String(line.dropFirst("data:".count)).trimmingCharacters(in: .whitespacesAndNewlines)
        if payload.isEmpty { return .skip }
        if payload == "[DONE]" { return .done }
        guard let root = VocaNet.parseJsonObject(payload) else { return .skip }
        if let err = root["error"], !(err is NSNull) {
            return .error(payload)
        }
        guard let choices = root.arrayField("choices"),
              let first = choices.first as? [String: Any],
              let deltaObj = first.objField("delta"),
              let delta = deltaObj.stringField("content"),
              !delta.isEmpty else {
            return .skip
        }
        return .delta(delta)
    }
}

// MARK: - 2. OpenAI Responses API Engine (store: false)

public final class OpenAiResponsesEngine: TurnAnalyzer, @unchecked Sendable {
    private static let tag = "OpenAiResponsesEngine"

    private let config: TextEngineConfig
    private let session: URLSession

    public init(config: TextEngineConfig, session: URLSession = TextEngineConstants.defaultSession) {
        self.config = config
        self.session = session
    }

    public func streamReply(
        systemPrompt: String,
        history: [DialogueMessage],
        onDelta: @escaping @Sendable (String) async -> Void
    ) async -> DialogueOutcome {
        guard config.ready else { return .failed("请先在设置中配置对话与分析模型") }
        guard !history.isEmpty else { return .failed("对话内容为空") }
        let targetUrl = config.responsesUrl
        if URL(string: targetUrl) != nil && !VocaNet.isSafeEndpointUrl(targetUrl) {
            return .failed(ProviderFault.unsafeEndpoint)
        }
        guard let request = buildDialogueRequest(systemPrompt: systemPrompt, history: history) else {
            return .failed(ProviderFault.config)
        }

        do {
            let (stream, http) = try await VocaNet.bytes(for: request, session: session)
            if !(200...299).contains(http.statusCode) {
                var errData = Data()
                for try await byte in stream {
                    errData.append(byte)
                    if errData.count >= 4_096 { break }
                }
                let body = String(decoding: errData, as: UTF8.self)
                DiagLog.i(Self.tag, "\(config.provider.id) stream \(http.statusCode): \(String(body.prefix(240)))")
                return .failed("对话模型：\(classifyTextFault(code: http.statusCode, body: body))")
            }

            let contentType = (http.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased()
            if !contentType.contains("event-stream") && contentType.contains("application/json") {
                var all = Data()
                for try await byte in stream { all.append(byte) }
                let raw = String(decoding: all, as: UTF8.self)
                let full = Self.responsesReplyText(raw)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                if full.isEmpty { return .failed(ProviderFault.chatEmpty) }
                await onDelta(full)
                return .done(full)
            }

            var full = ""
            var streamError: String?
            for try await line in stream.lines {
                try Task.checkCancellation()
                switch Self.parseResponsesSseLine(line) {
                case .delta(let text):
                    full += text
                    await onDelta(text)
                case .error(let raw):
                    DiagLog.i(Self.tag, "\(config.provider.id) sse error: \(String(raw.prefix(240)))")
                    streamError = "对话模型：\(classifyTextFault(code: 0, body: raw))"
                case .done:
                    break
                case .skip:
                    continue
                }
                if streamError != nil { break }
                if case .done = Self.parseResponsesSseLine(line) { break }
            }
            if let err = streamError { return .failed(err) }
            let trimmed = full.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? .failed(ProviderFault.chatEmpty) : .done(trimmed)
        } catch is CancellationError {
            return .failed("")
        } catch {
            DiagLog.i(Self.tag, "\(config.provider.id) stream failed: \(error.localizedDescription)")
            return .failed(
                ProviderFault.classifyException(
                    error,
                    networkNotice: ProviderFault.networkFailed,
                    fallbackNotice: ProviderFault.chatFailed
                )
            )
        }
    }

    public func analyzeOutcome(text: String, turnId: String, context: String?) async -> AnalysisOutcome {
        guard config.ready, !text.isBlank else { return .failed("") }
        let targetUrl = config.responsesUrl
        if URL(string: targetUrl) != nil && !VocaNet.isSafeEndpointUrl(targetUrl) {
            return .failed(ProviderFault.unsafeEndpoint)
        }
        guard let request = buildRequest(prompt: analysisPrompt(text: text, context: context), task: .analysis) else {
            return .failed(ProviderFault.config)
        }
        let body: String
        switch await executeTextPost(request: request, session: session, tag: Self.tag, providerId: config.provider.id) {
        case .ok(let raw): body = raw
        case .err(let notice): return .failed(notice)
        }
        guard let content = Self.responsesReplyText(body),
              let parsed = AnalysisReportParser.parseAnalysisReport(raw: content, original: text, turnId: turnId) else {
            return .failed("返回格式异常，请稍后重试")
        }
        return .done(parsed)
    }

    public func translate(text: String) async -> String? {
        guard config.ready, !text.isBlank,
              let request = buildRequest(prompt: translatePrompt(text), task: .plain) else {
            return nil
        }
        guard case .ok(let body) = await executeTextPost(request: request, session: session, tag: Self.tag, providerId: config.provider.id) else {
            return nil
        }
        let res = Self.responsesReplyText(body)?.trimmingCharacters(in: .whitespacesAndNewlines)
        return res?.isEmpty == false ? res : nil
    }

    public func name(transcript: String) async -> String? {
        guard config.ready, !transcript.isBlank,
              let request = buildRequest(prompt: sessionNamePrompt(transcript), task: .plain) else {
            return nil
        }
        guard case .ok(let body) = await executeTextPost(request: request, session: session, tag: Self.tag, providerId: config.provider.id),
              let raw = Self.responsesReplyText(body) else {
            return nil
        }
        let cleaned = trimQuotesAndDecorations(raw, chars: "\"「」。\n")
        return cleaned.isEmpty ? nil : String(cleaned.prefix(TextEngineConstants.textMaxNameChars))
    }

    public func memorize(memory: String, material: String) async -> String? {
        guard config.ready, !material.isBlank,
              let request = buildRequest(prompt: memoryPrompt(memory: memory, material: material), task: .plain) else {
            return nil
        }
        guard case .ok(let body) = await executeTextPost(request: request, session: session, tag: Self.tag, providerId: config.provider.id),
              let raw = Self.responsesReplyText(body),
              let parsed = AnalysisReportParser.parseMemory(raw) else {
            return nil
        }
        let cleaned = trimQuotesAndDecorations(parsed, chars: "\"「」\n`")
        return cleaned.isEmpty ? nil : cleaned
    }

    private func buildRequest(prompt: String, task: TextTask) -> URLRequest? {
        guard let url = config.signedUrl(config.responsesUrl) else { return nil }
        let cap: Int
        if let mo = config.modelMeta?.maxOutput, mo > 0 {
            cap = min(mo, TextEngineConstants.analysisMaxOutput)
        } else {
            cap = TextEngineConstants.analysisMaxOutput
        }
        var body: [String: Any] = [
            "model": config.model,
            "input": [["role": "user", "content": config.promptWithinContext(prompt)]],
            "max_output_tokens": cap,
            "store": false,
            "stream": false,
        ]
        if !task.systemPrompt.isBlank {
            body["instructions"] = task.systemPrompt
        }
        if task.jsonMode && config.provider.jsonMode {
            body["text"] = ["format": ["type": "json_object"]]
        }
        if config.thinking && task.allowsThinking && config.modelMeta?.thinking == true {
            body["reasoning"] = ["effort": config.modelMeta?.effort ?? "medium"]
        }

        var req = config.baseRequest(url: url)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(body)
        return req
    }

    private func buildDialogueRequest(systemPrompt: String, history: [DialogueMessage]) -> URLRequest? {
        guard let url = config.signedUrl(config.responsesUrl) else { return nil }
        let kept = config.historyWithinContext(systemPrompt: systemPrompt, history: history)
        let cap: Int
        if let mo = config.modelMeta?.maxOutput, mo > 0 {
            cap = min(mo, TextEngineConstants.dialogueMaxOutput)
        } else {
            cap = TextEngineConstants.dialogueMaxOutput
        }
        let inputItems: [[String: String]] = kept.map { msg in
            ["role": msg.role == "assistant" ? "assistant" : "user", "content": msg.content]
        }
        var body: [String: Any] = [
            "model": config.model,
            "input": inputItems,
            "max_output_tokens": cap,
            "store": false,
            "stream": true,
        ]
        if !systemPrompt.isBlank {
            body["instructions"] = systemPrompt
        }

        var req = config.baseRequest(url: url)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        req.httpBody = VocaNet.encodeJson(body)
        return req
    }

    private static func parseResponsesSseLine(_ rawLine: String) -> SseLine {
        let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
        guard line.hasPrefix("data:") else { return .skip }
        let payload = String(line.dropFirst("data:".count)).trimmingCharacters(in: .whitespacesAndNewlines)
        if payload.isEmpty { return .skip }
        if payload == "[DONE]" { return .done }
        guard let root = VocaNet.parseJsonObject(payload) else { return .skip }
        switch root.stringField("type") {
        case "response.output_text.delta":
            if let delta = root.stringField("delta"), !delta.isEmpty {
                return .delta(delta)
            }
            return .skip
        case "response.completed":
            return .done
        case "error", "response.failed":
            return .error(payload)
        default:
            if let err = root["error"], !(err is NSNull) {
                return .error(payload)
            }
            return .skip
        }
    }

    public static func responsesReplyText(_ raw: String) -> String? {
        guard let root = VocaNet.parseJsonObject(raw) else { return nil }
        if let top = root.nonBlankStringField("output_text") { return top }
        guard let output = root.arrayField("output") else { return nil }
        var joined = ""
        for item in output {
            guard let obj = item as? [String: Any],
                  let content = obj.arrayField("content") else { continue }
            for part in content {
                guard let partObj = part as? [String: Any],
                      partObj.stringField("type") == "output_text",
                      let text = partObj.stringField("text") else { continue }
                joined += text
            }
        }
        return joined.isBlank ? nil : joined
    }
}

// MARK: - 3. Gemini Native GenerateContent Engine

public final class GeminiNativeEngine: TurnAnalyzer, @unchecked Sendable {
    private static let tag = "GeminiNativeEngine"

    private let config: TextEngineConfig
    private let session: URLSession

    public init(config: TextEngineConfig, session: URLSession = TextEngineConstants.defaultSession) {
        self.config = config
        self.session = session
    }

    public func streamReply(
        systemPrompt: String,
        history: [DialogueMessage],
        onDelta: @escaping @Sendable (String) async -> Void
    ) async -> DialogueOutcome {
        guard config.ready else { return .failed("请先在设置中配置对话与分析模型") }
        guard !history.isEmpty else { return .failed("对话内容为空") }
        let targetUrl = geminiUrl(stream: true)
        if URL(string: targetUrl) != nil && !VocaNet.isSafeEndpointUrl(targetUrl) {
            return .failed(ProviderFault.unsafeEndpoint)
        }
        guard let request = buildDialogueRequest(systemPrompt: systemPrompt, history: history) else {
            return .failed(ProviderFault.config)
        }

        do {
            let (stream, http) = try await VocaNet.bytes(for: request, session: session)
            if !(200...299).contains(http.statusCode) {
                var errData = Data()
                for try await byte in stream {
                    errData.append(byte)
                    if errData.count >= 4_096 { break }
                }
                let body = String(decoding: errData, as: UTF8.self)
                DiagLog.i(Self.tag, "\(config.provider.id) stream \(http.statusCode): \(String(body.prefix(240)))")
                return .failed("对话模型：\(classifyTextFault(code: http.statusCode, body: body))")
            }

            let contentType = (http.value(forHTTPHeaderField: "Content-Type") ?? "").lowercased()
            if !contentType.contains("event-stream") && contentType.contains("application/json") {
                var all = Data()
                for try await byte in stream { all.append(byte) }
                let raw = String(decoding: all, as: UTF8.self)
                let full = Self.geminiReplyText(raw)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                if full.isEmpty { return .failed(ProviderFault.chatEmpty) }
                await onDelta(full)
                return .done(full)
            }

            var full = ""
            var streamError: String?
            for try await line in stream.lines {
                try Task.checkCancellation()
                let parsed = Self.parseGeminiSseLine(line)
                switch parsed {
                case .delta(let text):
                    full += text
                    await onDelta(text)
                case .error(let raw):
                    DiagLog.i(Self.tag, "\(config.provider.id) sse error: \(String(raw.prefix(240)))")
                    streamError = "对话模型：\(classifyTextFault(code: 0, body: raw))"
                case .done:
                    break
                case .skip:
                    continue
                }
                if streamError != nil { break }
                if case .done = parsed { break }
            }
            if let err = streamError { return .failed(err) }
            let trimmed = full.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? .failed(ProviderFault.chatEmpty) : .done(trimmed)
        } catch is CancellationError {
            return .failed("")
        } catch {
            DiagLog.i(Self.tag, "\(config.provider.id) stream failed: \(error.localizedDescription)")
            return .failed(
                ProviderFault.classifyException(
                    error,
                    networkNotice: ProviderFault.networkFailed,
                    fallbackNotice: ProviderFault.chatFailed
                )
            )
        }
    }

    public func analyzeOutcome(text: String, turnId: String, context: String?) async -> AnalysisOutcome {
        guard config.ready, !text.isBlank else { return .failed("") }
        let targetUrl = geminiUrl(stream: false)
        if URL(string: targetUrl) != nil && !VocaNet.isSafeEndpointUrl(targetUrl) {
            return .failed(ProviderFault.unsafeEndpoint)
        }
        guard let request = buildRequest(prompt: analysisPrompt(text: text, context: context), task: .analysis) else {
            return .failed(ProviderFault.config)
        }
        let body: String
        switch await executeTextPost(request: request, session: session, tag: Self.tag, providerId: config.provider.id) {
        case .ok(let raw): body = raw
        case .err(let notice): return .failed(notice)
        }
        guard let content = Self.geminiReplyText(body),
              let parsed = AnalysisReportParser.parseAnalysisReport(raw: content, original: text, turnId: turnId) else {
            return .failed("返回格式异常，请稍后重试")
        }
        return .done(parsed)
    }

    public func translate(text: String) async -> String? {
        guard config.ready, !text.isBlank,
              let request = buildRequest(prompt: translatePrompt(text), task: .plain) else {
            return nil
        }
        guard case .ok(let body) = await executeTextPost(request: request, session: session, tag: Self.tag, providerId: config.provider.id) else {
            return nil
        }
        let res = Self.geminiReplyText(body)?.trimmingCharacters(in: .whitespacesAndNewlines)
        return res?.isEmpty == false ? res : nil
    }

    public func name(transcript: String) async -> String? {
        guard config.ready, !transcript.isBlank,
              let request = buildRequest(prompt: sessionNamePrompt(transcript), task: .plain) else {
            return nil
        }
        guard case .ok(let body) = await executeTextPost(request: request, session: session, tag: Self.tag, providerId: config.provider.id),
              let raw = Self.geminiReplyText(body) else {
            return nil
        }
        let cleaned = trimQuotesAndDecorations(raw, chars: "\"「」。\n")
        return cleaned.isEmpty ? nil : String(cleaned.prefix(TextEngineConstants.textMaxNameChars))
    }

    public func memorize(memory: String, material: String) async -> String? {
        guard config.ready, !material.isBlank,
              let request = buildRequest(prompt: memoryPrompt(memory: memory, material: material), task: .plain) else {
            return nil
        }
        guard case .ok(let body) = await executeTextPost(request: request, session: session, tag: Self.tag, providerId: config.provider.id),
              let raw = Self.geminiReplyText(body),
              let parsed = AnalysisReportParser.parseMemory(raw) else {
            return nil
        }
        let cleaned = trimQuotesAndDecorations(parsed, chars: "\"「」\n`")
        return cleaned.isEmpty ? nil : cleaned
    }

    private func geminiUrl(stream: Bool) -> String {
        var base = config.endpoint.trimmingCharacters(in: .whitespacesAndNewlines)
        while base.hasSuffix("/") { base.removeLast() }
        let normalizedModel = ModelsJson.normalize(config.model)
        let action = stream ? "streamGenerateContent?alt=sse" : "generateContent"
        return "\(base)/models/\(normalizedModel):\(action)"
    }

    private func buildRequest(prompt: String, task: TextTask) -> URLRequest? {
        guard let url = config.signedUrl(geminiUrl(stream: false)) else { return nil }
        let enableThinking = task.allowsThinking && config.thinking && config.modelMeta?.thinking != false
        let cap: Int
        if let mo = config.modelMeta?.maxOutput, mo > 0 {
            cap = min(mo, TextEngineConstants.analysisMaxOutput)
        } else {
            cap = TextEngineConstants.analysisMaxOutput
        }
        var genConfig: [String: Any] = [
            "temperature": 0.3,
            "maxOutputTokens": cap,
        ]
        if task.jsonMode && config.provider.jsonMode {
            genConfig["responseMimeType"] = "application/json"
        }
        if !enableThinking {
            genConfig["thinkingConfig"] = ["thinkingBudget": 0]
        }
        var body: [String: Any] = [
            "contents": [
                [
                    "role": "user",
                    "parts": [["text": config.promptWithinContext(prompt)]],
                ]
            ],
            "generationConfig": genConfig,
        ]
        if !task.systemPrompt.isBlank {
            body["systemInstruction"] = ["parts": [["text": task.systemPrompt]]]
        }
        var req = config.baseRequest(url: url)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(body)
        return req
    }

    private func buildDialogueRequest(systemPrompt: String, history: [DialogueMessage]) -> URLRequest? {
        guard let url = config.signedUrl(geminiUrl(stream: true)) else { return nil }
        let kept = config.historyWithinContext(systemPrompt: systemPrompt, history: history)
        let cap: Int
        if let mo = config.modelMeta?.maxOutput, mo > 0 {
            cap = min(mo, TextEngineConstants.dialogueMaxOutput)
        } else {
            cap = TextEngineConstants.dialogueMaxOutput
        }
        let contents: [[String: Any]] = kept.map { msg in
            [
                "role": msg.role == "user" ? "user" : "model",
                "parts": [["text": msg.content]],
            ]
        }
        var body: [String: Any] = [
            "contents": contents,
            "generationConfig": [
                "temperature": 0.7,
                "maxOutputTokens": cap,
                "thinkingConfig": ["thinkingBudget": 0],
            ],
        ]
        if !systemPrompt.isBlank {
            body["systemInstruction"] = ["parts": [["text": systemPrompt]]]
        }
        var req = config.baseRequest(url: url)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        req.httpBody = VocaNet.encodeJson(body)
        return req
    }

    private static func parseGeminiSseLine(_ rawLine: String) -> SseLine {
        let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
        guard line.hasPrefix("data:") else { return .skip }
        let payload = String(line.dropFirst("data:".count)).trimmingCharacters(in: .whitespacesAndNewlines)
        if payload.isEmpty { return .skip }
        if payload == "[DONE]" { return .done }
        guard let root = VocaNet.parseJsonObject(payload) else { return .skip }
        if let err = root["error"], !(err is NSNull) {
            return .error(payload)
        }
        if let delta = extractPartsText(root), !delta.isEmpty {
            return .delta(delta)
        }
        return .skip
    }

    public static func geminiReplyText(_ raw: String) -> String? {
        guard let root = VocaNet.parseJsonObject(raw) else { return nil }
        guard let text = extractPartsText(root), !text.isBlank else { return nil }
        return text
    }

    private static func extractPartsText(_ root: [String: Any]) -> String? {
        guard let candidates = root.arrayField("candidates"),
              let first = candidates.first as? [String: Any],
              let parts = first.objField("content")?.arrayField("parts") else {
            return nil
        }
        var joined = ""
        for elem in parts {
            guard let part = elem as? [String: Any] else { continue }
            if part.boolField("thought") == true { continue }
            if let text = part.stringField("text") {
                joined += text
            }
        }
        return joined.isEmpty ? nil : joined
    }
}

// MARK: - Factory

public enum TextEngineFactory {
    public static func create(
        config: TextEngineConfig,
        session: URLSession = TextEngineConstants.defaultSession,
        hosted: Bool = false,
        onResponse: (@Sendable (HTTPURLResponse) -> Void)? = nil,
        onSseComment: (@Sendable (String) -> Void)? = nil
    ) -> TurnAnalyzer {
        let trimmedEndpoint = config.endpoint.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let proto: TextProtocol = (config.provider.custom && trimmedEndpoint.hasSuffix("/responses"))
            ? .openAiResponses
            : config.provider.`protocol`
        switch proto {
        case .openAiResponses:
            return OpenAiResponsesEngine(config: config, session: session)
        case .geminiNative:
            return GeminiNativeEngine(config: config, session: session)
        case .openAiChat:
            return OpenAiCompatibleEngine(
                config: config,
                session: session,
                hosted: hosted,
                onResponse: onResponse,
                onSseComment: onSseComment
            )
        }
    }
}

public enum TurnAnalyzerFactory {
    public static func of(_ settings: AnalysisSettings, models: [TextModel] = []) -> TurnAnalyzer {
        TextEngineFactory.create(config: TextEngineConfig.of(settings, models: models))
    }
}
