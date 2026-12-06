package com.voca.speaker.data

import android.content.Context
import android.os.Build
import com.voca.speaker.BuildConfig
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.bearer
import com.voca.speaker.data.net.useCancellable
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody

sealed interface FeedbackResult {
    data object Sent : FeedbackResult
    data class Failed(val notice: String) : FeedbackResult
}

/**
 * 托管模式下显式触发的客户端上报通道：崩溃报告、遥测批次、问题反馈与诊断日志直传。
 * 未调用这些方法时不产生任何外联，失败时保留本地文件与事件队列以便下次启动续传。
 */
class ClientReporter(
    private val client: OkHttpClient = defaultClient,
    private val allowLocalCleartext: Boolean = BuildConfig.DEBUG,
) {

    internal fun clientMetaJson(installId: String = Telemetry.installId()): JsonObject = buildJsonObject {
        put("platform", "android")
        put("app_version", BuildConfig.VERSION_NAME)
        put("version_code", BuildConfig.VERSION_CODE)
        put("sdk_int", Build.VERSION.SDK_INT)
        put("device_model", deviceModel())
        put("install_id", installId)
    }

    /** 仅在服务端确认 2xx 后才清理 last_crash.txt，避免弱网丢失现场。 */
    suspend fun uploadPendingCrash(context: Context, baseUrl: String): Boolean = withContext(Dispatchers.IO) {
        val crashText = CrashGuard.readLastCrash(context)?.takeIf { it.isNotBlank() }
            ?: return@withContext false
        val url = endpoint(baseUrl, "/v1/client/crash")
        if (url == null) {
            DiagLog.w(TAG, "crash upload skipped unsafe endpoint")
            return@withContext false
        }
        val payload = buildJsonObject {
            for ((key, value) in clientMetaJson()) {
                put(key, value)
            }
            put("report", crashText)
        }.toString()
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(VocaNet.JSON_MEDIA_TYPE))
            .build()
        try {
            client.newCall(request).useCancellable { response ->
                if (!response.isSuccessful) {
                    DiagLog.w(TAG, "crash upload http failed", mapOf("status" to response.code))
                    return@useCancellable false
                }
                CrashGuard.clearLastCrash(context)
                DiagLog.i(TAG, "crash uploaded")
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            DiagLog.w(TAG, "crash upload io failed", error = e)
            false
        } catch (e: Exception) {
            DiagLog.w(TAG, "crash upload failed", error = e)
            false
        }
    }

    /** 提供给 [Telemetry.flush] 的网络传输器；仅 2xx 返回 true 以触发本地队列裁剪。 */
    fun telemetryTransport(baseUrl: String): TelemetryTransport = TelemetryTransport { installId, events ->
        if (events.isEmpty()) return@TelemetryTransport true
        val url = endpoint(baseUrl, "/v1/client/events")
        if (url == null) {
            DiagLog.w(TAG, "telemetry upload skipped unsafe endpoint")
            return@TelemetryTransport false
        }
        val cleanInstallId = installId.trim().ifEmpty { Telemetry.installId() }
        val payload = buildJsonObject {
            for ((key, value) in clientMetaJson(cleanInstallId)) {
                put(key, value)
            }
            putJsonArray("events") {
                for (event in events) {
                    add(VocaNet.json.encodeToJsonElement(TelemetryEvent.serializer(), event))
                }
            }
        }.toString()
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(VocaNet.JSON_MEDIA_TYPE))
            .build()
        withContext(Dispatchers.IO) {
            try {
                client.newCall(request).useCancellable { response ->
                    if (!response.isSuccessful) {
                        DiagLog.w(
                            TAG,
                            "telemetry upload http failed",
                            mapOf("status" to response.code, "count" to events.size),
                        )
                        return@useCancellable false
                    }
                    true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                DiagLog.w(TAG, "telemetry upload io failed", mapOf("count" to events.size), e)
                false
            } catch (e: Exception) {
                DiagLog.w(TAG, "telemetry upload failed", mapOf("count" to events.size), e)
                false
            }
        }
    }

    /** 使用 multipart 直接流式上传日志文件，避免大日志塞入剪贴板或一次性占满堆内存。 */
    suspend fun submitFeedback(
        baseUrl: String,
        message: String,
        contact: String = "",
        diagLogFile: File? = null,
        fallbackLogText: String? = null,
        sessionToken: String? = null,
    ): FeedbackResult = withContext(Dispatchers.IO) {
        val cleanMessage = message.trim()
        if (cleanMessage.isEmpty()) {
            return@withContext FeedbackResult.Failed(FEEDBACK_EMPTY)
        }
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (cleanBase.isEmpty()) {
            DiagLog.w(TAG, "feedback skipped empty endpoint")
            return@withContext FeedbackResult.Failed(ProviderFault.HOSTED_UNAVAILABLE)
        }
        val url = endpoint(cleanBase, "/v1/client/feedback")
        if (url == null) {
            DiagLog.w(TAG, "feedback skipped unsafe endpoint")
            return@withContext FeedbackResult.Failed(ProviderFault.UNSAFE_ENDPOINT)
        }
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("message", cleanMessage)
            .addFormDataPart("contact", contact.trim())
            .also(::addMetaFormParts)

        val readableLog = diagLogFile?.takeIf { it.isFile && it.canRead() && it.length() > 0L }
        if (readableLog != null) {
            multipart.addFormDataPart(
                LOG_PART_NAME,
                LOG_PART_FILENAME,
                readableLog.asRequestBody(TEXT_PLAIN_MEDIA_TYPE),
            )
        } else {
            val cleanFallback = fallbackLogText?.trim().orEmpty()
            if (cleanFallback.isNotEmpty()) {
                multipart.addFormDataPart(
                    LOG_PART_NAME,
                    LOG_PART_FILENAME,
                    sanitizeMultilineLog(cleanFallback).toRequestBody(TEXT_PLAIN_MEDIA_TYPE),
                )
            }
        }

        val cleanToken = sessionToken?.trim().orEmpty()
        val requestBuilder = Request.Builder()
            .url(url)
            .post(multipart.build())
        if (cleanToken.isNotEmpty()) {
            requestBuilder.bearer(cleanToken)
        }
        try {
            client.newCall(requestBuilder.build()).useCancellable { response ->
                if (!response.isSuccessful) {
                    if (response.code == 401 && cleanToken.isNotEmpty()) {
                        VocaNet.notifyUnauthorized(cleanToken)
                    }
                    DiagLog.w(TAG, "feedback http failed", mapOf("status" to response.code))
                    return@useCancellable FeedbackResult.Failed(classifyFeedbackFailure(response.code, cleanToken.isNotEmpty()))
                }
                DiagLog.i(TAG, "feedback submitted")
                FeedbackResult.Sent
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            DiagLog.w(TAG, "feedback io failed", error = e)
            FeedbackResult.Failed(ProviderFault.NETWORK_FAILED)
        } catch (e: Exception) {
            DiagLog.w(TAG, "feedback failed", error = e)
            FeedbackResult.Failed(FEEDBACK_FAILED)
        }
    }

    /** 独立直传本地诊断日志文件，供支持排障使用而不经过剪贴板。 */
    suspend fun uploadDiagLog(
        baseUrl: String,
        diagLogFile: File,
        reason: String = "manual",
        sessionToken: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!diagLogFile.isFile || !diagLogFile.canRead() || diagLogFile.length() <= 0L) {
            DiagLog.w(TAG, "diag log upload skipped unreadable file")
            return@withContext false
        }
        val url = endpoint(baseUrl, "/v1/client/logs")
        if (url == null) {
            DiagLog.w(TAG, "diag log upload skipped unsafe endpoint")
            return@withContext false
        }
        val cleanReason = reason.trim().ifEmpty { "manual" }
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("reason", cleanReason)
            .also(::addMetaFormParts)
            .addFormDataPart(
                LOG_PART_NAME,
                LOG_PART_FILENAME,
                diagLogFile.asRequestBody(TEXT_PLAIN_MEDIA_TYPE),
            )
            .build()
        val cleanToken = sessionToken?.trim().orEmpty()
        val requestBuilder = Request.Builder()
            .url(url)
            .post(multipart)
        if (cleanToken.isNotEmpty()) {
            requestBuilder.bearer(cleanToken)
        }
        try {
            client.newCall(requestBuilder.build()).useCancellable { response ->
                if (!response.isSuccessful) {
                    if (response.code == 401 && cleanToken.isNotEmpty()) {
                        VocaNet.notifyUnauthorized(cleanToken)
                    }
                    DiagLog.w(
                        TAG,
                        "diag log upload http failed",
                        mapOf("status" to response.code, "reason" to cleanReason),
                    )
                    return@useCancellable false
                }
                DiagLog.i(TAG, "diag log uploaded", mapOf("reason" to cleanReason))
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            DiagLog.w(TAG, "diag log upload io failed", mapOf("reason" to cleanReason), e)
            false
        } catch (e: Exception) {
            DiagLog.w(TAG, "diag log upload failed", mapOf("reason" to cleanReason), e)
            false
        }
    }

    private fun addMetaFormParts(builder: MultipartBody.Builder) {
        builder
            .addFormDataPart("platform", "android")
            .addFormDataPart("app_version", BuildConfig.VERSION_NAME)
            .addFormDataPart("version_code", BuildConfig.VERSION_CODE.toString())
            .addFormDataPart("sdk_int", Build.VERSION.SDK_INT.toString())
            .addFormDataPart("device_model", deviceModel())
            .addFormDataPart("install_id", Telemetry.installId())
    }

    private fun endpoint(baseUrl: String, path: String): HttpUrl? {
        val clean = baseUrl.trim().trimEnd('/')
        if (clean.isEmpty()) return null
        if (!VocaNet.isSafeEndpointUrl(clean, allowLocalCleartext = allowLocalCleartext)) return null
        val target = "$clean$path"
        if (!VocaNet.isSafeEndpointUrl(target, allowLocalCleartext = allowLocalCleartext)) return null
        return target.toHttpUrlOrNull()
    }

    // DiagLog.sanitizeSecrets 会把整段压成单行并截断至单行上限，因此多行回退日志必须逐行脱敏以保留换行与完整上下文。
    private fun sanitizeMultilineLog(raw: String): String =
        raw.lineSequence().joinToString("\n") { line -> DiagLog.sanitizeSecrets(line) }

    private fun classifyFeedbackFailure(status: Int, hasToken: Boolean): String = when {
        status == 401 && hasToken -> ProviderFault.HOSTED_SESSION_EXPIRED
        status == 429 -> ProviderFault.Busy
        else -> FEEDBACK_FAILED
    }

    private fun deviceModel(): String =
        "${Build.MANUFACTURER.orEmpty().trim()} ${Build.MODEL.orEmpty().trim()}".trim()

    companion object {
        private const val TAG = "REPORT"
        private const val LOG_PART_NAME = "diag_log"
        private const val LOG_PART_FILENAME = "diag.log"
        internal const val FEEDBACK_FAILED = "提交失败，请稍后重试"
        internal const val FEEDBACK_EMPTY = "请输入反馈内容"
        private val TEXT_PLAIN_MEDIA_TYPE: MediaType = "text/plain; charset=utf-8".toMediaType()

        internal val defaultClient: OkHttpClient by lazy {
            VocaNet.client(
                connectSec = 10,
                readSec = 20,
                writeSec = 20,
                callSec = 30,
                extraInterceptors = listOf(VocaNet.RequestIdInterceptor),
            )
        }
    }
}
