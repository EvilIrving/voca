package com.voca.speaker.ui.chat

import com.voca.speaker.BuildConfig
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.hosted.HostedAccountClient
import com.voca.speaker.data.hosted.HostedResult
import com.voca.speaker.data.hosted.TopupPack
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.settings.SettingsStore
import com.voca.speaker.domain.HostedBillingState
import com.voca.speaker.domain.HostedVoiceCatalog
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class TopupSuccessKind(val wire: String) {
    Pack("pack"),
    Subscription("subscription"),
    AutoRenewal("auto_renewal");

    companion object {
        fun of(wire: String?): TopupSuccessKind =
            entries.firstOrNull { it.wire.equals(wire?.trim(), ignoreCase = true) } ?: Pack
    }
}

data class TopupSuccessInfo(
    val addedCredits: Long,
    val totalCredits: Long,
    val kind: TopupSuccessKind = TopupSuccessKind.Pack,
    val detail: String = "",
)

private data class PriorSubSnapshot(
    val subscriptionId: String,
    val planId: String,
    val status: String,
    val cancelAtPeriodEnd: Boolean,
    val pendingPlanId: String,
    val action: String,
) {
    val isLive: Boolean
        get() = status == "ACTIVE" || status == "PAST_DUE"
}

/**
 * 托管账号控制器：承接邮箱验证码登录、发码冷却、额度同步、兑换码充值、音色切换、
 * 本地过期清理与全局 401 登出，将账号状态机从主对话 ViewModel 中剥离。
 */
