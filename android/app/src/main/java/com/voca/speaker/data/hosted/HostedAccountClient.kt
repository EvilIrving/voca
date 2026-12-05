package com.voca.speaker.data.hosted

import android.util.Log
import com.voca.speaker.data.speech.useCancellable
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.HostedVoiceCatalog
import com.voca.speaker.domain.VoiceOption
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** 托管客户端与适配器共用同一连接池与调度线程，避免单轮对话重复建池与握手。 */
internal object HostedHttp {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }
    val jsonMedia = "application/json; charset=utf-8".toMediaType()
    val emptyBody = ByteArray(0).toRequestBody(null)
    const val HEADER_CREDITS = "X-Voca-Credits"

    fun endpoint(baseUrl: String, path: String): HttpUrl? {
        val clean = baseUrl.trim().trimEnd('/')
        if (clean.isBlank()) return null
        return "$clean$path".toHttpUrlOrNull()
    }
}

sealed interface HostedResult<out T> {
    data class Ok<T>(val value: T) : HostedResult<T>
    data class Failed(
        val code: String,
        val notice: String,
        val httpStatus: Int = 0,
    ) : HostedResult<Nothing>
}

data class HostedAccount(
    val id: String,
    val email: String,
    val credits: Long,
    val estimatedTurns: Long,
    val estimatedMinutes: Long,
)

data class SendOtpReply(
    val cooldownSec: Int,
    val devCode: String? = null,
)

data class AuthReply(
    val token: String,
    val expiresAt: Long,
    val isNew: Boolean,
    val account: HostedAccount,
)

data class AccountSnapshot(
    val account: HostedAccount,
    val voices: List<VoiceOption>,
)

data class RedeemReply(
    val creditedCredits: Long,
    val credits: Long,
    val estimatedTurns: Long,
    val estimatedMinutes: Long,
)

/**
 * 托管账号与额度客户端：邮箱验证码登录、额度查询、兑换码充值、退出与删号。
 * 原始报文与错误码只进系统日志，界面只拿到归类后的单句提示。
 */
class HostedAccountClient(
    private val client: OkHttpClient = HostedHttp.client,
) {

    suspend fun sendEmailOtp(baseUrl: String, email: String): HostedResult<SendOtpReply> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/auth/email/send")
            ?: return HostedResult.Failed("invalid_url", "托管服务暂不可用，请稍后重试")
        val body = buildJsonObject { put("email", email.trim()) }.toString()
        val request = Request.Builder()
            .url(url)
            .post(body.toRequestBody(HostedHttp.jsonMedia))
            .build()
        return executeJson(request) { root ->
            SendOtpReply(
                cooldownSec = root.intField("cooldown_sec") ?: 60,
                devCode = root.stringField("dev_code")?.takeIf { it.isNotBlank() },
            )
        }
    }

    suspend fun verifyEmailOtp(baseUrl: String, email: String, code: String): HostedResult<AuthReply> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/auth/email/verify")
            ?: return HostedResult.Failed("invalid_url", "托管服务暂不可用，请稍后重试")
        val body = buildJsonObject {
            put("email", email.trim())
            put("code", code.trim())
        }.toString()
        val request = Request.Builder()
            .url(url)
            .post(body.toRequestBody(HostedHttp.jsonMedia))
            .build()
        return executeJson(request) { root ->
            val token = root.stringField("token")?.takeIf { it.isNotBlank() } ?: return@executeJson null
            val accountObj = root.objField("account") ?: return@executeJson null
            val account = parseAccount(accountObj) ?: return@executeJson null
            AuthReply(
                token = token,
                expiresAt = root.longField("expires_at") ?: 0L,
                isNew = root.boolField("is_new") ?: false,
                account = account,
            )
        }
    }

    suspend fun fetchAccount(baseUrl: String, token: String): HostedResult<AccountSnapshot> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/account/me")
            ?: return HostedResult.Failed("invalid_url", "托管服务暂不可用，请稍后重试")
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${token.trim()}")
            .get()
            .build()
        return executeJson(request) { root ->
            val accountObj = root.objField("account") ?: return@executeJson null
            val account = parseAccount(accountObj) ?: return@executeJson null
            val voices = parseVoices(root.arrayField("voices")).ifEmpty { HostedVoiceCatalog.voices }
            AccountSnapshot(account = account, voices = voices)
        }
    }

    suspend fun redeemCode(baseUrl: String, token: String, code: String): HostedResult<RedeemReply> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/account/redeem")
            ?: return HostedResult.Failed("invalid_url", "托管服务暂不可用，请稍后重试")
        val body = buildJsonObject { put("code", code.trim()) }.toString()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${token.trim()}")
            .post(body.toRequestBody(HostedHttp.jsonMedia))
            .build()
        return executeJson(request) { root ->
            val credits = (root.longField("credits") ?: return@executeJson null).coerceAtLeast(0L)
            val creditedCredits = (root.longField("credited_credits") ?: 0L).coerceAtLeast(0L)
            RedeemReply(
                creditedCredits = creditedCredits,
                credits = credits,
                estimatedTurns = (root.longField("estimated_turns")
                    ?: HostedSettings.estimateTurns(credits)).coerceAtLeast(0L),
                estimatedMinutes = (root.longField("estimated_minutes")
                    ?: HostedSettings.estimateMinutes(credits)).coerceAtLeast(0L),
            )
        }
    }

    suspend fun logout(baseUrl: String, token: String): HostedResult<Unit> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/auth/logout")
            ?: return HostedResult.Failed("invalid_url", "托管服务暂不可用，请稍后重试")
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${token.trim()}")
            .post(HostedHttp.emptyBody)
            .build()
        return executeJson(request) { Unit }
    }

    suspend fun deleteAccount(baseUrl: String, token: String): HostedResult<Unit> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/account")
            ?: return HostedResult.Failed("invalid_url", "托管服务暂不可用，请稍后重试")
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${token.trim()}")
            .delete()
            .build()
        return executeJson(request) { Unit }
    }

    private suspend fun <T> executeJson(
        request: Request,
        parse: (JsonObject) -> T?,
    ): HostedResult<T> = withContext(Dispatchers.IO) {
        try {
            client.newCall(request).useCancellable { response ->
                val raw = response.body.string()
                if (!response.isSuccessful) {
                    val (errCode, errMsg) = parseServerError(raw)
                    Log.w(TAG, "${request.method} ${request.url.encodedPath} ${response.code} ($errCode): ${errMsg ?: raw.take(240)}")
                    return@useCancellable HostedResult.Failed(
                        code = errCode.ifBlank { "http_${response.code}" },
                        notice = classifyAccountFault(response.code, errCode),
                        httpStatus = response.code,
                    )
                }
                val root = runCatching { HostedHttp.json.parseToJsonElement(raw).jsonObject }.getOrNull()
                val parsed = root?.let(parse)
                if (parsed == null) {
                    Log.w(TAG, "${request.method} ${request.url.encodedPath} invalid json: ${raw.take(240)}")
                    return@useCancellable HostedResult.Failed(
                        code = "invalid_response",
                        notice = "托管服务返回异常，请稍后重试",
                        httpStatus = response.code,
                    )
                }
                HostedResult.Ok(parsed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "${request.method} ${request.url.encodedPath} io: ${e.message}")
            HostedResult.Failed("network", "托管服务未连通，请检查网络")
        } catch (e: Exception) {
            Log.w(TAG, "${request.method} ${request.url.encodedPath} err: ${e.message}")
            HostedResult.Failed("internal", "托管服务异常，请稍后重试")
        }
    }

    private companion object {
        const val TAG = "HostedAccount"
    }
}

