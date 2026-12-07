package com.voca.speaker.data.analysis

import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.useCancellable
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 两张清单的取数：供应商自己的 /models 与 models.dev 的公开目录。
 * 这里只拼请求、看状态码、读响应体，解析与合并全在 [ModelCatalog] 里。
 */
class ModelCatalogFetcher(
    private val client: OkHttpClient = catalogClient,
) {

    /** 带该供应商自己的密钥取一次清单，401、超时、断网都返回 null，调用方据此保留旧清单。 */
    suspend fun models(config: TextEngineConfig): List<TextModel>? = withContext(Dispatchers.IO) {
        val request = config.modelsRequest() ?: return@withContext null
        body(request)?.let(ModelCatalog::available)
    }

    /** models.dev 的目录里 key 那一家的清单，取不到就当没有，可用集合仍由 /models 决定。 */
    suspend fun directory(key: String): List<TextModel> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(DirectoryUrl).get().build()
        body(request)?.let { ModelCatalog.directory(it, key) }.orEmpty()
    }

    /** 自定义端点兜底查全量目录（原厂优先），仅用于补齐 /models 未返回的窗口与输出上限。 */
    suspend fun directoryAll(): List<TextModel> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(DirectoryUrl).get().build()
        body(request)?.let(ModelCatalog::directoryAll).orEmpty()
    }

    private suspend fun body(request: Request): String? = try {
        VocaNet.withRetry(
            maxAttempts = 2,
            shouldRetry = { it is IOException || it is TransientHttpException },
        ) {
            client.newCall(request).useCancellable { response ->
                val text = response.body.string()
                when {
                    response.isSuccessful -> text
                    isTransientHttpStatus(response.code) -> {
                        DiagLog.log(TAG, "models transient ${response.code}: ${text.take(160)}")
                        throw TransientHttpException(response.code, text)
                    }
                    else -> {
                        DiagLog.log(TAG, "models ${response.code}: ${text.take(160)}")
                        null
                    }
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DiagLog.log(TAG, "models request failed: ${e.message}")
        null
    }

    companion object {
        const val DirectoryUrl = "https://models.dev/api.json"

        private const val TAG = "ModelCatalogFetcher"

        internal val catalogClient: OkHttpClient by lazy {
            VocaNet.client(connectSec = 8, readSec = 20, writeSec = 15)
        }
    }
}
