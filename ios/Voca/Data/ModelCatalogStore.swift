import CryptoKit
import Foundation

/// 网络拉取抽象：Wave 2 接入实际 /models 与 models.dev 抓取器后可直接注入。
public protocol ModelCatalogFetching: Sendable {
    func fetchModels(provider: TextProvider, apiKey: String, endpoint: String, auth: AuthSpec) async -> [TextModel]?
    func fetchDirectory(key: String) async -> [TextModel]
    func fetchDirectoryAll() async -> [TextModel]
}

/// 每家供应商的模型清单缓存：清单连同拉取时刻与 SHA-256 密钥指纹落库，断网重开仍读得到。
public final class ModelCatalogStore: @unchecked Sendable {
    private let db: VocaDatabase
    private let now: @Sendable () -> Int64
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    public init(
        db: VocaDatabase,
        now: @escaping @Sendable () -> Int64 = { SessionStore.nowMs() }
    ) {
        self.db = db
        self.now = now
    }

    public func models(providerId: String) async -> [TextModel] {
        let entry = await entryOf(providerId)
        return ModelCatalog.visible(
            entry?.models ?? [],
            latestGenerationOnly: providerId != TextProviderCatalog.customId
        )
    }

    public func model(providerId: String, modelId: String) async -> TextModel? {
        let entry = await entryOf(providerId)
        return ModelCatalog.find(entry?.models ?? [], modelId: modelId)
    }

    public func fetchedAt(providerId: String) async -> Int64? {
        await entryOf(providerId)?.fetchedAt
    }

    public func save(providerId: String, models: [TextModel], apiKey: String) async {
        let ordered = ModelCatalog.ordered(models)
        guard let data = try? encoder.encode(ordered),
              let json = String(data: data, encoding: .utf8) else {
            return
        }
        let row = ModelCatalogRow(
            providerId: providerId,
            modelsJson: json,
            fetchedAt: now(),
            keyTag: Self.keyTag(apiKey)
        )
        try? await db.putModelCatalog(row)
    }

    public func refresh(
        provider: TextProvider,
        apiKey: String,
        endpoint: String? = nil,
        auth: AuthSpec? = nil,
        fetcher: ModelCatalogFetching
    ) async -> [TextModel] {
        let resolvedEndpoint = endpoint ?? provider.endpoint
        let resolvedAuth = auth ?? provider.auth
        if apiKey.isBlank || resolvedEndpoint.isBlank {
            await clear(providerId: provider.id)
            return []
        }

        let tag = Self.keyTag(apiKey)
        let previous = await entryOf(provider.id)
        let sameKey = previous?.keyTag == tag ? previous : nil

        let live = await fetcher.fetchModels(
            provider: provider,
            apiKey: apiKey,
            endpoint: resolvedEndpoint,
            auth: resolvedAuth
        )
        let latestOnly = provider.id != TextProviderCatalog.customId
        guard let live else {
            if previous != nil && sameKey == nil {
                await clear(providerId: provider.id)
            }
            return ModelCatalog.visible(sameKey?.models ?? [], latestGenerationOnly: latestOnly)
        }

        let available = ModelCatalog.available(live)
        let directory: [TextModel]
        if let key = TextProviderCatalog.catalogKeyOf(provider.id) {
            directory = await fetcher.fetchDirectory(key: key)
        } else if available.contains(where: { $0.context <= 0 || $0.maxOutput <= 0 }) {
            directory = await fetcher.fetchDirectoryAll()
        } else {
            directory = []
        }

        let merged = ModelCatalog.merged(available: available, directory: directory)
        let ordered = ModelCatalog.ordered(merged)
        await save(providerId: provider.id, models: ordered, apiKey: apiKey)
        return ModelCatalog.visible(ordered, latestGenerationOnly: latestOnly)
    }

    public func clear(providerId: String) async {
        try? await db.deleteModelCatalog(providerId: providerId)
    }

    /// 仅留前 8 字节 SHA-256 指纹（16 位小写十六进制），密钥原文不进库。
    public static func keyTag(_ apiKey: String) -> String {
        let digest = SHA256.hash(data: Data(apiKey.utf8))
        return digest.prefix(8).map { String(format: "%02x", $0) }.joined()
    }

    private struct Entry {
        let models: [TextModel]
        let fetchedAt: Int64
        let keyTag: String
    }

    private func entryOf(_ providerId: String) async -> Entry? {
        guard let row = try? await db.modelCatalogByProvider(providerId),
              let data = row.modelsJson.data(using: .utf8),
              let models = try? decoder.decode([TextModel].self, from: data) else {
            return nil
        }
        return Entry(models: models, fetchedAt: row.fetchedAt, keyTag: row.keyTag)
    }
}