private fun parseAccount(obj: JsonObject): HostedAccount? {
    val credits = (obj.longField("credits") ?: return null).coerceAtLeast(0L)
    return HostedAccount(
        id = obj.stringField("id").orEmpty(),
        email = obj.stringField("email").orEmpty(),
        credits = credits,
        estimatedTurns = (obj.longField("estimated_turns")
            ?: HostedSettings.estimateTurns(credits)).coerceAtLeast(0L),
        estimatedMinutes = (obj.longField("estimated_minutes")
            ?: HostedSettings.estimateMinutes(credits)).coerceAtLeast(0L),
    )
}

private fun parseVoices(array: JsonArray?): List<VoiceOption> = array.orEmpty().mapNotNull { item ->
    val obj = item as? JsonObject ?: return@mapNotNull null
    val id = obj.stringField("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    VoiceOption(
        id = id,
        name = obj.stringField("name")?.takeIf { it.isNotBlank() } ?: id,
        style = obj.stringField("style").orEmpty(),
    )
}

internal fun parseServerError(raw: String): Pair<String, String?> {
    val root = runCatching { HostedHttp.json.parseToJsonElement(raw).jsonObject }.getOrNull()
        ?: return "" to null
    val err = root.objField("error") ?: return "" to null
    return err.stringField("code").orEmpty() to err.stringField("message")
}

internal fun classifyAccountFault(status: Int, code: String): String = when {
    code == "invalid_email" -> "请输入有效的邮箱地址"
    code == "invalid_input" -> "请输入邮箱与验证码"
    code == "otp_invalid" -> "验证码无效或已过期"
    code == "mailer_unavailable" -> "验证码发送失败，请稍后重试"
    code == "code_not_found" -> "兑换码无效"
    code == "already_claimed" -> "该兑换码已领取"
    code == "code_exhausted" || status == 410 -> "兑换码已失效或已被领完"
    code == "quota_exhausted" || status == 402 -> "额度已用完，请充值"
    code == "rate_limited" || status == 429 -> "请求过于频繁，请稍后重试"
    code == "unauthorized" || status == 401 -> "登录状态已失效，请重新登录"
    status == 404 -> "托管服务暂不可用，请稍后重试"
    status == 409 -> "该兑换码已领取"
    status == 400 -> "请检查输入内容"
    else -> "托管服务异常，请稍后重试"
}

internal fun JsonObject.objField(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.arrayField(key: String): JsonArray? = this[key] as? JsonArray
internal fun JsonObject.stringField(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.intField(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.longField(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.boolField(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
