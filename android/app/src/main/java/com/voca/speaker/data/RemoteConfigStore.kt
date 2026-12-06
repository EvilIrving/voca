package com.voca.speaker.data

import android.content.Context
import androidx.compose.runtime.Immutable
import com.voca.speaker.BuildConfig
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.intField
import com.voca.speaker.data.net.objField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.stringField
import com.voca.speaker.data.net.useCancellable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

@Immutable
@Serializable
data class RemoteConfig(
    val minVersionCode: Int = 0,
    val latestVersionCode: Int = 0,
    val latestVersionName: String = "",
    val updateUrl: String = "",
    val maintenanceMessage: String = "",
    val noticeBanner: String = "",
    val flags: Map<String, Boolean> = emptyMap(),
    val fetchedAtMs: Long = 0L,
) {
    fun requiresForceUpdate(currentVersionCode: Int): Boolean =
        minVersionCode > 0 && currentVersionCode < minVersionCode

    fun hasOptionalUpdate(currentVersionCode: Int): Boolean =
        latestVersionCode > 0 &&
            currentVersionCode < latestVersionCode &&
            !requiresForceUpdate(currentVersionCode)

    fun isInMaintenance(): Boolean = maintenanceMessage.isNotBlank()

    fun isEnabled(flag: String, default: Boolean = false): Boolean =
        flags[flag] ?: default
}

sealed interface UpdateCheckResult {
    data class ForceUpdate(val config: RemoteConfig) : UpdateCheckResult
    data class OptionalUpdate(val config: RemoteConfig) : UpdateCheckResult
    data class Maintenance(val config: RemoteConfig) : UpdateCheckResult
    data class UpToDate(val config: RemoteConfig) : UpdateCheckResult
    data class Failed(val notice: String) : UpdateCheckResult
}

/**
 * 托管治理配置本机缓存：启动和读取阶段完全留在设备本地，
 * 仅在调用方确认托管模式开启并显式调用 [refresh] 或 [checkUpdate] 时才向托管端拉取更新，
 * 避免未开启托管时产生任何额外外联。
 */
