package com.voca.speaker.data.hosted

import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.net.arrayField
import com.voca.speaker.data.net.bearer
import com.voca.speaker.data.net.boolField
import com.voca.speaker.data.net.intField
import com.voca.speaker.data.net.longField
import com.voca.speaker.data.net.objField
import com.voca.speaker.data.net.parseJsonObject
import com.voca.speaker.data.net.stringField
import com.voca.speaker.data.net.useCancellable
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.HostedVoiceCatalog
import com.voca.speaker.domain.VoiceOption
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** 托管客户端与适配器共用 VocaNet 底座连接池与追踪拦截器，避免单轮对话重复建池与握手。 */
internal object HostedHttp {
    val client: OkHttpClient by lazy {
        VocaNet.client(
            connectSec = 10,
            readSec = 45,
            writeSec = 30,
            extraInterceptors = listOf(VocaNet.RequestIdInterceptor),
        )
    }

    const val HEADER_CREDITS = "X-Voca-Credits"
    const val HEADER_TURN_ID = "X-Voca-Turn-Id"

    fun endpoint(baseUrl: String, path: String): HttpUrl? {
        val clean = baseUrl.trim().trimEnd('/')
        if (clean.isBlank()) return null
        val target = "$clean$path"
        if (!VocaNet.isSafeEndpointUrl(target)) return null
        return target.toHttpUrlOrNull()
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

enum class TopupPack(val wire: String) {
    Trial("trial"),
    Standard("standard"),
    Basic("pack_1000"),
    Pro("pack_3000"),
    Max("pack_10000"),
}

data class AccountSnapshot(
    val account: HostedAccount,
    val voices: List<VoiceOption>,
    val topupCanPurchase: Boolean = true,
    val topupTrialEnabled: Boolean = false,
)

data class RedeemReply(
    val creditedCredits: Long,
    val credits: Long,
    val estimatedTurns: Long,
    val estimatedMinutes: Long,
)

data class TopupCheckoutReply(
    val purchaseUrl: String,
    val qrCodeUrl: String? = null,
    val environment: String = "",
    val credits: Long = 0L,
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
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val body = buildJsonObject { put("email", email.trim()) }.toString()
        val request = Request.Builder()
            .url(url)
            .post(body.toRequestBody(VocaNet.JSON_MEDIA_TYPE))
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
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val body = buildJsonObject {
            put("email", email.trim())
            put("code", code.trim())
        }.toString()
        val request = Request.Builder()
            .url(url)
            .post(body.toRequestBody(VocaNet.JSON_MEDIA_TYPE))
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
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .get()
            .build()
        return executeJson(request, authToken = token, retryOnIo = true) { root ->
            val accountObj = root.objField("account") ?: return@executeJson null
            val account = parseAccount(accountObj) ?: return@executeJson null
            val voices = parseVoices(root.arrayField("voices")).ifEmpty { HostedVoiceCatalog.voices }
            val topupObj = root.objField("topup")
            val topupCanPurchase = if (topupObj != null) {
                (topupObj.boolField("enabled") ?: false) && (topupObj.boolField("can_purchase") ?: false)
            } else {
                true
            }
            val topupTrialEnabled = if (topupObj != null) {
                (topupObj.boolField("enabled") ?: false) &&
                    (topupObj.boolField("trial_enabled") ?: false) &&
                    (topupObj.boolField("trial_can_purchase") ?: false)
            } else {
                false
            }
            AccountSnapshot(
                account = account,
                voices = voices,
                topupCanPurchase = topupCanPurchase,
                topupTrialEnabled = topupTrialEnabled,
            )
        }
    }

    suspend fun createTopupCheckout(
        baseUrl: String,
        token: String,
        pack: TopupPack = TopupPack.Standard,
    ): HostedResult<TopupCheckoutReply> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/billing/aichashou/checkout")
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val body = buildJsonObject { put("pack", pack.wire) }.toString()
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .post(body.toRequestBody(VocaNet.JSON_MEDIA_TYPE))
            .build()
        return executeJson(request, authToken = token) { root ->
            val purchaseUrl = root.stringField("purchase_url")?.trim().orEmpty()
            if (!isAllowedCheckoutUrl(purchaseUrl)) return@executeJson null
            TopupCheckoutReply(
                purchaseUrl = purchaseUrl,
                qrCodeUrl = root.stringField("qr_code_url")?.trim()?.takeIf { it.isNotBlank() },
                environment = root.stringField("environment").orEmpty(),
                credits = (root.longField("credits") ?: 0L).coerceAtLeast(0L),
            )
        }
    }

