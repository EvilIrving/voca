import Foundation

/// 供应商 `/models` 与 `models.dev/api.json` 目录抓取器：
/// 实现 Wave 1 定义的 `ModelCatalogFetching` 协议，供 `ModelCatalogStore` 刷新与补齐上下文窗口元数据。
public final class ModelCatalogFetcher: ModelCatalogFetching, @unchecked Sendable {
    public static let directoryUrl = "https://models.dev/api.json"
    private static let tag = "ModelCatalogFetcher"

    private let session: URLSession

    public init(session: URLSession = VocaNet.makeSession(requestTimeout: 20, resourceTimeout: 30)) {
        self.session = session
    }

    public func fetchModels(
        provider: TextProvider,
        apiKey: String,
        endpoint: String,
        auth: AuthSpec
    ) async -> [TextModel]? {
        let config = TextEngineConfig(
            provider: provider,
            model: "",
            endpoint: endpoint,
            auth: auth,
            apiKey: apiKey
        )
        guard let url = config.signedUrl(config.modelsUrl) else { return nil }
        let request = config.baseRequest(url: url, method: "GET")
        guard let raw = await fetchBody(request: request) else { return nil }
        return ModelCatalog.available(raw)
    }

    public func fetchDirectory(key: String) async -> [TextModel] {
        guard let url = URL(string: Self.directoryUrl) else { return [] }
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        guard let raw = await fetchBody(request: req) else { return [] }
        return ModelCatalog.directory(raw, key: key)
    }

    public func fetchDirectoryAll() async -> [TextModel] {
        guard let url = URL(string: Self.directoryUrl) else { return [] }
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        guard let raw = await fetchBody(request: req) else { return [] }
        return ModelCatalog.directoryAll(raw)
    }

    private func fetchBody(request: URLRequest) async -> String? {
        do {
            return try await VocaNet.withRetry(
                maxAttempts: 2,
                initialDelayMs: 250,
                shouldRetry: { VocaNet.isTransientNetworkError($0) }
            ) { [session] _ in
                let (data, http) = try await VocaNet.data(for: request, session: session)
                let text = String(decoding: data, as: UTF8.self)
                if (200...299).contains(http.statusCode) {
                    return text
                }
                if http.statusCode == 502 || http.statusCode == 503 || http.statusCode == 504 {
                    DiagLog.i(Self.tag, "models transient \(http.statusCode): \(String(text.prefix(160)))")
                    throw VocaHttpTransientError(statusCode: http.statusCode, notice: "")
                }
                DiagLog.i(Self.tag, "models \(http.statusCode): \(String(text.prefix(160)))")
                return nil
            }
        } catch is CancellationError {
            return nil
        } catch {
            DiagLog.i(Self.tag, "models request failed: \(error.localizedDescription)")
            return nil
        }
    }
}