class RemoteConfigStore internal constructor(
    private val file: File,
    private val customClient: OkHttpClient? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val allowLocalCleartext: Boolean = BuildConfig.DEBUG,
) {
    constructor(context: Context) : this(
        file = File((context.applicationContext ?: context).filesDir, FileName),
    )

    private val writeLock = Any()
    private val _config = MutableStateFlow(readFromDisk(file))
    val config: StateFlow<RemoteConfig> = _config.asStateFlow()

    /**
     * 拉取最新治理配置并原子落盘；遇到非法地址、404、断网或损坏报文时静默保留上次缓存，
     * 不打断正在进行的练习流程。
     */
    suspend fun refresh(
        baseUrl: String,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
    ): RemoteConfig = when (val outcome = fetchLatest(baseUrl, currentVersionCode)) {
        is FetchOutcome.Ok -> outcome.config
        is FetchOutcome.Err -> _config.value
    }

    /**
     * 显式检查更新：把网络与协议失败从有效响应里剥离出来，避免把请求失败误报成「已是最新版」，
     * 仅在拿到有效配置时更新并落盘缓存。
     */
    suspend fun checkUpdate(
        baseUrl: String,
        currentVersionCode: Int = BuildConfig.VERSION_CODE,
    ): UpdateCheckResult = when (val outcome = fetchLatest(baseUrl, currentVersionCode)) {
        is FetchOutcome.Err -> UpdateCheckResult.Failed(outcome.notice)
        is FetchOutcome.Ok -> classifyUpdate(outcome.config, currentVersionCode)
    }

    private sealed interface FetchOutcome {
        data class Ok(val config: RemoteConfig) : FetchOutcome
        data class Err(val notice: String) : FetchOutcome
    }

    private suspend fun fetchLatest(
        baseUrl: String,
        currentVersionCode: Int,
    ): FetchOutcome {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isEmpty()) {
            DiagLog.w(TAG, "refresh skipped empty endpoint")
            return FetchOutcome.Err(ProviderFault.HOSTED_UNAVAILABLE)
        }
        if (!VocaNet.isSafeEndpointUrl(cleanBase, allowLocalCleartext = allowLocalCleartext)) {
            DiagLog.w(TAG, "refresh skipped unsafe endpoint")
            return FetchOutcome.Err(ProviderFault.UNSAFE_ENDPOINT)
        }
        val targetUrl = "$cleanBase/v1/client/config".toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("platform", "android")
            ?.addQueryParameter("version", currentVersionCode.toString())
            ?.build()
        if (targetUrl == null) {
            DiagLog.w(TAG, "refresh skipped invalid url")
            return FetchOutcome.Err(ProviderFault.UNSAFE_ENDPOINT)
        }
        val request = Request.Builder()
            .url(targetUrl)
            .get()
            .build()
        return withContext(Dispatchers.IO) {
            try {
                (customClient ?: defaultClient).newCall(request).useCancellable { response ->
                    if (!response.isSuccessful) {
                        DiagLog.w(
                            TAG,
                            "refresh http failed",
                            mapOf("status" to response.code, "version" to currentVersionCode),
                        )
                        val notice = if (response.code == 429) ProviderFault.Busy else UPDATE_CHECK_FAILED
                        return@useCancellable FetchOutcome.Err(notice)
                    }
                    val raw = response.body.string()
                    val parsed = parseRemoteConfigPayload(
                        raw = raw,
                        fetchedAtMs = clock(),
                        allowLocalCleartext = allowLocalCleartext,
                    )
                    if (parsed == null) {
                        DiagLog.w(TAG, "refresh invalid payload", mapOf("version" to currentVersionCode))
                        return@useCancellable FetchOutcome.Err(UPDATE_CHECK_FAILED)
                    }
                    synchronized(writeLock) {
                        writeToDiskLocked(parsed)
                        _config.value = parsed
                    }
                    FetchOutcome.Ok(parsed)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                DiagLog.w(TAG, "refresh io failed", mapOf("version" to currentVersionCode), e)
                FetchOutcome.Err(ProviderFault.NETWORK_FAILED)
            } catch (e: Exception) {
                DiagLog.w(TAG, "refresh failed", mapOf("version" to currentVersionCode), e)
                FetchOutcome.Err(UPDATE_CHECK_FAILED)
            }
        }
    }

    private fun classifyUpdate(config: RemoteConfig, currentVersionCode: Int): UpdateCheckResult = when {
        config.isInMaintenance() -> UpdateCheckResult.Maintenance(config)
        config.requiresForceUpdate(currentVersionCode) -> UpdateCheckResult.ForceUpdate(config)
        config.hasOptionalUpdate(currentVersionCode) -> UpdateCheckResult.OptionalUpdate(config)
        else -> UpdateCheckResult.UpToDate(config)
    }

    private fun readFromDisk(target: File): RemoteConfig {
        if (!target.isFile) return RemoteConfig()
        return runCatching {
            val raw = target.readText(Charsets.UTF_8)
            if (raw.isBlank()) {
                RemoteConfig()
            } else {
                VocaNet.json.decodeFromString(RemoteConfig.serializer(), raw)
            }
        }.onFailure { error ->
            DiagLog.w(TAG, "load cached config failed", error = error)
        }.getOrDefault(RemoteConfig())
    }

    private fun writeToDiskLocked(config: RemoteConfig) {
        runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val tmp = if (parent != null) File(parent, "${file.name}.tmp") else File("${file.path}.tmp")
            val encoded = VocaNet.json.encodeToString(RemoteConfig.serializer(), config)
            FileOutputStream(tmp, false).use { out ->
                out.write(encoded.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }.onFailure { error ->
            DiagLog.w(TAG, "persist config failed", error = error)
        }
    }

    companion object {
        internal const val FileName = "remote_config.json"
        internal const val UPDATE_CHECK_FAILED = "检查更新失败，请稍后重试"
        private const val TAG = "RemoteConfig"

        internal val defaultClient: OkHttpClient by lazy {
            VocaNet.client(
                connectSec = 8,
                readSec = 10,
                extraInterceptors = listOf(VocaNet.RequestIdInterceptor),
            )
        }
    }
}

/** 同时兼容托管接口常用的 snake_case 与客户端持久化使用的 camelCase 字段名。 */
internal fun parseRemoteConfigPayload(
    raw: String,
    fetchedAtMs: Long,
    allowLocalCleartext: Boolean = BuildConfig.DEBUG,
): RemoteConfig? {
    val root = parseJsonObject(raw) ?: return null
    val minVersionCode = (root.intField("min_version_code") ?: root.intField("minVersionCode") ?: 0).coerceAtLeast(0)
    val latestVersionCode = (root.intField("latest_version_code") ?: root.intField("latestVersionCode") ?: 0).coerceAtLeast(0)
    val latestVersionName = (root.stringField("latest_version_name") ?: root.stringField("latestVersionName")).orEmpty().trim()
    val rawUpdateUrl = (root.stringField("update_url") ?: root.stringField("updateUrl")).orEmpty().trim()
    // 只放行安全升级链接，防止远端配置被污染时诱导跳转到非 HTTPS 或非 HTTP 协议。
    val updateUrl = if (rawUpdateUrl.isEmpty() || VocaNet.isSafeEndpointUrl(rawUpdateUrl, allowLocalCleartext = allowLocalCleartext)) {
        rawUpdateUrl
    } else {
        ""
    }
    val maintenanceMessage = (root.stringField("maintenance_message") ?: root.stringField("maintenanceMessage")).orEmpty().trim()
    val noticeBanner = (root.stringField("notice_banner") ?: root.stringField("noticeBanner")).orEmpty().trim()
    val flags = root.objField("flags")?.entries?.mapNotNull { (key, value) ->
        val cleanKey = key.trim()
        val enabled = (value as? JsonPrimitive)?.booleanOrNull
        if (cleanKey.isNotEmpty() && enabled != null) cleanKey to enabled else null
    }?.toMap().orEmpty()
    return RemoteConfig(
        minVersionCode = minVersionCode,
        latestVersionCode = latestVersionCode,
        latestVersionName = latestVersionName,
        updateUrl = updateUrl,
        maintenanceMessage = maintenanceMessage,
        noticeBanner = noticeBanner,
        flags = flags,
        fetchedAtMs = fetchedAtMs,
    )
}