    suspend fun redeemCode(
        baseUrl: String,
        token: String,
        code: String,
        idempotencyKey: String = VocaNet.newIdempotencyKey(),
    ): HostedResult<RedeemReply> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/account/redeem")
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val body = buildJsonObject { put("code", code.trim()) }.toString()
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .header(VocaNet.HEADER_IDEMPOTENCY_KEY, idempotencyKey)
            .post(body.toRequestBody(VocaNet.JSON_MEDIA_TYPE))
            .build()
        return executeJson(request, authToken = token) { root ->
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
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .post(VocaNet.EMPTY_BODY)
            .build()
        return executeJson(request, authToken = token) { Unit }
    }

    suspend fun deleteAccount(baseUrl: String, token: String): HostedResult<Unit> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/account")
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .delete()
            .build()
        return executeJson(request, authToken = token) { Unit }
    }

    private suspend fun <T> executeJson(
        request: Request,
        authToken: String? = null,
        retryOnIo: Boolean = false,
        parse: (JsonObject) -> T?,
    ): HostedResult<T> = withContext(Dispatchers.IO) {
        try {
            val runOnce: suspend () -> HostedResult<T> = {
                client.newCall(request).useCancellable { response ->
                    val raw = response.body.string()
                    if (!response.isSuccessful) {
                        if (response.code == 401 && !authToken.isNullOrBlank()) {
                            VocaNet.notifyUnauthorized(authToken)
                        }
                        val (errCode, errMsg) = parseServerError(raw)
                        DiagLog.log(TAG, "${request.method} ${request.url.encodedPath} ${response.code} ($errCode): ${errMsg ?: raw.take(240)}")
                        return@useCancellable HostedResult.Failed(
                            code = errCode.ifBlank { "http_${response.code}" },
                            notice = classifyAccountFault(response.code, errCode),
                            httpStatus = response.code,
                        )
                    }
                    val root = parseJsonObject(raw)
                    val parsed = root?.let(parse)
                    if (parsed == null) {
                        DiagLog.log(TAG, "${request.method} ${request.url.encodedPath} invalid json: ${raw.take(240)}")
                        return@useCancellable HostedResult.Failed(
                            code = "invalid_response",
                            notice = ProviderFault.HOSTED_INVALID_RESPONSE,
                            httpStatus = response.code,
                        )
                    }
                    HostedResult.Ok(parsed)
                }
            }
            if (retryOnIo) {
                // 仅幂等 GET 查询在瞬态网络抖动时重试一次，变更类接口绝不重放。
                VocaNet.withRetry(
                    maxAttempts = 2,
                    initialDelayMs = 250L,
                    shouldRetry = { it is IOException },
                ) { runOnce() }
            } else {
                runOnce()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            DiagLog.log(TAG, "${request.method} ${request.url.encodedPath} io: ${e.message}")
            HostedResult.Failed("network", ProviderFault.HOSTED_NETWORK_FAILED)
        } catch (e: Exception) {
            DiagLog.log(TAG, "${request.method} ${request.url.encodedPath} err: ${e.message}")
            HostedResult.Failed("internal", ProviderFault.HOSTED_FAILED)
        }
    }

    private companion object {
        const val TAG = "HostedAccountClient"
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
    val root = parseJsonObject(raw) ?: return "" to null
    val err = root.objField("error") ?: return "" to null
    return err.stringField("code").orEmpty() to err.stringField("message")
}

internal fun isAllowedCheckoutUrl(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return false
    val sep = trimmed.indexOf("://")
    if (sep <= 0) return false
    val scheme = trimmed.substring(0, sep).lowercase()
    return scheme == "https" || scheme == "http" || scheme == "alipays"
}

internal fun classifyAccountFault(status: Int, code: String): String = when {
    code == "invalid_email" -> "请输入有效的邮箱地址"
    code == "invalid_input" -> "请输入邮箱与验证码"
    code == "otp_invalid" -> "验证码无效或已过期"
    code == "mailer_unavailable" -> "验证码发送失败，请稍后重试"
    code == "code_not_found" -> "兑换码无效"
    code == "already_claimed" -> "该兑换码已领取"
    code == "code_exhausted" || status == 410 -> "兑换码已失效或已被领完"
    code == "topup_unconfigured" -> "在线充值暂未开启"
    code == "topup_unavailable" -> "充值服务暂时不可用，请稍后重试"
    code == "invalid_pack" -> "充值套餐暂不可用"
    code == "trial_already_used" -> "体验口语仅限首购一次"
    code == "quota_exhausted" || status == 402 -> ProviderFault.Quota
    code == "rate_limited" || status == 429 -> "请求过于频繁，请稍后重试"
    code == "unauthorized" || status == 401 -> ProviderFault.HOSTED_SESSION_EXPIRED
    status == 404 -> ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE
    status == 409 -> "该兑换码已领取"
    status == 400 -> "请检查输入内容"
    else -> ProviderFault.HOSTED_FAILED
}
