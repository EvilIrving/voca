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
import com.voca.speaker.domain.ActiveAutoRenewal
import com.voca.speaker.domain.ActiveSubscription
import com.voca.speaker.domain.AutoRenewalPackOption
import com.voca.speaker.domain.HostedBillingState
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.HostedVoiceCatalog
import com.voca.speaker.domain.SubscriptionPlanOption
import com.voca.speaker.domain.VoiceOption
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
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
    const val HEADER_AUTO_RENEWED = "X-Voca-Auto-Renewed"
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
    val subscriptionCredits: Long = 0L,
    val permanentCredits: Long = credits,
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
    val billing: HostedBillingState = HostedBillingState(),
)

data class SubscriptionCheckoutReply(
    val subscriptionId: String,
    val planId: String,
    val checkoutUrl: String,
    val jumpSchema: String = "",
    val environment: String = "",
    val immediate: Boolean = false,
)

data class SubscriptionSyncReply(
    val subscription: ActiveSubscription?,
    val addedCredits: Long,
    val credits: Long,
)

data class AutoRenewalSignReply(
    val externalAgreementNo: String,
    val signUrl: String,
    val pageUrl: String = "",
    val packId: String,
    val triggerCredits: Long,
    val grantCredits: Long,
    val priceYuan: String,
    val environment: String = "",
    val status: String = "",
    val simulatedActive: Boolean = false,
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
                billing = parseBillingState(root.objField("billing"), account),
            )
        }
    }

    suspend fun createSubscriptionCheckout(
        baseUrl: String,
        token: String,
        planId: String,
    ): HostedResult<SubscriptionCheckoutReply> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/billing/alipay/subscription/checkout")
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val body = buildJsonObject { put("plan_id", planId.trim()) }.toString()
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .post(body.toRequestBody(VocaNet.JSON_MEDIA_TYPE))
            .build()
        return executeJson(request, authToken = token) { root ->
            val checkoutUrl = root.stringField("checkout_url")?.trim().orEmpty()
            val immediate = root.boolField("immediate") ?: false
            if (!immediate && !isAllowedCheckoutUrl(checkoutUrl)) return@executeJson null
            SubscriptionCheckoutReply(
                subscriptionId = root.stringField("subscription_id").orEmpty(),
                planId = root.stringField("plan_id").orEmpty(),
                checkoutUrl = checkoutUrl,
                jumpSchema = root.stringField("jump_schema").orEmpty(),
                environment = root.stringField("environment").orEmpty(),
                immediate = immediate,
            )
        }
    }

    suspend fun syncSubscription(
        baseUrl: String,
        token: String,
    ): HostedResult<SubscriptionSyncReply> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/billing/alipay/subscription/sync")
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .post(VocaNet.EMPTY_BODY)
            .build()
        return executeJson(request, authToken = token) { root ->
            SubscriptionSyncReply(
                subscription = root.objField("subscription")?.let(::parseActiveSubscription),
                addedCredits = (root.longField("added_credits") ?: 0L).coerceAtLeast(0L),
                credits = (root.longField("credits") ?: 0L).coerceAtLeast(0L),
            )
        }
    }

    suspend fun modifySubscription(
        baseUrl: String,
        token: String,
        action: String,
        targetPlanId: String = "",
    ): HostedResult<SubscriptionCheckoutReply> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/billing/alipay/subscription/modify")
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val body = buildJsonObject {
            put("action", action.trim())
            if (targetPlanId.isNotBlank()) put("target_plan_id", targetPlanId.trim())
        }.toString()
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .post(body.toRequestBody(VocaNet.JSON_MEDIA_TYPE))
            .build()
        return executeJson(request, authToken = token) { root ->
            val checkoutUrl = root.stringField("checkout_url")?.trim().orEmpty()
            val immediate = root.boolField("immediate") ?: false
            if (!immediate && !isAllowedCheckoutUrl(checkoutUrl)) return@executeJson null
            SubscriptionCheckoutReply(
                subscriptionId = root.stringField("subscription_id").orEmpty(),
                planId = root.stringField("plan_id").orEmpty(),
                checkoutUrl = checkoutUrl,
                jumpSchema = root.stringField("jump_schema").orEmpty(),
                environment = root.stringField("environment").orEmpty(),
                immediate = immediate,
            )
        }
    }

    suspend fun signAutoRenewal(
        baseUrl: String,
        token: String,
        packId: String,
        triggerCredits: Long,
    ): HostedResult<AutoRenewalSignReply> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/billing/alipay/auto-renewal/sign")
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val body = buildJsonObject {
            put("pack_id", packId.trim())
            put("trigger_credits", triggerCredits)
        }.toString()
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .post(body.toRequestBody(VocaNet.JSON_MEDIA_TYPE))
            .build()
        return executeJson(request, authToken = token) { root ->
            val signUrl = root.stringField("sign_url")?.trim().orEmpty()
            val simulated = root.boolField("simulated_active") ?: false
            if (!simulated && !isAllowedCheckoutUrl(signUrl)) return@executeJson null
            AutoRenewalSignReply(
                externalAgreementNo = root.stringField("external_agreement_no").orEmpty(),
                signUrl = signUrl,
                pageUrl = root.stringField("page_url").orEmpty(),
                packId = root.stringField("pack_id").orEmpty(),
                triggerCredits = (root.longField("trigger_credits") ?: triggerCredits).coerceAtLeast(0L),
                grantCredits = (root.longField("grant_credits") ?: 0L).coerceAtLeast(0L),
                priceYuan = root.stringField("price_yuan").orEmpty(),
                environment = root.stringField("environment").orEmpty(),
                status = root.stringField("status").orEmpty(),
                simulatedActive = simulated,
            )
        }
    }

    suspend fun disableAutoRenewal(baseUrl: String, token: String): HostedResult<Unit> {
        val url = HostedHttp.endpoint(baseUrl, "/v1/billing/alipay/auto-renewal/disable")
            ?: return HostedResult.Failed("invalid_url", ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
        val request = Request.Builder()
            .url(url)
            .bearer(token)
            .post(VocaNet.EMPTY_BODY)
            .build()
        return executeJson(request, authToken = token) { Unit }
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
    val subCredits = (obj.longField("subscription_credits") ?: 0L).coerceAtLeast(0L)
    val permCredits = (obj.longField("permanent_credits") ?: (credits - subCredits)).coerceAtLeast(0L)
    return HostedAccount(
        id = obj.stringField("id").orEmpty(),
        email = obj.stringField("email").orEmpty(),
        credits = credits,
        estimatedTurns = (obj.longField("estimated_turns")
            ?: HostedSettings.estimateTurns(credits)).coerceAtLeast(0L),
        estimatedMinutes = (obj.longField("estimated_minutes")
            ?: HostedSettings.estimateMinutes(credits)).coerceAtLeast(0L),
        subscriptionCredits = subCredits,
        permanentCredits = permCredits,
    )
}

private fun parseBillingState(obj: JsonObject?, account: HostedAccount): HostedBillingState {
    if (obj == null) {
        return HostedBillingState(
            subscriptionCredits = account.subscriptionCredits,
            permanentCredits = account.permanentCredits,
        )
    }
    val plans = obj.arrayField("subscription_plans").orEmpty().mapNotNull { elem ->
        val p = elem as? JsonObject ?: return@mapNotNull null
        val id = p.stringField("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val credits = (p.longField("credits_per_cycle") ?: 0L).coerceAtLeast(0L)
        SubscriptionPlanOption(
            id = id,
            name = p.stringField("name").orEmpty().ifBlank { id },
            creditsPerCycle = credits,
            unitAmountCents = (p.longField("unit_amount_cents") ?: 0L).coerceAtLeast(0L),
            priceYuan = p.stringField("price_yuan").orEmpty(),
            tag = p.stringField("tag")?.takeIf { it.isNotBlank() },
            estimatedMinutes = (p.longField("estimated_minutes") ?: HostedSettings.estimateMinutes(credits)).coerceAtLeast(0L),
        )
    }.ifEmpty { HostedBillingState.DefaultSubscriptionPlans }

    val arPacks = obj.arrayField("auto_renewal_packs").orEmpty().mapNotNull { elem ->
        val p = elem as? JsonObject ?: return@mapNotNull null
        val id = p.stringField("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val credits = (p.longField("credits") ?: 0L).coerceAtLeast(0L)
        AutoRenewalPackOption(
            id = id,
            name = p.stringField("name").orEmpty().ifBlank { id },
            credits = credits,
            amountCents = (p.longField("amount_cents") ?: 0L).coerceAtLeast(0L),
            priceYuan = p.stringField("price_yuan").orEmpty(),
            tag = p.stringField("tag")?.takeIf { it.isNotBlank() },
            estimatedMinutes = (p.longField("estimated_minutes") ?: HostedSettings.estimateMinutes(credits)).coerceAtLeast(0L),
        )
    }.ifEmpty { HostedBillingState.DefaultAutoRenewalPacks }

    val thresholds = obj.arrayField("auto_renewal_thresholds").orEmpty().mapNotNull { elem ->
        (elem as? JsonPrimitive)?.longOrNull?.takeIf { it > 0L }
    }.ifEmpty { HostedBillingState.DefaultAutoRenewalThresholds }

    return HostedBillingState(
        subscriptionEnabled = obj.boolField("subscription_enabled") ?: false,
        autoRenewalEnabled = obj.boolField("auto_renewal_enabled") ?: false,
        environment = obj.stringField("environment").orEmpty().ifBlank { "off" },
        autoRenewalMode = obj.stringField("auto_renewal_mode").orEmpty().ifBlank { "off" },
        subscriptionCredits = account.subscriptionCredits,
        permanentCredits = account.permanentCredits,
        subscription = obj.objField("subscription")?.let(::parseActiveSubscription),
        subscriptionPlans = plans,
        autoRenewal = obj.objField("auto_renewal")?.let(::parseActiveAutoRenewal),
        autoRenewalPacks = arPacks,
        autoRenewalThresholds = thresholds,
    )
}

private fun parseActiveSubscription(obj: JsonObject): ActiveSubscription? {
    val subId = obj.stringField("subscription_id")?.takeIf { it.isNotBlank() } ?: return null
    return ActiveSubscription(
        subscriptionId = subId,
        planId = obj.stringField("plan_id").orEmpty(),
        planName = obj.stringField("plan_name").orEmpty(),
        priceYuan = obj.stringField("price_yuan").orEmpty(),
        status = obj.stringField("status").orEmpty().uppercase(),
        periodCredits = (obj.longField("period_credits") ?: 0L).coerceAtLeast(0L),
        remainingCredits = (obj.longField("remaining_credits") ?: 0L).coerceAtLeast(0L),
        currentPeriodStartSec = (obj.longField("current_period_start") ?: 0L).coerceAtLeast(0L),
        currentPeriodEndSec = (obj.longField("current_period_end") ?: 0L).coerceAtLeast(0L),
        cancelAtPeriodEnd = obj.boolField("cancel_at_period_end") ?: false,
        pendingPlanId = obj.stringField("pending_plan_id").orEmpty(),
        pendingPlanName = obj.stringField("pending_plan_name").orEmpty(),
    )
}

private fun parseActiveAutoRenewal(obj: JsonObject): ActiveAutoRenewal? {
    val status = obj.stringField("status")?.trim()?.uppercase().orEmpty()
    if (status.isEmpty() || status == "UNSIGNED") return null
    return ActiveAutoRenewal(
        status = status,
        packId = obj.stringField("pack_id").orEmpty(),
        packName = obj.stringField("pack_name").orEmpty(),
        triggerCredits = (obj.longField("trigger_credits") ?: 0L).coerceAtLeast(0L),
        grantCredits = (obj.longField("grant_credits") ?: 0L).coerceAtLeast(0L),
        priceYuan = obj.stringField("price_yuan").orEmpty(),
        alipayLogonId = obj.stringField("alipay_logon_id").orEmpty(),
        preNoticeReady = obj.boolField("pre_notice_ready") ?: false,
        lastChargedAtSec = (obj.longField("last_charged_at") ?: 0L).coerceAtLeast(0L),
        totalCharges = (obj.intField("total_charges") ?: 0).coerceAtLeast(0),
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
    code == "subscription_unconfigured" -> "连续订阅通道暂未开启"
    code == "subscription_unavailable" || code == "subscription_sync_failed" || code == "subscription_modify_failed" -> "订阅服务暂时不可用，请稍后重试"
    code == "invalid_plan" || code == "invalid_transition" -> "当前方案不支持该操作"
    code == "no_active_subscription" -> "当前没有生效中的订阅"
    code == "auto_renewal_unconfigured" -> "低余额自动续购暂未开启"
    code == "auto_renewal_unavailable" || code == "auto_renewal_disable_failed" -> "自动续购服务暂时不可用，请稍后重试"
    code == "invalid_auto_renewal" -> "请选择有效的续购档位与水位"
    code == "trial_already_used" -> "体验口语仅限首购一次"
    code == "quota_exhausted" || status == 402 -> ProviderFault.Quota
    code == "rate_limited" || status == 429 -> "请求过于频繁，请稍后重试"
    code == "unauthorized" || status == 401 -> ProviderFault.HOSTED_SESSION_EXPIRED
    status == 404 -> ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE
    status == 409 -> "该兑换码已领取"
    status == 400 -> "请检查输入内容"
    else -> ProviderFault.HOSTED_FAILED
}
