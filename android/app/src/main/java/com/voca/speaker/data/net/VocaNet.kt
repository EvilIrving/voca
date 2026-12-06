package com.voca.speaker.data.net

import com.voca.speaker.BuildConfig
import com.voca.speaker.data.DiagLog
import java.io.IOException
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource

/**
 * 统一网络传输底座：所有 HTTP/WebSocket 适配器共享同一连接池、调度器、JSON 解析器与诊断观测，
 * 避免各供应商适配器各自建池消耗线程与重复握手。
 */
object VocaNet {

    const val HEADER_REQUEST_ID: String = "X-Request-Id"
    const val HEADER_TRACEPARENT: String = "traceparent"
    const val HEADER_IDEMPOTENCY_KEY: String = "Idempotency-Key"

    private const val SLOW_CALL_MS: Long = 3_000L
    private const val MAX_RETRY_DELAY_MS: Long = 10_000L
    private val LOCAL_CLEARTEXT_HOSTS: Set<String> = setOf("127.0.0.1", "localhost", "10.0.2.2", "::1")

    /** 供应商返回体与流式增量偶有非严格 JSON 写法，保留宽松解析并忽略未知字段。 */
    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
    }

    val JSON_MEDIA_TYPE: MediaType = "application/json; charset=utf-8".toMediaType()
    val EMPTY_BODY: RequestBody = ByteArray(0).toRequestBody(null)

    val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 12
                },
            )
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .eventListenerFactory { NetEventListener() }
            .build()
    }

    /** 派生按场景定制超时与拦截器的客户端，底层始终复用 [baseClient] 的连接池与调度线程。 */
    fun client(
        connectSec: Long = 10,
        readSec: Long = 30,
        writeSec: Long = 30,
        callSec: Long = 0,
        extraInterceptors: List<Interceptor> = emptyList(),
    ): OkHttpClient = baseClient.newBuilder()
        .connectTimeout(connectSec, TimeUnit.SECONDS)
        .readTimeout(readSec, TimeUnit.SECONDS)
        .writeTimeout(writeSec, TimeUnit.SECONDS)
        .callTimeout(callSec, TimeUnit.SECONDS)
        .apply { extraInterceptors.forEach(::addInterceptor) }
        .build()

    fun newRequestId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

    fun newIdempotencyKey(): String = UUID.randomUUID().toString()

    // UUID v4 固定含非零版本位，直接去掉连字符即可保证 W3C trace-id 与 parent-id 永不全零。
    fun newTraceparent(): String {
        val traceId = UUID.randomUUID().toString().replace("-", "")
        val parentId = UUID.randomUUID().toString().replace("-", "").take(16)
        return "00-$traceId-$parentId-01"
    }

    /** 为托管请求补齐 X-Request-Id 与 traceparent，并在非 2xx 响应时仅记录路径、状态码与追踪标识，不泄漏查询串与密钥。 */
    object RequestIdInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val original = chain.request()
            val existingReqId = original.header(HEADER_REQUEST_ID)?.takeIf { it.isNotBlank() }
            val existingTrace = original.header(HEADER_TRACEPARENT)?.takeIf { it.isNotBlank() }
            val reqId = existingReqId ?: newRequestId()
            val request = if (existingReqId == null || existingTrace == null) {
                original.newBuilder().apply {
                    if (existingReqId == null) header(HEADER_REQUEST_ID, reqId)
                    if (existingTrace == null) header(HEADER_TRACEPARENT, newTraceparent())
                }.build()
            } else {
                original
            }
            val response = chain.proceed(request)
            if (!response.isSuccessful) {
                val traceId = response.header(HEADER_REQUEST_ID)?.takeIf { it.isNotBlank() } ?: reqId
                DiagLog.log("NET", "${request.method} ${request.url.encodedPath} http=${response.code} reqId=$traceId")
            }
            return response
        }
    }

    @Volatile
    private var unauthorizedHandler: ((tokenSnapshot: String) -> Unit)? = null

    fun setUnauthorizedHandler(handler: ((String) -> Unit)?) {
        unauthorizedHandler = handler
    }

    /** 托管链路收到 401 时附带当时使用的令牌快照上报，由上层比对是否仍为当前登录态后再清理。 */
    fun notifyUnauthorized(tokenSnapshot: String) {
        val snapshot = tokenSnapshot.trim()
        if (snapshot.isEmpty()) return
        runCatching { unauthorizedHandler?.invoke(snapshot) }
    }

    /** 正式版强制 HTTPS，调试版与本地单测额外放行本机环回与模拟器宿主地址。 */
    fun isSafeEndpointUrl(rawUrl: String, allowLocalCleartext: Boolean = BuildConfig.DEBUG): Boolean {
        val url = rawUrl.trim().toHttpUrlOrNull() ?: return false
        return when (url.scheme) {
            "https" -> true
            "http" -> allowLocalCleartext && url.host.lowercase() in LOCAL_CLEARTEXT_HOSTS
            else -> false
        }
    }

    /** 指数退避加随机抖动重试；协程取消绝不重试，直接向上传播。 */
    suspend fun <T> withRetry(
        maxAttempts: Int = 2,
        initialDelayMs: Long = 250L,
        shouldRetry: (Throwable) -> Boolean = { it is IOException },
        block: suspend (attempt: Int) -> T,
    ): T {
        val attempts = maxAttempts.coerceAtLeast(1)
        var delayMs = initialDelayMs.coerceAtLeast(0L)
        val delayCap = maxOf(MAX_RETRY_DELAY_MS, delayMs)
        var lastError: Throwable? = null
        for (attempt in 1..attempts) {
            try {
                return block(attempt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                if (attempt >= attempts || !shouldRetry(e)) throw e
                if (delayMs > 0L) {
                    val jitterBound = (delayMs / 2L).coerceAtLeast(1L)
                    val jitter = ThreadLocalRandom.current().nextLong(0L, jitterBound)
                    delay(delayMs + jitter)
                    delayMs = (delayMs * 2L).coerceAtMost(delayCap)
                }
            }
        }
        throw lastError ?: IllegalStateException("withRetry exhausted")
    }

    /** 仅记录失败与慢请求的主机名、状态码和分段耗时，彻底避开查询参数与认证头以防凭据落盘。 */
    private class NetEventListener : EventListener() {
        private var callStartNs: Long = 0L
        private var dnsStartNs: Long = 0L
        private var dnsMs: Long = 0L
        private var tlsStartNs: Long = 0L
        private var tlsMs: Long = 0L
        private var statusCode: Int = 0

        override fun callStart(call: Call) {
            callStartNs = System.nanoTime()
        }

        override fun dnsStart(call: Call, domainName: String) {
            dnsStartNs = System.nanoTime()
        }

        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
            dnsMs += elapsedMs(dnsStartNs)
            dnsStartNs = 0L
        }

        override fun secureConnectStart(call: Call) {
            tlsStartNs = System.nanoTime()
        }

        override fun secureConnectEnd(call: Call, handshake: Handshake?) {
            tlsMs += elapsedMs(tlsStartNs)
            tlsStartNs = 0L
        }

        override fun responseHeadersEnd(call: Call, response: Response) {
            statusCode = response.code
        }

        override fun callEnd(call: Call) {
            val totalMs = elapsedMs(callStartNs)
            if (statusCode >= 400 || totalMs >= SLOW_CALL_MS) {
                DiagLog.log(
                    "NET",
                    "${call.request().method} ${call.request().url.host} status=$statusCode total=${totalMs}ms dns=${dnsMs}ms tls=${tlsMs}ms",
                )
            }
        }

        override fun callFailed(call: Call, ioe: IOException) {
            if (call.isCanceled()) return
            val totalMs = elapsedMs(callStartNs)
            DiagLog.log(
                "NET",
                "${call.request().method} ${call.request().url.host} fail=${ioe.javaClass.simpleName} status=$statusCode total=${totalMs}ms dns=${dnsMs}ms tls=${tlsMs}ms",
            )
        }

        private fun elapsedMs(startNs: Long): Long =
            if (startNs <= 0L) 0L else TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(0L)
    }
}

