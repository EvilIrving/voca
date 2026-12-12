import Foundation

/// 鉴权在请求上的落点。目录给每个供应商定一份默认值，自定义端点可以三样都手填。
public struct AuthSpec: Hashable, Sendable {
    public let kind: AuthKind
    public let name: String
    public let prefix: String

    public init(kind: AuthKind, name: String = "", prefix: String = "") {
        self.kind = kind
        self.name = name
        self.prefix = prefix
    }

    public static func bearer() -> AuthSpec {
        AuthSpec(kind: .bearer, name: "Authorization", prefix: "Bearer ")
    }

    public static func header(_ name: String, prefix: String = "") -> AuthSpec {
        AuthSpec(kind: .header, name: name, prefix: prefix)
    }

    public static func query(_ name: String) -> AuthSpec {
        AuthSpec(kind: .query, name: name)
    }
}

/// 单个文本模型的元数据。context 与 maxOutput 为 0 表示尚未同步到真实值。
public struct TextModel: Identifiable, Codable, Hashable, Sendable {
    public let id: String
    public let context: Int
    public let maxOutput: Int
    public let thinking: Bool
    public let defaultEffort: String?
    public let effortLevels: [String]
    public let releaseDate: String?

    public init(
        id: String,
        context: Int = 0,
        maxOutput: Int = 0,
        thinking: Bool = false,
        defaultEffort: String? = nil,
        effortLevels: [String] = [],
        releaseDate: String? = nil
    ) {
        self.id = id
        self.context = context
        self.maxOutput = maxOutput
        self.thinking = thinking
        self.defaultEffort = defaultEffort
        self.effortLevels = effortLevels
        self.releaseDate = releaseDate
    }

    public var effort: String? {
        defaultEffort ?? effortLevels.first
    }
}

/// 显式关闭思维链的请求字段格式：部分模型默认开启思考，仅靠省略字段无法压低首字延迟。
public enum ThinkingOffMode: Hashable, Sendable {
    case none
    case thinkingDisabled
    case enableThinkingFalse
}

/// 文本引擎底层协议：OpenAI 走 Responses，Gemini 走 GenerateContent，其余兼容端点走 Chat Completions。
public enum TextProtocol: Hashable, Sendable {
    case openAiResponses
    case openAiChat
    case geminiNative
}

public struct TextProvider: Identifiable, Hashable, Sendable {
    public let id: String
    public let label: String
    public let endpoint: String
    public let auth: AuthSpec
    public let models: [TextModel]
    public let headers: [String: String]
    public let jsonMode: Bool
    public let custom: Bool
    public let thinkingOff: ThinkingOffMode
    public let `protocol`: TextProtocol

    public init(
        id: String,
        label: String,
        endpoint: String,
        auth: AuthSpec,
        models: [TextModel] = [],
        headers: [String: String] = [:],
        jsonMode: Bool = true,
        custom: Bool = false,
        thinkingOff: ThinkingOffMode = .none,
        protocol proto: TextProtocol = .openAiChat
    ) {
        self.id = id
        self.label = label
        self.endpoint = endpoint
        self.auth = auth
        self.models = models
        self.headers = headers
        self.jsonMode = jsonMode
        self.custom = custom
        self.thinkingOff = thinkingOff
        self.`protocol` = proto
    }

    public var chatUrl: String {
        Self.appendPath(endpoint, "chat/completions")
    }

    public var modelsUrl: String {
        Self.modelsUrl(endpoint)
    }

    public static func appendPath(_ base: String, _ path: String) -> String {
        var trimmed = base
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        return trimmed.hasSuffix("/\(path)") ? trimmed : "\(trimmed)/\(path)"
    }

    public static func modelsUrl(_ base: String) -> String {
        var trimmed = base
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        let root: String
        if trimmed.hasSuffix("/chat/completions") {
            root = String(trimmed.dropLast("/chat/completions".count))
        } else if trimmed.hasSuffix("/responses") {
            root = String(trimmed.dropLast("/responses".count))
        } else {
            root = trimmed
        }
        return appendPath(root, "models")
    }
}

/// 六家预置供应商加一个自定义端点。目录只管端点、鉴权与展示名，模型清单全部来自接口与缓存。
public enum TextProviderCatalog {
    public static let customId = "custom"
    public static let geminiId = "gemini"

