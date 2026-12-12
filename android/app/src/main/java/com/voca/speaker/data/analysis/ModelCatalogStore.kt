package com.voca.speaker.data.analysis

import com.voca.speaker.data.db.ModelCatalogDao
import com.voca.speaker.data.db.ModelCatalogRow
import com.voca.speaker.data.db.VocaDatabase
import java.security.MessageDigest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * 每家供应商的模型清单缓存。清单连同拉取时间与密钥指纹落库，断网重开仍读得到上一次的结果。
 * 拉取失败保留上一次清单、不清空；没有密钥或密钥换了就不再沿用旧密钥下的清单。
 */
class ModelCatalogStore(
    private val dao: ModelCatalogDao,
    private val fetcher: ModelCatalogFetcher = ModelCatalogFetcher(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** 供应用图谱直接注入共享 [VocaDatabase]，复用同一数据库实例。 */
    constructor(
        db: VocaDatabase,
        fetcher: ModelCatalogFetcher = ModelCatalogFetcher(),
        now: () -> Long = System::currentTimeMillis,
    ) : this(db.modelCatalogs(), fetcher, now)

    /** 界面展开一家供应商时读的清单：官方供应商仅留最新一代主力模型，自定义端点保留全量。 */
    suspend fun models(providerId: String): List<TextModel> =
        ModelCatalog.visible(
            models = entryOf(providerId)?.models.orEmpty(),
            latestGenerationOnly = providerId != TextProviderCatalog.CustomId,
        )

    /** 装配请求时按 id 取元数据，越出展示截断的模型与日期快照也能查到。 */
    suspend fun model(providerId: String, modelId: String): TextModel? =
        ModelCatalog.find(entryOf(providerId)?.models.orEmpty(), modelId)

    /** 上一次拉取成功的时间，没成功过返回 null。 */
    suspend fun fetchedAt(providerId: String): Long? = entryOf(providerId)?.fetchedAt

    /**
     * 拉一次清单并写回缓存。密钥为空就地清掉该家的清单；
     * 拉取失败保留旧清单，但换了密钥之后的那次失败不能再拿旧密钥的清单顶上。
     */
    suspend fun refresh(
        provider: TextProvider,
        apiKey: String,
        endpoint: String = provider.endpoint,
        auth: AuthSpec = provider.auth,
    ): List<TextModel> {
        if (apiKey.isBlank() || endpoint.isBlank()) {
            clear(provider.id)
            return emptyList()
        }
        val tag = keyTag(apiKey)
        val previous = entryOf(provider.id)
        val sameKey = previous?.takeIf { it.keyTag == tag }
        val config = TextEngineConfig(
            provider = provider,
            model = "",
            endpoint = endpoint,
            auth = auth,
            apiKey = apiKey,
        )
        val live = fetcher.models(config)
        val merged = live?.let { models ->
            val available = ModelCatalog.available(models)
            val key = TextProviderCatalog.catalogKeyOf(provider.id)
            val directory = when {
                key != null -> fetcher.directory(key)
                available.any { it.context <= 0 || it.maxOutput <= 0 } -> fetcher.directoryAll()
                else -> emptyList()
            }
            ModelCatalog.merged(available, directory)
        }
        val latestOnly = provider.id != TextProviderCatalog.CustomId
        if (merged == null) {
            if (previous != null && sameKey == null) clear(provider.id)
            return ModelCatalog.visible(sameKey?.models.orEmpty(), latestGenerationOnly = latestOnly)
        }
        val ordered = ModelCatalog.ordered(merged)
        dao.put(
            ModelCatalogRow(
                providerId = provider.id,
                modelsJson = json.encodeToString(Serializer, ordered),
                fetchedAt = now(),
                keyTag = tag,
            ),
        )
        return ModelCatalog.visible(ordered, latestGenerationOnly = latestOnly)
    }

    suspend fun clear(providerId: String) = dao.clear(providerId)

    private suspend fun entryOf(providerId: String): Entry? = dao.byProvider(providerId)?.let { row ->
        val models = runCatching { json.decodeFromString(Serializer, row.modelsJson) }.getOrNull()
            ?: return null
        Entry(models, row.fetchedAt, row.keyTag)
    }

    private data class Entry(val models: List<TextModel>, val fetchedAt: Long, val keyTag: String)

    private companion object {
        val Serializer = ListSerializer(TextModel.serializer())
        val json = Json { ignoreUnknownKeys = true }

        /** 只留指纹，密钥本身不进库。 */
        fun keyTag(apiKey: String): String = MessageDigest.getInstance("SHA-256")
            .digest(apiKey.toByteArray())
            .take(8)
            .joinToString("") { "%02x".format(it) }
    }
}