fun Request.Builder.bearer(token: String): Request.Builder =
    header("Authorization", "Bearer ${token.trim()}")

/**
 * 在整个请求头读取与响应体消费期间绑定协程取消钩子：
 * 任意时刻取消都会立刻触发 OkHttp Call.cancel() 断开阻塞读，并在退出前安全关闭 Response。
 */
suspend inline fun <T> Call.useCancellable(crossinline block: suspend (Response) -> T): T {
    val done = AtomicBoolean(false)
    return coroutineScope {
        // 用 Unconfined 协程监听取消，避免 Job.invokeOnCompletion 默认等到阻塞 IO 返回后才触发的死等。
        val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!done.get()) cancel()
            }
        }
        try {
            execute().use { response ->
                coroutineContext.ensureActive()
                block(response)
            }
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            throw e
        } finally {
            done.set(true)
            watcher.cancel()
        }
    }
}

fun BufferedSource.readLineSequence(): Sequence<String> = generateSequence { readUtf8Line() }

/** 逐行读取 SSE 或 NDJSON 流并在每行前检查协程取消状态；回调返回 false 时提前结束读取。 */
suspend inline fun BufferedSource.forEachLineCancellable(onLine: (String) -> Boolean) {
    while (true) {
        coroutineContext.ensureActive()
        val line = readUtf8Line() ?: break
        if (!onLine(line)) break
    }
}

fun parseJsonObject(raw: String): JsonObject? =
    runCatching { VocaNet.json.parseToJsonElement(raw) as? JsonObject }.getOrNull()

fun JsonObject.objField(key: String): JsonObject? = this[key] as? JsonObject

fun JsonObject.arrayField(key: String): JsonArray? = this[key] as? JsonArray

fun JsonObject.primitiveField(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

fun JsonObject.stringField(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

fun JsonObject.nonBlankStringField(key: String): String? =
    stringField(key)?.trim()?.takeIf { it.isNotEmpty() }

fun JsonObject.intField(key: String): Int? =
    (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.trim()?.toIntOrNull() }

fun JsonObject.longField(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

fun JsonObject.doubleField(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

fun JsonObject.boolField(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