    public static let deepseek = TextProvider(
        id: "deepseek",
        label: "DeepSeek",
        endpoint: "https://api.deepseek.com/v1",
        auth: .bearer(),
        thinkingOff: .thinkingDisabled
    )

    public static let qwen = TextProvider(
        id: "qwen",
        label: "千问",
        endpoint: "https://dashscope.aliyuncs.com/compatible-mode/v1",
        auth: .bearer(),
        thinkingOff: .enableThinkingFalse
    )

    public static let gemini = TextProvider(
        id: geminiId,
        label: "Gemini",
        endpoint: "https://generativelanguage.googleapis.com/v1beta",
        auth: .header("x-goog-api-key"),
        protocol: .geminiNative
    )

    public static let openai = TextProvider(
        id: "openai",
        label: "OpenAI",
        endpoint: "https://api.openai.com/v1",
        auth: .bearer(),
        protocol: .openAiResponses
    )

    public static let kimi = TextProvider(
        id: "kimi",
        label: "Kimi",
        endpoint: "https://api.moonshot.cn/v1",
        auth: .bearer()
    )

    public static let glm = TextProvider(
        id: "glm",
        label: "GLM",
        endpoint: "https://open.bigmodel.cn/api/paas/v4",
        auth: .bearer()
    )

    public static let custom = TextProvider(
        id: customId,
        label: "自定义端点",
        endpoint: "",
        auth: .bearer(),
        custom: true
    )

    public static let all: [TextProvider] = [deepseek, qwen, gemini, openai, kimi, glm, custom]

    public static func of(_ id: String) -> TextProvider? {
        all.first { $0.id == id }
    }

    private static let catalogKeys: [String: String] = [
        deepseek.id: "deepseek",
        qwen.id: "alibaba",
        gemini.id: "google",
        openai.id: "openai",
        kimi.id: "moonshotai",
        glm.id: "zhipuai",
    ]

    public static func catalogKeyOf(_ providerId: String) -> String? {
        catalogKeys[providerId]
    }
}

/// models.json 与各家 /models 清单的解析：支持 data 数组、models 数组、按 id 作键的对象三种外壳。
public enum ModelsJson {
    public static func parse(_ raw: String) -> [TextModel] {
        guard let data = raw.data(using: .utf8),
              let root = try? JSONSerialization.jsonObject(with: data, options: []) else {
            return []
        }
        return extractEntries(root).compactMap { id, obj in model(id: id, entry: obj) }
    }

    public static func normalize(_ id: String) -> String {
        let trimmed = id.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.hasPrefix("models/") ? String(trimmed.dropFirst("models/".count)) : trimmed
    }

    static func model(id: String, entry: [String: Any]) -> TextModel? {
        if let methods = stringArray(entry["supportedGenerationMethods"]),
           !methods.contains(where: { $0.caseInsensitiveCompare("generateContent") == .orderedSame }) {
            return nil
        }
        let rawId = id.isBlank
            ? (nonBlankString(entry["id"]) ?? nonBlankString(entry["name"]) ?? "")
            : id
        let modelId = normalize(rawId)
        guard !modelId.isBlank else { return nil }

        let limit = entry["limit"] as? [String: Any]
        let top = entry["top_provider"] as? [String: Any]

        let context =
            intValue(entry["context_window"]) ??
            intValue(entry["context_length"]) ??
            intValue(entry["context"]) ??
            intValue(entry["context_size"]) ??
            intValue(entry["input_token_limit"]) ??
            intValue(entry["inputTokenLimit"]) ??
            intValue(entry["max_context_length"]) ??
            intValue(entry["max_context_tokens"]) ??
            intValue(entry["max_input_tokens"]) ??
            intValue(limit?["context"]) ??
            intValue(limit?["input"]) ??
            intValue(top?["context_length"]) ??
            0

        let maxOutput =
            intValue(entry["max_output_tokens"]) ??
            intValue(entry["max_tokens"]) ??
            intValue(entry["max_completion_tokens"]) ??
            intValue(entry["output_token_limit"]) ??
            intValue(entry["outputTokenLimit"]) ??
            intValue(limit?["output"]) ??
            intValue(top?["max_completion_tokens"]) ??
            0

        let levels = extractEffortLevels(entry)
        let thinking = extractThinking(entry, effortLevels: levels) ?? false
        let defaultEffort = extractDefaultEffort(entry)
        let releaseDate =
            nonBlankString(entry["release_date"]) ??
            nonBlankString(entry["released"]) ??
            nonBlankString(entry["releaseDate"])

        return TextModel(
            id: modelId,
            context: context,
            maxOutput: maxOutput,
            thinking: thinking,
            defaultEffort: defaultEffort,
            effortLevels: levels,
            releaseDate: releaseDate
        )
    }