class HostedAccountController(
    private val scope: CoroutineScope,
    private val settingsStore: SettingsStore,
    private val hostedClient: HostedAccountClient,
    private val showNotice: (String) -> Unit,
    private val onHostedActivated: (() -> Unit)? = null,
    private val isDebug: Boolean = BuildConfig.DEBUG,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val cooldownTickMs: Long = DEFAULT_COOLDOWN_TICK_MS,
) {
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _otpCooldownSec = MutableStateFlow(0)
    val otpCooldownSec: StateFlow<Int> = _otpCooldownSec.asStateFlow()

    private val _pendingTopupUrl = MutableStateFlow<String?>(null)
    val pendingTopupUrl: StateFlow<String?> = _pendingTopupUrl.asStateFlow()

    private val _trialTopupAvailable = MutableStateFlow(true)
    val trialTopupAvailable: StateFlow<Boolean> = _trialTopupAvailable.asStateFlow()

    private val _billingState = MutableStateFlow(HostedBillingState())
    val billingState: StateFlow<HostedBillingState> = _billingState.asStateFlow()

    private val _lastTopupSuccess = MutableStateFlow<TopupSuccessInfo?>(null)
    val lastTopupSuccess: StateFlow<TopupSuccessInfo?> = _lastTopupSuccess.asStateFlow()

    fun consumeTopupSuccess() {
        _lastTopupSuccess.value = null
    }

    private val sessionLock = Any()
    private val cooldownLock = Any()
    private val busyGen = AtomicLong(0L)
    private val refreshGen = AtomicLong(0L)
    private val lastAppliedRefreshGen = AtomicLong(0L)
    private var cooldownJob: Job? = null
    @Volatile
    private var awaitingTopupReturn: Boolean = false
    @Volatile
    private var awaitingSubscriptionReturn: Boolean = false
    @Volatile
    private var awaitingAutoRenewalReturn: Boolean = false
    @Volatile
    private var creditsBeforeTopup: Long = 0L
    @Volatile
    private var priorSubBeforeCheckout: PriorSubSnapshot? = null

    fun sendEmailOtp(email: String) {
        if (_busy.value || _otpCooldownSec.value > 0) return
        val cleanUrl = resolveBaseUrl()
        if (cleanUrl.isBlank()) {
            showNotice(ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
            return
        }
        val cleanEmail = email.trim()
        if (!EMAIL_REGEX.matches(cleanEmail)) {
            showNotice(NOTICE_INVALID_EMAIL)
            return
        }
        synchronized(sessionLock) {
            settingsStore.update { it.copy(hosted = it.hosted.copy(baseUrl = cleanUrl, email = cleanEmail)) }
        }
        launchBusy {
            when (val res = hostedClient.sendEmailOtp(cleanUrl, cleanEmail)) {
                is HostedResult.Ok -> {
                    startOtpCooldown(res.value.cooldownSec.coerceAtLeast(1))
                    val dev = res.value.devCode?.takeIf { it.isNotBlank() }
                    // 仅调试构建展示开发验证码，正式构建禁止在界面暴露服务端返回的开发码。
                    val notice = if (isDebug && dev != null) {
                        "验证码已发送，开发码 $dev"
                    } else {
                        NOTICE_OTP_SENT
                    }
                    showNotice(notice)
                }
                is HostedResult.Failed -> showNotice(res.notice)
            }
        }
    }

    fun verifyEmailOtp(email: String, code: String) {
        if (_busy.value) return
        val cleanUrl = resolveBaseUrl()
        if (cleanUrl.isBlank()) {
            showNotice(ProviderFault.HOSTED_ACCOUNT_UNAVAILABLE)
            return
        }
        val cleanEmail = email.trim()
        val cleanCode = code.trim()
        if (cleanEmail.isBlank() || cleanCode.isBlank()) {
            showNotice(NOTICE_FILL_EMAIL_AND_CODE)
            return
        }
        if (!EMAIL_REGEX.matches(cleanEmail)) {
            showNotice(NOTICE_INVALID_EMAIL)
            return
        }
        launchBusy {
            when (val res = hostedClient.verifyEmailOtp(cleanUrl, cleanEmail, cleanCode)) {
                is HostedResult.Ok -> {
                    val reply = res.value
                    val expiresAtMs = normalizeEpochMs(reply.expiresAt)
                    cancelOtpCooldown()
                    synchronized(sessionLock) {
                        val loginGen = refreshGen.incrementAndGet()
                        lastAppliedRefreshGen.set(loginGen)
                        _billingState.value = HostedBillingState(
                            subscriptionCredits = reply.account.subscriptionCredits,
                            permanentCredits = reply.account.permanentCredits,
                        )
                        settingsStore.update { current ->
                            current.copy(
                                hosted = current.hosted.copy(
                                    enabled = true,
                                    baseUrl = cleanUrl,
                                    sessionToken = reply.token,
                                    email = reply.account.email.ifBlank { cleanEmail },
                                    credits = reply.account.credits,
                                    expiresAt = expiresAtMs,
                                ),
                            )
                        }
                    }
                    onHostedActivated?.invoke()
                    if (reply.isNew) {
                        showNotice("赠送 ${reply.account.credits} Credits")
                    }
                    refreshAccount()
                }
                is HostedResult.Failed -> showNotice(res.notice)
            }
        }
    }

    /** 后台静默同步账号余额与可用充值档位，不在界面提供手动刷新按钮或多余「已同步」提示。 */
    fun refreshAccount() {
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn) return
        if (hosted.isExpired(nowMs())) {
            clearSessionIfTokenMatches(hosted.sessionToken)
            return
        }
        val tokenSnapshot = hosted.sessionToken
        val baseUrl = hosted.normalizedBaseUrl
        val expectedGen = refreshGen.incrementAndGet()
        scope.launch { performRefresh(baseUrl, tokenSnapshot, expectedGen = expectedGen) }
    }

    /** 请求一次性充值链接，拉起对应档位的支付宝收银台，并标记切回前台后自动复查额度。 */
    fun requestTopup(pack: TopupPack = TopupPack.Standard) {
        if (_busy.value) return
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn) {
            showNotice("请先登录账号")
            return
        }
        if (hosted.isExpired(nowMs())) {
            if (clearSessionIfTokenMatches(hosted.sessionToken)) {
                showNotice(ProviderFault.HOSTED_SESSION_EXPIRED)
            }
            return
        }
        val tokenSnapshot = hosted.sessionToken
        val baseUrl = hosted.normalizedBaseUrl
        val previousCredits = hosted.credits
        launchBusy {
            when (val res = hostedClient.createTopupCheckout(baseUrl, tokenSnapshot, pack)) {
                is HostedResult.Ok -> {
                    val reply = res.value
                    synchronized(sessionLock) {
                        if (settingsStore.settings.value.hosted.sessionToken == tokenSnapshot) {
                            settingsStore.update { current ->
                                current.copy(hosted = current.hosted.copy(credits = reply.credits))
                            }
                            creditsBeforeTopup = reply.credits.coerceAtLeast(previousCredits)
                            awaitingTopupReturn = true
                            _pendingTopupUrl.value = reply.purchaseUrl
                        }
                    }
                }
                is HostedResult.Failed -> {
                    if (res.httpStatus == 401) {
                        if (clearSessionIfTokenMatches(tokenSnapshot)) {
                            showNotice(res.notice)
                        }
                    } else {
                        showNotice(res.notice)
                    }
                }
            }
        }
    }

    fun requestSubscriptionCheckout(planId: String) {
        if (_busy.value) return
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn) {
            showNotice("请先登录账号")
            return
        }
        if (hosted.isExpired(nowMs())) {
            if (clearSessionIfTokenMatches(hosted.sessionToken)) {
                showNotice(ProviderFault.HOSTED_SESSION_EXPIRED)
            }
            return
        }
        val tokenSnapshot = hosted.sessionToken
        val baseUrl = hosted.normalizedBaseUrl
        val previousCredits = hosted.credits
        val priorSub = snapshotPriorSubscription("subscribe")
        launchBusy {
            when (val res = hostedClient.createSubscriptionCheckout(baseUrl, tokenSnapshot, planId)) {
                is HostedResult.Ok -> {
                    val reply = res.value
                    synchronized(sessionLock) {
                        if (settingsStore.settings.value.hosted.sessionToken == tokenSnapshot) {
                            creditsBeforeTopup = previousCredits
                            priorSubBeforeCheckout = priorSub
                            awaitingSubscriptionReturn = true
                            _pendingTopupUrl.value = reply.checkoutUrl
                        }
                    }
                }
                is HostedResult.Failed -> handleHostedFailure(tokenSnapshot, res)
            }
        }
    }

    fun modifySubscription(action: String, targetPlanId: String = "") {
        if (_busy.value) return
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn) {
            showNotice("请先登录账号")
            return
        }
        if (hosted.isExpired(nowMs())) {
            if (clearSessionIfTokenMatches(hosted.sessionToken)) {
                showNotice(ProviderFault.HOSTED_SESSION_EXPIRED)
            }
            return
        }
        val tokenSnapshot = hosted.sessionToken
        val baseUrl = hosted.normalizedBaseUrl
        val previousCredits = hosted.credits
        val priorSub = snapshotPriorSubscription(action)
        launchBusy {
            when (val res = hostedClient.modifySubscription(baseUrl, tokenSnapshot, action, targetPlanId)) {
                is HostedResult.Ok -> {
                    val reply = res.value
                    if (reply.immediate || reply.checkoutUrl.isBlank()) {
                        performRefresh(baseUrl, tokenSnapshot, expectedGen = refreshGen.incrementAndGet())
                        val stillSignedIn = synchronized(sessionLock) {
                            settingsStore.settings.value.hosted.sessionToken == tokenSnapshot
                        }
                        if (stillSignedIn) {
                            val notice = when {
                                action == "cancel" && priorSub?.status == "PAST_DUE" -> "订阅已取消"
                                action == "cancel" -> "已预约到期取消"
                                else -> "订阅已更新"
                            }
                            showNotice(notice)
                        }
                    } else {
                        synchronized(sessionLock) {
                            if (settingsStore.settings.value.hosted.sessionToken == tokenSnapshot) {
                                creditsBeforeTopup = previousCredits
                                priorSubBeforeCheckout = priorSub
                                awaitingSubscriptionReturn = true
                                _pendingTopupUrl.value = reply.checkoutUrl
                            }
                        }
                    }
                }
                is HostedResult.Failed -> handleHostedFailure(tokenSnapshot, res)
            }
        }
    }

    fun signAutoRenewal(packId: String, triggerCredits: Long) {
        if (_busy.value) return
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn) {
            showNotice("请先登录账号")
            return
        }
        val tokenSnapshot = hosted.sessionToken
        val baseUrl = hosted.normalizedBaseUrl
        launchBusy {
            when (val res = hostedClient.signAutoRenewal(baseUrl, tokenSnapshot, packId, triggerCredits)) {
                is HostedResult.Ok -> {
                    val reply = res.value
                    if (reply.simulatedActive || reply.signUrl.isBlank()) {
                        performRefresh(baseUrl, tokenSnapshot, expectedGen = refreshGen.incrementAndGet())
                        val stillSignedIn = synchronized(sessionLock) {
                            if (settingsStore.settings.value.hosted.sessionToken == tokenSnapshot) {
                                val total = settingsStore.settings.value.hosted.credits
                                _lastTopupSuccess.value = TopupSuccessInfo(
                                    addedCredits = 0L,
                                    totalCredits = total,
                                    kind = TopupSuccessKind.AutoRenewal,
                                    detail = "≤ ${reply.triggerCredits} 自动续 ¥${reply.priceYuan}",
                                )
                                true
                            } else {
                                false
                            }
                        }
                        if (stillSignedIn) showNotice("自动续购已开启")
                    } else {
                        synchronized(sessionLock) {
                            if (settingsStore.settings.value.hosted.sessionToken == tokenSnapshot) {
                                awaitingAutoRenewalReturn = true
                                _pendingTopupUrl.value = reply.signUrl
                            }
                        }
                    }
                }
                is HostedResult.Failed -> handleHostedFailure(tokenSnapshot, res)
            }
        }
    }

    fun disableAutoRenewal() {
        if (_busy.value) return
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn) return
        val tokenSnapshot = hosted.sessionToken
        val baseUrl = hosted.normalizedBaseUrl
        launchBusy {
            when (val res = hostedClient.disableAutoRenewal(baseUrl, tokenSnapshot)) {
                is HostedResult.Ok -> {
                    performRefresh(baseUrl, tokenSnapshot, expectedGen = refreshGen.incrementAndGet())
                    val stillSignedIn = synchronized(sessionLock) {
                        settingsStore.settings.value.hosted.sessionToken == tokenSnapshot
                    }
                    if (stillSignedIn) showNotice("已关闭自动续购")
                }
                is HostedResult.Failed -> handleHostedFailure(tokenSnapshot, res)
            }
        }
    }

    fun consumePendingTopupUrl(url: String) {
        _pendingTopupUrl.compareAndSet(url, null)
    }

    /** 支付页返回 voca://topup / voca://settings 或切回前台时自动向服务端复查权威余额与订阅终态，不把页面跳转当作到账。 */
    fun onForegroundResume() {
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn || hosted.isExpired(nowMs())) {
            synchronized(sessionLock) {
                awaitingTopupReturn = false
                awaitingSubscriptionReturn = false
                awaitingAutoRenewalReturn = false
                priorSubBeforeCheckout = null
            }
            return
        }
        val expectedGen: Long
        val notifyPackDelta: Boolean
        val syncSub: Boolean
        val checkAutoRenewal: Boolean
        val baseline: Long
        val priorSub: PriorSubSnapshot?
        synchronized(sessionLock) {
            expectedGen = refreshGen.incrementAndGet()
            notifyPackDelta = awaitingTopupReturn
            syncSub = awaitingSubscriptionReturn
            checkAutoRenewal = awaitingAutoRenewalReturn
            baseline = creditsBeforeTopup
            priorSub = priorSubBeforeCheckout
            awaitingTopupReturn = false
            awaitingSubscriptionReturn = false
            awaitingAutoRenewalReturn = false
            priorSubBeforeCheckout = null
        }
        val tokenSnapshot = hosted.sessionToken
        val baseUrl = hosted.normalizedBaseUrl
        scope.launch {
            var syncedSubAdded = 0L
            if (syncSub) {
                when (val syncRes = hostedClient.syncSubscription(baseUrl, tokenSnapshot)) {
                    is HostedResult.Ok -> syncedSubAdded = syncRes.value.addedCredits
                    is HostedResult.Failed -> Unit
                }
            }
            performRefresh(
                baseUrl = baseUrl,
                tokenSnapshot = tokenSnapshot,
                expectedGen = expectedGen,
                topupBaselineCredits = if (notifyPackDelta || syncSub) baseline else null,
                fromSubscriptionReturn = syncSub,
                syncedSubAdded = syncedSubAdded,
                priorSub = priorSub,
                fromAutoRenewalReturn = checkAutoRenewal,
            )
        }
    }

    fun redeemCode(code: String) {
        if (_busy.value) return
        val cleanCode = code.trim()
        if (cleanCode.isBlank()) {
            showNotice("请输入兑换码")
            return
        }
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn) {
            showNotice("请先登录托管账号")
            return
        }
        if (hosted.isExpired(nowMs())) {
            if (clearSessionIfTokenMatches(hosted.sessionToken)) {
                showNotice(ProviderFault.HOSTED_SESSION_EXPIRED)
            }
            return
        }
        val tokenSnapshot = hosted.sessionToken
        val baseUrl = hosted.normalizedBaseUrl
        val idempotencyKey = VocaNet.newIdempotencyKey()
        launchBusy {
            when (val res = hostedClient.redeemCode(baseUrl, tokenSnapshot, cleanCode, idempotencyKey)) {
                is HostedResult.Ok -> {
                    val reply = res.value
                    var applied = false
                    synchronized(sessionLock) {
                        if (settingsStore.settings.value.hosted.sessionToken == tokenSnapshot) {
                            applied = true
                            settingsStore.update { current ->
                                current.copy(hosted = current.hosted.copy(credits = reply.credits))
                            }
                            val currentBilling = _billingState.value
                            _billingState.value = currentBilling.copy(
                                permanentCredits = (reply.credits - currentBilling.subscriptionCredits).coerceAtLeast(0L),
                            )
                            if (reply.creditedCredits > 0L) {
                                _lastTopupSuccess.value = TopupSuccessInfo(reply.creditedCredits, reply.credits)
                            }
                        }
                    }
                    if (applied) {
                        showNotice("已兑换 ${reply.creditedCredits} Credits")
                    }
                }
                is HostedResult.Failed -> {
                    if (res.httpStatus == 401) {
                        if (clearSessionIfTokenMatches(tokenSnapshot)) {
                            showNotice(res.notice)
                        }
                    } else {
                        showNotice(res.notice)
                    }
                }
            }
        }
    }

    fun toggleEnabled(enabled: Boolean) {
        val hosted = settingsStore.settings.value.hosted
        if (enabled && !hosted.signedIn) {
            showNotice("请先登录托管账号")
            return
        }
        if (enabled && hosted.isExpired(nowMs())) {
            if (clearSessionIfTokenMatches(hosted.sessionToken)) {
                showNotice(ProviderFault.HOSTED_SESSION_EXPIRED)
            }
            return
        }
        synchronized(sessionLock) {
            settingsStore.update { it.copy(hosted = it.hosted.copy(enabled = enabled)) }
        }
        if (enabled) onHostedActivated?.invoke()
        showNotice(if (enabled) "已启用托管服务" else "已切回自带密钥")
    }

    fun selectVoice(voice: String) {
        if (!HostedVoiceCatalog.isKnown(voice)) return
        synchronized(sessionLock) {
            settingsStore.update { it.copy(hosted = it.hosted.copy(voice = voice)) }
        }
    }

    fun logout() {
        val hosted = settingsStore.settings.value.hosted
        cancelOtpCooldown()
        synchronized(sessionLock) {
            clearHostedSessionLocked()
        }
        showNotice("已退出托管账号")
        if (hosted.signedIn) {
            scope.launch {
                runCatching { hostedClient.logout(hosted.normalizedBaseUrl, hosted.sessionToken) }
            }
        }
    }

    fun deleteAccount() {
        if (_busy.value) return
        val hosted = settingsStore.settings.value.hosted
        if (!hosted.signedIn) return
        val tokenSnapshot = hosted.sessionToken
        val baseUrl = hosted.normalizedBaseUrl
        launchBusy {
            when (val res = hostedClient.deleteAccount(baseUrl, tokenSnapshot)) {
                is HostedResult.Ok -> {
                    cancelOtpCooldown()
                    clearSessionIfTokenMatches(tokenSnapshot)
                    showNotice("托管账号已删除")
                }
                is HostedResult.Failed -> {
                    if (res.httpStatus == 401) {
                        if (clearSessionIfTokenMatches(tokenSnapshot)) {
                            showNotice(res.notice)
                        }
                    } else {
                        showNotice(res.notice)
                    }
                }
            }
        }
    }

    /**
     * 供 [VocaNet.setUnauthorizedHandler] 注册的线程安全全局 401 回调：
     * 仅当失效快照仍等于当前令牌时清空登录态并提示一次，避免并发请求重复弹提示或误清重登后的新令牌。
     */
    fun handleUnauthorized(tokenSnapshot: String) {
        val snapshot = tokenSnapshot.trim()
        if (snapshot.isEmpty()) return
        if (!clearSessionIfTokenMatches(snapshot)) return
        cancelOtpCooldown()
        scope.launch { showNotice(NOTICE_HOSTED_UNAUTHORIZED) }
    }

    /** 仅在已登录且额度确实变化时写回本地配置，避免流式响应反复写盘或退出后把额度写回来。 */
    fun updateCredits(credits: Long) {
        val normalized = credits.coerceAtLeast(0L)
        synchronized(sessionLock) {
            val current = settingsStore.settings.value.hosted
            if (!current.signedIn || current.credits == normalized) return
            settingsStore.update { it.copy(hosted = it.hosted.copy(credits = normalized)) }
        }
    }

    private fun snapshotPriorSubscription(action: String): PriorSubSnapshot? {
        val current = _billingState.value.subscription ?: return null
        return PriorSubSnapshot(
            subscriptionId = current.subscriptionId,
            planId = current.planId,
            status = current.status,
            cancelAtPeriodEnd = current.cancelAtPeriodEnd,
            pendingPlanId = current.pendingPlanId,
            action = action,
        )
    }

    private suspend fun performRefresh(
        baseUrl: String,
        tokenSnapshot: String,
        expectedGen: Long,
        topupBaselineCredits: Long? = null,
        fromSubscriptionReturn: Boolean = false,
        syncedSubAdded: Long = 0L,
        priorSub: PriorSubSnapshot? = null,
        fromAutoRenewalReturn: Boolean = false,
    ) {
        when (val res = hostedClient.fetchAccount(baseUrl, tokenSnapshot)) {
            is HostedResult.Ok -> {
                val snapshot = res.value
                val account = snapshot.account
                val remoteVoices = snapshot.voices
                var noticeToShow: String? = null
                val accepted = synchronized(sessionLock) {
                    if (settingsStore.settings.value.hosted.sessionToken != tokenSnapshot ||
                        expectedGen < lastAppliedRefreshGen.get()
                    ) {
                        false
                    } else {
                        lastAppliedRefreshGen.set(expectedGen)
                        _trialTopupAvailable.value = snapshot.topupTrialEnabled
                        _billingState.value = snapshot.billing
                        settingsStore.update { current ->
                            val syncedVoice = current.hosted.voice.takeIf { currentVoice ->
                                remoteVoices.any { it.id == currentVoice }
                            } ?: remoteVoices.firstOrNull { HostedVoiceCatalog.isKnown(it.id) }?.id
                                ?: current.hosted.resolvedVoice
                            current.copy(
                                hosted = current.hosted.copy(
                                    email = account.email.ifBlank { current.hosted.email },
                                    credits = account.credits,
                                    voice = syncedVoice,
                                ),
                            )
                        }
                        val added = maxOf(
                            syncedSubAdded,
                            topupBaselineCredits?.let { account.credits - it } ?: 0L,
                        )
                        val sub = snapshot.billing.subscription
                        val ar = snapshot.billing.autoRenewal
                        when {
                            fromSubscriptionReturn -> {
                                when {
                                    added > 0L || (priorSub?.isLive != true && sub != null && sub.isLive) -> {
                                        val granted = if (added > 0L) added else (sub?.periodCredits ?: 0L)
                                        val detail = sub?.planName.orEmpty()
                                        _lastTopupSuccess.value = TopupSuccessInfo(
                                            addedCredits = granted,
                                            totalCredits = account.credits,
                                            kind = TopupSuccessKind.Subscription,
                                            detail = detail,
                                        )
                                        if (granted > 0L) {
                                            noticeToShow = "订阅已生效，到账 $granted Credits"
                                        }
                                    }
                                    sub != null && priorSub != null && priorSub.isLive -> {
                                        when {
                                            sub.pendingPlanId != priorSub.pendingPlanId && sub.pendingPlanId.isNotBlank() -> {
                                                noticeToShow = "已预约下周期切换"
                                            }
                                            priorSub.cancelAtPeriodEnd && !sub.cancelAtPeriodEnd -> {
                                                noticeToShow = "已恢复自动续订"
                                            }
                                        }
                                    }
                                }
                            }
                            fromAutoRenewalReturn && ar != null && ar.isActive -> {
                                _lastTopupSuccess.value = TopupSuccessInfo(
                                    addedCredits = 0L,
                                    totalCredits = account.credits,
                                    kind = TopupSuccessKind.AutoRenewal,
                                    detail = "≤ ${ar.triggerCredits} 自动续 ¥${ar.priceYuan}",
                                )
                                noticeToShow = "自动续购已开启"
                            }
                            added > 0L -> {
                                _lastTopupSuccess.value = TopupSuccessInfo(added, account.credits)
                                noticeToShow = "已到账 $added Credits"
                            }
                        }
                        true
                    }
                }
                if (accepted) {
                    noticeToShow?.let(showNotice)
                }
            }
            is HostedResult.Failed -> {
                if (res.httpStatus == 401) {
                    if (clearSessionIfTokenMatches(tokenSnapshot)) {
                        showNotice(res.notice)
                    }
                }
            }
        }
    }

    private fun handleHostedFailure(tokenSnapshot: String, res: HostedResult.Failed) {
        if (res.httpStatus == 401) {
            if (clearSessionIfTokenMatches(tokenSnapshot)) {
                showNotice(res.notice)
            }
        } else {
            showNotice(res.notice)
        }
    }

    private fun resolveBaseUrl(): String = settingsStore.settings.value.hosted.normalizedBaseUrl
        .ifBlank { BuildConfig.VOCA_HOSTED_URL.trim().trimEnd('/') }

    private fun clearSessionIfTokenMatches(tokenSnapshot: String): Boolean {
        val snapshot = tokenSnapshot.trim()
        if (snapshot.isEmpty()) return false
        return synchronized(sessionLock) {
            val currentToken = settingsStore.settings.value.hosted.sessionToken.trim()
            if (currentToken.isEmpty() || currentToken != snapshot) {
                false
            } else {
                clearHostedSessionLocked()
                true
            }
        }
    }

    private fun clearHostedSessionLocked() {
        val clearedGen = refreshGen.incrementAndGet()
        if (clearedGen > lastAppliedRefreshGen.get()) {
            lastAppliedRefreshGen.set(clearedGen)
        }
        awaitingTopupReturn = false
        awaitingSubscriptionReturn = false
        awaitingAutoRenewalReturn = false
        priorSubBeforeCheckout = null
        creditsBeforeTopup = 0L
        _pendingTopupUrl.value = null
        _lastTopupSuccess.value = null
        _billingState.value = HostedBillingState()
        settingsStore.update { current ->
            current.copy(
                hosted = current.hosted.copy(
                    enabled = false,
                    sessionToken = "",
                    email = "",
                    credits = 0L,
                    expiresAt = null,
                ),
            )
        }
    }

    private fun startOtpCooldown(seconds: Int) {
        val initial = seconds.coerceAtLeast(1)
        val tickMs = cooldownTickMs.coerceAtLeast(1L)
        synchronized(cooldownLock) {
            cooldownJob?.cancel()
            _otpCooldownSec.value = initial
            cooldownJob = scope.launch {
                var remaining = initial
                while (remaining > 0) {
                    delay(tickMs)
                    remaining -= 1
                    _otpCooldownSec.value = remaining
                }
            }
        }
    }

    private fun cancelOtpCooldown() {
        synchronized(cooldownLock) {
            cooldownJob?.cancel()
            cooldownJob = null
            _otpCooldownSec.value = 0
        }
    }

    /** 同步原子占锁，阻断同一帧内连点发出重复请求；用代次编号防止旧任务收尾误清后续任务的忙态。 */
    private inline fun launchBusy(crossinline block: suspend () -> Unit) {
        if (!_busy.compareAndSet(false, true)) return
        val gen = busyGen.incrementAndGet()
        val job = scope.launch {
            try {
                block()
            } finally {
                if (busyGen.get() == gen) _busy.value = false
            }
        }
        job.invokeOnCompletion {
            if (busyGen.get() == gen) _busy.value = false
        }
    }

    companion object {
        private const val DEFAULT_COOLDOWN_TICK_MS = 1_000L
        private const val NOTICE_INVALID_EMAIL = "请输入有效邮箱地址"
        private const val NOTICE_FILL_EMAIL_AND_CODE = "请输入邮箱与验证码"
        private const val NOTICE_OTP_SENT = "验证码已发送，请查收邮件"
        private const val NOTICE_HOSTED_UNAUTHORIZED = "托管登录已失效，请重新登录"
        private val EMAIL_REGEX = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    }
}

private const val EPOCH_MILLIS_THRESHOLD = 100_000_000_000L

/**
 * 托管登录接口的过期时间戳可能为秒级或毫秒级 Unix 时刻，统一归一为毫秒供本地过期判定；
 * 空值、零值或负值视为无过期时间限制。
 */
internal fun normalizeEpochMs(raw: Long?): Long? = when {
    raw == null || raw <= 0L -> null
    raw < EPOCH_MILLIS_THRESHOLD -> raw * 1_000L
    else -> raw
}