    private static func extractEntries(_ root: Any) -> [(String, [String: Any])] {
        if let array = root as? [Any] {
            return arrayEntries(array)
        }
        guard let dict = root as? [String: Any] else { return [] }
        if let boxed = dict["data"] ?? dict["models"] {
            if let array = boxed as? [Any] {
                return arrayEntries(array)
            }
            if let obj = boxed as? [String: Any] {
                return obj.compactMap { key, val in
                    (val as? [String: Any]).map { (key, $0) }
                }
            }
            return []
        }
        guard !dict.isEmpty, dict.values.allSatisfy({ $0 is [String: Any] }) else {
            return []
        }
        return dict.compactMap { key, val in
            (val as? [String: Any]).map { (key, $0) }
        }
    }

    private static func arrayEntries(_ array: [Any]) -> [(String, [String: Any])] {
        array.compactMap { elem in
            guard let obj = elem as? [String: Any] else { return nil }
            guard let id = nonBlankString(obj["id"]) ?? nonBlankString(obj["name"]) else { return nil }
            return (id, obj)
        }
    }

    private static func extractDefaultEffort(_ entry: [String: Any]) -> String? {
        nonBlankString(entry["reasoning_effort"]) ??
            nonBlankString((entry["effort"] as? [String: Any])?["default"]) ??
            nonBlankString((entry["reasoning"] as? [String: Any])?["effort"]) ??
            nonBlankString((entry["thinking"] as? [String: Any])?["effort"])
    }

    private static func extractEffortLevels(_ entry: [String: Any]) -> [String] {
        let holders: [[String: Any]] = [
            entry,
            entry["effort"] as? [String: Any],
            entry["reasoning"] as? [String: Any],
            entry["thinking"] as? [String: Any],
        ].compactMap { $0 }
        let keys = ["supported_levels", "effort_levels", "levels", "supported_efforts"]
        for holder in holders {
            for key in keys {
                if let list = stringArray(holder[key]), !list.isEmpty {
                    return list
                }
            }
        }
        return []
    }

    private static func extractThinking(_ entry: [String: Any], effortLevels: [String]) -> Bool? {
        if let f = boolFlag(entry["reasoning"]) { return f }
        if let f = boolFlag(entry["supports_reasoning"]) { return f }
        if let f = boolFlag(entry["thinking"]) { return f }
        if let t = entry["thinking"] as? [String: Any] { return boolFlag(t["enabled"]) ?? true }
        if let r = entry["reasoning"] as? [String: Any] { return boolFlag(r["enabled"]) ?? true }
        if let caps = entry["capabilities"] as? [String: Any], let f = boolFlag(caps["reasoning"]) { return f }
        if !effortLevels.isEmpty { return true }
        if let params = stringArray(entry["supported_parameters"]) {
            return params.contains("reasoning") || params.contains("include_reasoning")
        }
        return nil
    }

    private static func nonBlankString(_ value: Any?) -> String? {
        guard let str = value as? String else { return nil }
        let trimmed = str.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    private static func intValue(_ value: Any?) -> Int? {
        if let num = value as? NSNumber {
            // 避免把 Bool 当 Int 读出
            if CFGetTypeID(num) == CFBooleanGetTypeID() { return nil }
            return num.intValue
        }
        if let str = value as? String {
            return Int(str.trimmingCharacters(in: .whitespacesAndNewlines))
        }
        return nil
    }

    private static func boolFlag(_ value: Any?) -> Bool? {
        if let num = value as? NSNumber, CFGetTypeID(num) == CFBooleanGetTypeID() {
            return num.boolValue
        }
        if let str = value as? String {
            switch str.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
            case "true", "1", "yes": return true
            case "false", "0", "no": return false
            default: return nil
            }
        }
        return nil
    }

    private static func stringArray(_ value: Any?) -> [String]? {
        guard let arr = value as? [Any] else { return nil }
        return arr.compactMap { item in
            nonBlankString(item)
        }
    }
}

/// 模型清单的可用集合、目录补齐与展示顺序（纯函数，与 Android ModelCatalog 完全对齐）。
public enum ModelCatalog {
    public static let perProvider = 5

    private static let nonChatKeywords = [
        "embed", "tts", "whisper", "transcribe", "realtime", "image", "imagen",
        "audio", "dall-e", "moderation", "rerank", "ocr", "sora", "veo",
    ]

    private static let firstPartyDirectoryKeys = [
        "deepseek", "alibaba", "google", "openai", "anthropic", "moonshotai", "zhipuai",
    ]

    public static func isChatModel(_ id: String) -> Bool {
        let lower = id.lowercased()
        return !nonChatKeywords.contains { lower.contains($0) }
    }

    public static func available(_ raw: String) -> [TextModel] {
        available(ModelsJson.parse(raw))
    }

    public static func available(_ models: [TextModel]) -> [TextModel] {
        var seen = Set<String>()
        var out: [TextModel] = []
        for model in models where isChatModel(model.id) {
            if seen.insert(model.id).inserted {
                out.append(model)
            }
        }
        return out
    }

    public static func directory(_ raw: String, key: String) -> [TextModel] {
        guard let data = raw.data(using: .utf8),
              let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let providerObj = root[key] as? [String: Any],
              let models = providerObj["models"] as? [String: Any] else {
            return []
        }
        return models.compactMap { id, val in
            (val as? [String: Any]).flatMap { ModelsJson.model(id: id, entry: $0) }
        }
    }

    public static func directoryAll(_ raw: String) -> [TextModel] {
        guard let data = raw.data(using: .utf8),
              let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return []
        }
        let orderedKeys = firstPartyDirectoryKeys.filter { root[$0] != nil } +
            root.keys.filter { !firstPartyDirectoryKeys.contains($0) }.sorted()
        var seen: [String: TextModel] = [:]
        var order: [String] = []
        for providerKey in orderedKeys {
            guard let providerObj = root[providerKey] as? [String: Any],
                  let models = providerObj["models"] as? [String: Any] else { continue }
            for (id, val) in models {
                guard let entry = val as? [String: Any],
                      let parsed = ModelsJson.model(id: id, entry: entry) else { continue }
                let key = parsed.id.lowercased()
                if let existing = seen[key] {
                    if existing.context <= 0 && parsed.context > 0 {
                        seen[key] = parsed
                    }
                } else {
                    seen[key] = parsed
                    order.append(key)
                }
            }
        }
        return order.compactMap { seen[$0] }
    }

    public static func find(_ models: [TextModel], modelId: String) -> TextModel? {
        guard !models.isEmpty else { return nil }
        let target = ModelsJson.normalize(modelId)
        guard !target.isBlank else { return nil }
        if let exact = models.first(where: { $0.id == target }) { return exact }
        let lower = target.lowercased()
        if let ci = models.first(where: { $0.id.lowercased() == lower }) { return ci }
        let base = stripDateSuffix(lower)
        if base != lower, let stripped = models.first(where: { $0.id.lowercased() == base }) { return stripped }
        if let slash = lower.lastIndex(of: "/") {
            let unprefixed = String(lower[lower.index(after: slash)...])
            if let hit = models.first(where: { $0.id.lowercased() == unprefixed }) { return hit }
            let unprefixedBase = stripDateSuffix(unprefixed)
            if unprefixedBase != unprefixed,
               let hit = models.first(where: { $0.id.lowercased() == unprefixedBase }) {
                return hit
            }
        }
        return nil
    }

    public static func merged(available: [TextModel], directory: [TextModel]) -> [TextModel] {
        guard !directory.isEmpty else { return available }
        var exact: [String: TextModel] = [:]
        var lower: [String: TextModel] = [:]
        for item in directory {
            exact[item.id] = item
            let lc = item.id.lowercased()
            if lower[lc] == nil { lower[lc] = item }
        }
        return available.map { live in
            guard let ref = exact[live.id] ?? lookupIndexed(lower, id: live.id) else { return live }
            return TextModel(
                id: live.id,
                context: live.context > 0 ? live.context : ref.context,
                maxOutput: live.maxOutput > 0 ? live.maxOutput : ref.maxOutput,
                thinking: live.thinking || ref.thinking,
                defaultEffort: live.defaultEffort ?? ref.defaultEffort,
                effortLevels: live.effortLevels.isEmpty ? ref.effortLevels : live.effortLevels,
                releaseDate: live.releaseDate ?? ref.releaseDate
            )
        }
    }

    public static func ordered(_ models: [TextModel]) -> [TextModel] {
        // 稳定排序：有发布日的在前按降序，无发布日的保留原序。
        let dated = models.filter { $0.releaseDate != nil }
            .sorted { ($0.releaseDate ?? "") > ($1.releaseDate ?? "") }
        let undated = models.filter { $0.releaseDate == nil }
        return dated + undated
    }

    public static func visible(
        _ models: [TextModel],
        limit: Int = perProvider,
        latestGenerationOnly: Bool = true
    ) -> [TextModel] {
        let sorted = ordered(models)
        guard latestGenerationOnly else { return sorted }
        let deduped = collapseSnapshots(sorted)
        let latestGen = filterLatestGeneration(deduped)
        let dated = latestGen.filter { $0.releaseDate != nil }
        return Array((dated.isEmpty ? latestGen : dated).prefix(limit))
    }

    private static func collapseSnapshots(_ sorted: [TextModel]) -> [TextModel] {
        let stableBases = Set(
            sorted
                .filter { stripSnapshotSuffix($0.id.lowercased()) == $0.id.lowercased() }
                .map { $0.id.lowercased() }
        )
        var seenBases = Set<String>()
        var result: [TextModel] = []
        for model in sorted {
            let lower = model.id.lowercased()
            let base = stripSnapshotSuffix(lower)
            let isSnapshot = base != lower
            if isSnapshot && stableBases.contains(base) { continue }
            if seenBases.insert(base).inserted {
                result.append(model)
            }
        }
        return result
    }

    private static func filterLatestGeneration(_ models: [TextModel]) -> [TextModel] {
        let majors = models.map { majorGeneration($0.id) }
        guard let maxMajor = majors.compactMap({ $0 }).max() else { return models }
        let filtered = zip(models, majors).compactMap { model, major -> TextModel? in
            (major == nil || major == maxMajor) ? model : nil
        }
        return filtered.isEmpty ? models : filtered
    }

    public static func majorGeneration(_ id: String) -> Int? {
        let tail = id.split(separator: "/").last.map(String.init)?.lowercased() ?? id.lowercased()
        let cleaned = tail.replacingOccurrences(
            of: #"(?i)(?:-\d{4}-\d{2}-\d{2}|-\d{8}|-\d+[bk]\b|\b\d+[bk]\b)"#,
            with: "",
            options: .regularExpression
        )
        guard let regex = try? NSRegularExpression(pattern: #"(?:^|[-_a-z])(?:v|k)?(\d+)(?:\.(\d+))?(?=$|[-_a-z])"#),
              let match = regex.firstMatch(in: cleaned, range: NSRange(cleaned.startIndex..., in: cleaned)),
              let range = Range(match.range(at: 1), in: cleaned),
              let major = Int(cleaned[range]),
              (1...20).contains(major) else {
            return nil
        }
        return major
    }

    private static func stripSnapshotSuffix(_ id: String) -> String {
        id.replacingOccurrences(
            of: #"(?i)-(?:\d{4}-\d{2}-\d{2}|\d{8}|\d{4}|\d{3}|exp(?:-[0-9a-z]+)*|preview-\d+(?:-\d+)*)$"#,
            with: "",
            options: .regularExpression
        )
    }

    public static func pick(_ models: [TextModel], current: String) -> String {
        models.first(where: { $0.id == current })?.id ?? models.first?.id ?? ""
    }

    private static func lookupIndexed(_ lowerIndex: [String: TextModel], id: String) -> TextModel? {
        let lower = id.lowercased()
        if let hit = lowerIndex[lower] { return hit }
        let base = stripDateSuffix(lower)
        if base != lower, let hit = lowerIndex[base] { return hit }
        if let slash = lower.lastIndex(of: "/") {
            let unprefixed = String(lower[lower.index(after: slash)...])
            if let hit = lowerIndex[unprefixed] { return hit }
            let unprefixedBase = stripDateSuffix(unprefixed)
            if unprefixedBase != unprefixed, let hit = lowerIndex[unprefixedBase] { return hit }
        }
        return nil
    }

    private static func stripDateSuffix(_ id: String) -> String {
        id.replacingOccurrences(
            of: #"-(?:\d{4}-\d{2}-\d{2}|\d{8})$"#,
            with: "",
            options: .regularExpression
        )
    }
}
