package com.voca.speaker.ui.chat

import android.content.Context
import android.content.SharedPreferences
import com.voca.speaker.data.ProviderFault
import com.voca.speaker.data.hosted.HostedAccountClient
import com.voca.speaker.data.hosted.HostedHttp
import com.voca.speaker.data.hosted.HostedSpeechSynthesizer
import com.voca.speaker.data.hosted.TopupPack
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.settings.SettingsStore
import com.voca.speaker.data.speech.TtsResult
import com.voca.speaker.domain.ActiveSubscription
import com.voca.speaker.domain.HostedBillingState
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.ui.profile.SubscriptionCta
import com.voca.speaker.ui.profile.resolveSubscriptionCta
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class HostedAccountControllerTest {

    private lateinit var prefs: SharedPreferences
    private lateinit var settingsStore: SettingsStore
    private lateinit var scope: CoroutineScope
    private lateinit var notices: CopyOnWriteArrayList<String>

    @Before
    fun setUp() {
        VocaNet.setUnauthorizedHandler(null)
        prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("hosted_controller_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        settingsStore = SettingsStore(prefs)
        settingsStore.update {
            it.copy(hosted = HostedSettings(baseUrl = TEST_BASE_URL))
        }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        notices = CopyOnWriteArrayList()
    }

    @After
    fun tearDown() {
        VocaNet.setUnauthorizedHandler(null)
        scope.cancel()
        prefs.edit().clear().commit()
    }

    @Test
    fun `normalizeEpochMs 正确归一化秒级与毫秒级时间戳并忽略非正值`() {
        assertNull(normalizeEpochMs(null))
        assertNull(normalizeEpochMs(0L))
        assertNull(normalizeEpochMs(-42L))
        assertEquals(1_893_456_000_000L, normalizeEpochMs(1_893_456_000L))
        assertEquals(99_999_999_999_000L, normalizeEpochMs(99_999_999_999L))
        assertEquals(100_000_000_000L, normalizeEpochMs(100_000_000_000L))
        assertEquals(1_893_456_000_000L, normalizeEpochMs(1_893_456_000_000L))
    }

    @Test
    fun `sendEmailOtp 拦截空值与非法邮箱且不发出网络请求`() = runBlocking {
        val calls = AtomicInteger(0)
        val controller = newController(
            client = fakeClient { req ->
                calls.incrementAndGet()
                jsonResponse(req, 200, """{"ok":true,"cooldown_sec":60}""")
            },
        )

        listOf("", "   ", "plain", "user@", "@example.com", "user@localhost", "a b@example.com", "a@@b.com")
            .forEach { bad ->
                controller.sendEmailOtp(bad)
            }

        assertEquals(0, calls.get())
        assertEquals(0, controller.otpCooldownSec.value)
        assertEquals(8, notices.size)
        assertTrue(notices.all { it == "请输入有效邮箱地址" })
    }

    @Test
    fun `sendEmailOtp 仅在调试构建展示 devCode，正式构建一律隐藏`() = runBlocking {
        val devResponseClient = fakeClient { req ->
            jsonResponse(req, 200, """{"ok":true,"cooldown_sec":1,"dev_code":"654321"}""")
        }

        val debugController = newController(
            client = devResponseClient,
            isDebug = true,
            cooldownTickMs = 15L,
        )
        debugController.sendEmailOtp("user@example.com")
        awaitUntil { !debugController.busy.value }
        assertEquals(listOf("验证码已发送，开发码 654321"), notices.toList())

        notices.clear()
        val releaseController = newController(
            client = devResponseClient,
            isDebug = false,
            cooldownTickMs = 15L,
        )
        releaseController.sendEmailOtp("user@example.com")
        awaitUntil { !releaseController.busy.value }
        assertEquals(listOf("验证码已发送，请查收邮件"), notices.toList())
        assertFalse(notices.single().contains("654321"))

        notices.clear()
        val noDevCodeClient = fakeClient { req ->
            jsonResponse(req, 200, """{"ok":true,"cooldown_sec":1}""")
        }
        val debugNoCodeController = newController(
            client = noDevCodeClient,
            isDebug = true,
            cooldownTickMs = 15L,
        )
        debugNoCodeController.sendEmailOtp("user@example.com")
        awaitUntil { !debugNoCodeController.busy.value }
        assertEquals(listOf("验证码已发送，请查收邮件"), notices.toList())
    }

    @Test
    fun `sendEmailOtp 启动冷却倒计时并阻止冷却期内重复发送`() = runBlocking {
        val calls = AtomicInteger(0)
        val controller = newController(
            client = fakeClient { req ->
                calls.incrementAndGet()
                jsonResponse(req, 200, """{"ok":true,"cooldown_sec":3}""")
            },
            cooldownTickMs = 80L,
        )

        controller.sendEmailOtp("u@example.com")
        awaitUntil { !controller.busy.value }
        assertEquals(1, calls.get())
        assertTrue("发码成功后应进入冷却", controller.otpCooldownSec.value in 1..3)

        // 冷却未结束前再次点击发码必须被拦下，不能重复打后端。
        controller.sendEmailOtp("u@example.com")
        assertEquals(1, calls.get())

        awaitUntil { controller.otpCooldownSec.value == 0 }
        controller.sendEmailOtp("u@example.com")
        awaitUntil { !controller.busy.value }
        assertEquals(2, calls.get())
    }

    @Test
    fun `verifyEmailOtp 归一化并持久化 expiresAt、清零冷却并触发激活回调`() = runBlocking {
        val activated = AtomicInteger(0)
        val controller = newController(
            client = fakeClient { req ->
                when (req.url.encodedPath) {
                    "/v1/auth/email/send" -> jsonResponse(req, 200, """{"ok":true,"cooldown_sec":60}""")
                    "/v1/auth/email/verify" -> jsonResponse(
                        req,
                        200,
                        """{"token":"voca_tok_live","expires_at":1893456000,"is_new":true,"account":{"id":"u1","email":"u@example.com","credits":200}}""",
                    )
                    "/v1/account/me" -> jsonResponse(
                        req,
                        200,
                        """{"account":{"id":"u1","email":"u@example.com","credits":200},"topup":{"enabled":true,"can_purchase":true,"trial_enabled":true,"trial_can_purchase":true}}""",
                    )
                    else -> jsonResponse(req, 404, """{"error":{"code":"not_found"}}""")
                }
            },
            onHostedActivated = { activated.incrementAndGet() },
            cooldownTickMs = 5_000L,
        )

        controller.sendEmailOtp("u@example.com")
        awaitUntil { !controller.busy.value }
        assertEquals(60, controller.otpCooldownSec.value)

        controller.verifyEmailOtp("u@example.com", "654321")
        awaitUntil { !controller.busy.value }

        val hosted = settingsStore.settings.value.hosted
        assertTrue(hosted.enabled)
        assertTrue(hosted.signedIn)
        assertEquals("voca_tok_live", hosted.sessionToken)
        assertEquals("u@example.com", hosted.email)
        assertEquals(200L, hosted.credits)
        assertEquals(1_893_456_000_000L, hosted.expiresAt)
        assertEquals(0, controller.otpCooldownSec.value)
        assertEquals(1, activated.get())
        assertEquals("赠送 200 Credits", notices.last())

        // 重建 SettingsStore 验证 expiresAt 已真实落盘。
        val reloaded = SettingsStore(prefs).settings.value.hosted
        assertEquals(1_893_456_000_000L, reloaded.expiresAt)
    }

    @Test
    fun `refreshAccount 命中本地过期时立刻清空会话且不发网络请求`() = runBlocking {
        var now = 2_000_000L
        val calls = AtomicInteger(0)
        val controller = newController(
            client = fakeClient { req ->
                calls.incrementAndGet()
                jsonResponse(req, 200, """{"account":{"id":"u1","email":"u@example.com","credits":500}}""")
            },
            nowMs = { now },
        )

        seedSignedIn(token = "tok-expired", expiresAt = 2_000_000L)
        controller.refreshAccount()

        assertEquals(0, calls.get())
        assertFalse(settingsStore.settings.value.hosted.signedIn)
        assertFalse(settingsStore.settings.value.hosted.enabled)
        assertNull(settingsStore.settings.value.hosted.expiresAt)
        assertTrue(notices.isEmpty())

        seedSignedIn(token = "tok-expired-2", expiresAt = 1_500_000L)
        now = 2_500_000L
        controller.refreshAccount()

        assertEquals(0, calls.get())
        assertFalse(settingsStore.settings.value.hosted.signedIn)
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `refreshAccount 未过期时同步邮箱额度音色并在 401 时清理会话`() = runBlocking {
        var return401 = false
        val controller = newController(
            client = fakeClient { req ->
                if (return401) {
                    jsonResponse(req, 401, """{"error":{"code":"unauthorized"}}""")
                } else {
                    jsonResponse(
                        req,
                        200,
                        """{"account":{"id":"u1","email":"fresh@example.com","credits":640},"voices":[{"id":"multi_male_tim_v3_uranus_bigtts","name":"Tim","style":"口语"}],"topup":{"enabled":true,"can_purchase":true,"trial_enabled":true,"trial_can_purchase":true}}""",
                    )
                }
            },
            nowMs = { 1_000_000L },
        )

        seedSignedIn(token = "tok-ok", voice = "unknown_legacy_voice", expiresAt = 5_000_000L)
        controller.refreshAccount()
        awaitUntil { settingsStore.settings.value.hosted.credits == 640L }

        val synced = settingsStore.settings.value.hosted
        assertEquals("fresh@example.com", synced.email)
        assertEquals(640L, synced.credits)
        assertEquals("multi_male_tim_v3_uranus_bigtts", synced.voice)
        assertTrue(controller.trialTopupAvailable.value)
        assertTrue("后台自动同步不应弹手动刷新提示", notices.isEmpty())

        notices.clear()
        return401 = true
        controller.refreshAccount()
        awaitUntil { !settingsStore.settings.value.hosted.signedIn && notices.isNotEmpty() }

        assertFalse(settingsStore.settings.value.hosted.enabled)
        assertEquals(listOf(ProviderFault.HOSTED_SESSION_EXPIRED), notices.toList())
    }

    @Test
    fun `redeemCode 携带幂等键更新额度并拦截空码与未登录状态`() = runBlocking {
        val capturedIdempotency = AtomicReference<String?>(null)
        val calls = AtomicInteger(0)
        val controller = newController(
            client = fakeClient { req ->
                calls.incrementAndGet()
                capturedIdempotency.set(req.header(VocaNet.HEADER_IDEMPOTENCY_KEY))
                jsonResponse(req, 200, """{"credited_credits":500,"credits":700}""")
            },
        )

        controller.redeemCode("   ")
        assertEquals(listOf("请输入兑换码"), notices.toList())

        notices.clear()
        controller.redeemCode("VOCA-500")
        assertEquals(listOf("请先登录托管账号"), notices.toList())
        assertEquals(0, calls.get())

        notices.clear()
        seedSignedIn(token = "tok-redeem", credits = 200L)
        controller.redeemCode("VOCA-500")
        awaitUntil { !controller.busy.value }

        assertEquals(1, calls.get())
        assertNotNull(capturedIdempotency.get())
        assertTrue(capturedIdempotency.get()!!.isNotBlank())
        assertEquals(700L, settingsStore.settings.value.hosted.credits)
        assertEquals(listOf("已兑换 500 Credits"), notices.toList())
    }

    @Test
    fun `handleUnauthorized 线程安全且并发 401 仅清空匹配令牌并提示一次`() = runBlocking {
        val controller = newController(
            client = fakeClient { req -> jsonResponse(req, 200, """{}""") },
        )
        VocaNet.setUnauthorizedHandler(controller::handleUnauthorized)
        seedSignedIn(token = "tok-current", credits = 300L, expiresAt = 9_999_999_999_000L)

        // 不匹配的旧令牌与空令牌不能误清当前已登录会话。
        VocaNet.notifyUnauthorized("tok-old")
        VocaNet.notifyUnauthorized("   ")
        delay(30L)
        assertTrue(settingsStore.settings.value.hosted.signedIn)
        assertTrue(notices.isEmpty())

        val threadCount = 8
        val ready = CountDownLatch(threadCount)
        val go = CountDownLatch(1)
        val done = CountDownLatch(threadCount)
        repeat(threadCount) {
            thread {
                ready.countDown()
                go.await(2, TimeUnit.SECONDS)
                VocaNet.notifyUnauthorized("tok-current")
                done.countDown()
            }
        }
        assertTrue(ready.await(2, TimeUnit.SECONDS))
        go.countDown()
        assertTrue(done.await(3, TimeUnit.SECONDS))

        awaitUntil { notices.isNotEmpty() }
        // 留一个调度片确认并发线程没有产生第二条重复提示。
        delay(40L)

        val cleared = settingsStore.settings.value.hosted
        assertFalse(cleared.signedIn)
        assertFalse(cleared.enabled)
        assertEquals("", cleared.sessionToken)
        assertEquals(0L, cleared.credits)
        assertNull(cleared.expiresAt)
        assertEquals(listOf("托管登录已失效，请重新登录"), notices.toList())
    }

    @Test
    fun `updateCredits 仅在已登录且额度变化时更新存储并钳制负值`() {
        var editCalls = 0
        val countingPrefs = object : SharedPreferences by prefs {
            override fun edit(): SharedPreferences.Editor {
                editCalls += 1
                return prefs.edit()
            }
        }
        val trackedStore = SettingsStore(countingPrefs)
        trackedStore.update { it.copy(hosted = HostedSettings(baseUrl = TEST_BASE_URL)) }
        val controller = HostedAccountController(
            scope = scope,
            settingsStore = trackedStore,
            hostedClient = fakeClient { req -> jsonResponse(req, 200, """{}""") },
            showNotice = { notices.add(it) },
        )

        // 未登录时忽略任何迟到的额度回写，不触发写盘。
        editCalls = 0
        controller.updateCredits(120L)
        assertEquals(0L, trackedStore.settings.value.hosted.credits)
        assertEquals(0, editCalls)

        trackedStore.update {
            it.copy(
                hosted = HostedSettings(
                    enabled = true,
                    baseUrl = TEST_BASE_URL,
                    sessionToken = "tok-credits",
                    email = "user@example.com",
                    credits = 100L,
                ),
            )
        }
        editCalls = 0

        controller.updateCredits(100L)
        assertEquals("相同额度不重复写盘", 0, editCalls)

        controller.updateCredits(250L)
        assertEquals(250L, trackedStore.settings.value.hosted.credits)
        assertEquals(1, editCalls)

        controller.updateCredits(-50L)
        assertEquals(0L, trackedStore.settings.value.hosted.credits)
        assertEquals(2, editCalls)
    }

    @Test
    fun `toggleEnabled、selectVoice、logout 与 deleteAccount 按预期流转`() = runBlocking {
        val logoutCalls = AtomicInteger(0)
        val deleteCalls = AtomicInteger(0)
        val activated = AtomicInteger(0)
        val controller = newController(
            client = fakeClient { req ->
                when ("${req.method} ${req.url.encodedPath}") {
                    "POST /v1/auth/logout" -> {
                        logoutCalls.incrementAndGet()
                        jsonResponse(req, 200, """{"ok":true}""")
                    }
                    "DELETE /v1/account" -> {
                        deleteCalls.incrementAndGet()
                        jsonResponse(req, 200, """{"deleted":true}""")
                    }
                    else -> jsonResponse(req, 404, """{}""")
                }
            },
            onHostedActivated = { activated.incrementAndGet() },
        )

        controller.toggleEnabled(true)
        assertEquals(listOf("请先登录托管账号"), notices.toList())

        seedSignedIn(token = "tok-ops", enabled = true)
        controller.selectVoice("non_existent_voice")
        assertEquals("multi_female_lisa_v3_uranus_bigtts", settingsStore.settings.value.hosted.voice)
        controller.selectVoice("multi_male_tim_v3_uranus_bigtts")
        assertEquals("multi_male_tim_v3_uranus_bigtts", settingsStore.settings.value.hosted.voice)

        notices.clear()
        controller.toggleEnabled(false)
        assertFalse(settingsStore.settings.value.hosted.enabled)
        assertEquals(listOf("已切回自带密钥"), notices.toList())

        notices.clear()
        controller.toggleEnabled(true)
        assertTrue(settingsStore.settings.value.hosted.enabled)
        assertEquals(1, activated.get())
        assertEquals(listOf("已启用托管服务"), notices.toList())

        notices.clear()
        controller.logout()
        assertFalse(settingsStore.settings.value.hosted.signedIn)
        assertEquals(listOf("已退出托管账号"), notices.toList())
        awaitUntil { logoutCalls.get() == 1 }

        notices.clear()
        seedSignedIn(token = "tok-delete", enabled = true)
        controller.deleteAccount()
        awaitUntil { !controller.busy.value }
        assertEquals(1, deleteCalls.get())
        assertFalse(settingsStore.settings.value.hosted.signedIn)
        assertEquals(listOf("托管账号已删除"), notices.toList())
    }

    @Test
    fun requestTopupEmitsAlipayOrHttpsUrlAndResumeRefreshesDelta() = runBlocking {
        var remoteCredits = 200L
        val checkoutBodies = CopyOnWriteArrayList<String>()
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/v1/billing/aichashou/checkout" -> {
                    val buf = okio.Buffer()
                    req.body?.writeTo(buf)
                    checkoutBodies.add(buf.readUtf8())
                    jsonResponse(
                        req,
                        200,
                        """{"purchase_url":"alipays://platformapi/startapp?saId=10000007","environment":"sandbox","credits":$remoteCredits}""",
                    )
                }
                "/v1/account/me" -> jsonResponse(
                    req,
                    200,
                    """{"account":{"id":"usr_1","email":"user@example.com","credits":$remoteCredits},"voices":[],"topup":{"enabled":true,"can_purchase":true,"trial_enabled":true,"trial_can_purchase":true}}""",
                )
                else -> jsonResponse(req, 404, """{"error":{"code":"not_found"}}""")
            }
        }
        seedSignedIn(token = "tok-topup", credits = 200L, enabled = true)
        val controller = newController(client)

        controller.requestTopup(TopupPack.Trial)
        awaitUntil { controller.pendingTopupUrl.value != null && !controller.busy.value }
        val url = controller.pendingTopupUrl.value
        assertEquals("alipays://platformapi/startapp?saId=10000007", url)
        assertTrue(checkoutBodies.last().contains("\"trial\""))
        controller.consumePendingTopupUrl(url!!)
        assertEquals(null, controller.pendingTopupUrl.value)

        // Simulate completed 0.90 RMB trial payment on 爱猹收 and return to foreground.
        remoteCredits = 350L
        controller.onForegroundResume()
        awaitUntil { settingsStore.settings.value.hosted.credits == 350L }
        assertEquals(listOf("已到账 150 Credits"), notices.toList())
    }

    @Test
    fun requestTopupRejectsUnsafeSchemeAndShowsFault() = runBlocking {
        val client = fakeClient { req ->
            jsonResponse(req, 200, """{"purchase_url":"javascript:alert(1)","credits":80}""")
        }
        seedSignedIn(token = "tok-bad-url", credits = 80L, enabled = true)
        val controller = newController(client)

        controller.requestTopup()
        awaitUntil { !controller.busy.value && notices.isNotEmpty() }
        assertEquals(null, controller.pendingTopupUrl.value)
        assertEquals(listOf(ProviderFault.HOSTED_INVALID_RESPONSE), notices.toList())
    }

    @Test
    fun `周期订阅下单与前台回跳主动同步订阅并触发庆贺页`() = runBlocking {
        var syncCalled = false
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/v1/billing/alipay/subscription/checkout" -> jsonResponse(
                    req,
                    200,
                    """{"subscription_id":"sub_1","plan_id":"sub_lite","checkout_url":"alipays://platformapi/startapp?appId=20000067","environment":"sandbox"}""",
                )
                "/v1/billing/alipay/subscription/sync" -> {
                    syncCalled = true
                    jsonResponse(
                        req,
                        200,
                        """{"added_credits":1200,"credits":1400,"subscription":{"subscription_id":"sub_1","plan_id":"sub_lite","plan_name":"轻练月卡","price_yuan":"9.90","status":"ACTIVE","period_credits":1200,"remaining_credits":1200,"current_period_start":1765200000,"current_period_end":1767878400,"cancel_at_period_end":false}}""",
                    )
                }
                "/v1/account/me" -> jsonResponse(
                    req,
                    200,
                    """{
                        "account":{"id":"u1","email":"user@example.com","credits":1400,"subscription_credits":1200,"permanent_credits":200,"estimated_turns":140,"estimated_minutes":126},
                        "voices":[],
                        "billing":{
                            "subscription_enabled":true,
                            "auto_renewal_enabled":true,
                            "environment":"sandbox",
                            "auto_renewal_mode":"sandbox_sim",
                            "subscription":{"subscription_id":"sub_1","plan_id":"sub_lite","plan_name":"轻练月卡","price_yuan":"9.90","status":"ACTIVE","period_credits":1200,"remaining_credits":1200,"current_period_start":1765200000,"current_period_end":1767878400,"cancel_at_period_end":false}
                        }
                    }""",
                )
                else -> jsonResponse(req, 404, """{}""")
            }
        }
        seedSignedIn(token = "tok-sub", credits = 200L, enabled = true)
        val controller = newController(client)

        controller.requestSubscriptionCheckout("sub_lite")
        awaitUntil { !controller.busy.value && controller.pendingTopupUrl.value != null }
        assertEquals("alipays://platformapi/startapp?appId=20000067", controller.pendingTopupUrl.value)

        controller.onForegroundResume()
        awaitUntil { syncCalled && controller.lastTopupSuccess.value != null }

        val success = controller.lastTopupSuccess.value!!
        assertEquals(TopupSuccessKind.Subscription, success.kind)
        assertEquals(1200L, success.addedCredits)
        assertEquals(1400L, success.totalCredits)
        assertEquals("轻练月卡", success.detail)
        assertEquals(1200L, controller.billingState.value.subscriptionCredits)
        assertEquals(200L, controller.billingState.value.permanentCredits)
        assertEquals("ACTIVE", controller.billingState.value.subscription?.status)
    }

    @Test
    fun `低余额自动续购签约与关闭同步状态`() = runBlocking {
        var arActive = false
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/v1/billing/alipay/auto-renewal/sign" -> {
                    arActive = true
                    jsonResponse(
                        req,
                        200,
                        """{"external_agreement_no":"voca_ar_1","pack_id":"ar_10000","trigger_credits":500,"grant_credits":10000,"price_yuan":"85.00","environment":"sandbox_sim","status":"NORMAL","simulated_active":true}""",
                    )
                }
                "/v1/billing/alipay/auto-renewal/disable" -> {
                    arActive = false
                    jsonResponse(req, 200, """{"ok":true}""")
                }
                "/v1/account/me" -> {
                    val arJson = if (arActive) {
                        """{"status":"NORMAL","pack_id":"ar_10000","pack_name":"畅学自动续","trigger_credits":500,"grant_credits":10000,"price_yuan":"85.00","total_charges":0}"""
                    } else {
                        "null"
                    }
                    jsonResponse(
                        req,
                        200,
                        """{
                            "account":{"id":"u1","email":"user@example.com","credits":200,"subscription_credits":0,"permanent_credits":200},
                            "voices":[],
                            "billing":{"subscription_enabled":false,"auto_renewal_enabled":true,"environment":"sandbox_sim","auto_renewal_mode":"sandbox_sim","auto_renewal":$arJson}
                        }""",
                    )
                }
                else -> jsonResponse(req, 404, """{}""")
            }
        }
        seedSignedIn(token = "tok-ar", credits = 200L, enabled = true)
        val controller = newController(client)

        controller.signAutoRenewal("ar_10000", 500L)
        awaitUntil { !controller.busy.value && controller.billingState.value.autoRenewal?.isActive == true }
        val success = controller.lastTopupSuccess.value!!
        assertEquals(TopupSuccessKind.AutoRenewal, success.kind)
        assertEquals("≤ 500 自动续 ¥85.00", success.detail)

        controller.disableAutoRenewal()
        awaitUntil { !controller.busy.value && controller.billingState.value.autoRenewal == null }
    }

    @Test
    fun `取消订阅变更且到账为零时不触发虚假庆贺，预约降级与恢复续订仅弹状态提示`() = runBlocking {
        var pendingPlanId = ""
        var pendingPlanName = ""
        var cancelAtPeriodEnd = false
        var syncAdded = 0L
        var credits = 1400L
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/v1/billing/alipay/subscription/modify" -> jsonResponse(
                    req,
                    200,
                    """{"subscription_id":"sub_1","plan_id":"sub_lite","checkout_url":"alipays://platformapi/startapp?appId=20000067","environment":"sandbox","immediate":false}""",
                )
                "/v1/billing/alipay/subscription/sync" -> jsonResponse(
                    req,
                    200,
                    """{"added_credits":$syncAdded,"credits":$credits,"subscription":{"subscription_id":"sub_1","plan_id":"sub_lite","plan_name":"轻练月卡","price_yuan":"9.90","status":"ACTIVE","period_credits":1200,"remaining_credits":1200,"current_period_start":1765200000,"current_period_end":1767878400,"cancel_at_period_end":$cancelAtPeriodEnd,"pending_plan_id":"$pendingPlanId","pending_plan_name":"$pendingPlanName"}}""",
                )
                "/v1/account/me" -> jsonResponse(
                    req,
                    200,
                    """{
                        "account":{"id":"u1","email":"user@example.com","credits":$credits,"subscription_credits":1200,"permanent_credits":200},
                        "voices":[],
                        "billing":{
                            "subscription_enabled":true,
                            "auto_renewal_enabled":true,
                            "subscription":{"subscription_id":"sub_1","plan_id":"sub_lite","plan_name":"轻练月卡","price_yuan":"9.90","status":"ACTIVE","period_credits":1200,"remaining_credits":1200,"current_period_start":1765200000,"current_period_end":1767878400,"cancel_at_period_end":$cancelAtPeriodEnd,"pending_plan_id":"$pendingPlanId","pending_plan_name":"$pendingPlanName"}
                        }
                    }""",
                )
                else -> jsonResponse(req, 404, """{}""")
            }
        }
        seedSignedIn(token = "tok-mod", credits = 1400L, enabled = true)
        val controller = newController(client)
        controller.refreshAccount()
        awaitUntil { controller.billingState.value.subscription?.status == "ACTIVE" }

        controller.modifySubscription("upgrade", "sub_pro")
        awaitUntil { !controller.busy.value && controller.pendingTopupUrl.value != null }
        controller.consumePendingTopupUrl(controller.pendingTopupUrl.value!!)

        controller.onForegroundResume()
        delay(80L)
        assertNull(controller.lastTopupSuccess.value)
        assertTrue(notices.isEmpty())

        controller.modifySubscription("downgrade", "sub_lite_next")
        awaitUntil { !controller.busy.value && controller.pendingTopupUrl.value != null }
        controller.consumePendingTopupUrl(controller.pendingTopupUrl.value!!)
        pendingPlanId = "sub_lite_next"
        pendingPlanName = "下期轻卡"

        controller.onForegroundResume()
        awaitUntil { notices.isNotEmpty() }
        assertNull(controller.lastTopupSuccess.value)
        assertEquals(listOf("已预约下周期切换"), notices.toList())

        notices.clear()
        cancelAtPeriodEnd = true
        controller.refreshAccount()
        awaitUntil { controller.billingState.value.subscription?.cancelAtPeriodEnd == true }

        controller.modifySubscription("revert_cancel")
        awaitUntil { !controller.busy.value && controller.pendingTopupUrl.value != null }
        controller.consumePendingTopupUrl(controller.pendingTopupUrl.value!!)
        cancelAtPeriodEnd = false

        controller.onForegroundResume()
        awaitUntil { notices.isNotEmpty() }
        assertNull(controller.lastTopupSuccess.value)
        assertEquals(listOf("已恢复自动续订"), notices.toList())

        notices.clear()
        controller.modifySubscription("upgrade", "sub_pro")
        awaitUntil { !controller.busy.value && controller.pendingTopupUrl.value != null }
        controller.consumePendingTopupUrl(controller.pendingTopupUrl.value!!)
        syncAdded = 2000L
        credits = 3400L

        controller.onForegroundResume()
        awaitUntil { controller.lastTopupSuccess.value != null }
        assertEquals(TopupSuccessKind.Subscription, controller.lastTopupSuccess.value!!.kind)
        assertEquals(2000L, controller.lastTopupSuccess.value!!.addedCredits)
        assertEquals(3400L, controller.lastTopupSuccess.value!!.totalCredits)
        assertEquals(listOf("订阅已生效，到账 2000 Credits"), notices.toList())
    }

    @Test
    fun `在途刷新晚于退出登录返回时不泄漏计费状态或庆贺载荷`() = runBlocking {
        val meEntered = CountDownLatch(1)
        val releaseMe = CountDownLatch(1)
        val meFinished = CountDownLatch(1)
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/v1/billing/alipay/subscription/checkout" -> jsonResponse(
                    req,
                    200,
                    """{"subscription_id":"sub_1","plan_id":"sub_lite","checkout_url":"alipays://platformapi/startapp?appId=20000067"}""",
                )
                "/v1/billing/alipay/subscription/sync" -> jsonResponse(
                    req,
                    200,
                    """{"added_credits":1200,"credits":1400}""",
                )
                "/v1/account/me" -> {
                    meEntered.countDown()
                    releaseMe.await(3, TimeUnit.SECONDS)
                    try {
                        jsonResponse(
                            req,
                            200,
                            """{
                                "account":{"id":"u1","email":"user@example.com","credits":1400,"subscription_credits":1200,"permanent_credits":200},
                                "voices":[],
                                "billing":{
                                    "subscription_enabled":true,
                                    "auto_renewal_enabled":true,
                                    "subscription":{"subscription_id":"sub_1","plan_id":"sub_lite","plan_name":"轻练月卡","price_yuan":"9.90","status":"ACTIVE","period_credits":1200,"remaining_credits":1200,"current_period_start":1765200000,"current_period_end":1767878400,"cancel_at_period_end":false}
                                }
                            }""",
                        )
                    } finally {
                        meFinished.countDown()
                    }
                }
                "/v1/auth/logout" -> jsonResponse(req, 200, """{"ok":true}""")
                else -> jsonResponse(req, 404, """{}""")
            }
        }
        seedSignedIn(token = "tok-logout-race", credits = 200L, enabled = true)
        val controller = newController(client)

        controller.requestSubscriptionCheckout("sub_lite")
        awaitUntil { !controller.busy.value && controller.pendingTopupUrl.value != null }

        controller.onForegroundResume()
        assertTrue(meEntered.await(2, TimeUnit.SECONDS))

        controller.logout()
        releaseMe.countDown()
        assertTrue(meFinished.await(2, TimeUnit.SECONDS))
        delay(80L)

        assertFalse(settingsStore.settings.value.hosted.signedIn)
        assertEquals(0L, settingsStore.settings.value.hosted.credits)
        assertEquals(HostedBillingState(), controller.billingState.value)
        assertNull(controller.lastTopupSuccess.value)
        assertEquals(listOf("已退出托管账号"), notices.toList())
    }

    @Test
    fun `并发旧刷新晚于较新的前台同步完成时不回退覆写较新订阅与余额`() = runBlocking {
        val meCallCount = AtomicInteger(0)
        val staleEntered = CountDownLatch(1)
        val releaseStale = CountDownLatch(1)
        val staleFinished = CountDownLatch(1)
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/v1/billing/alipay/subscription/checkout" -> jsonResponse(
                    req,
                    200,
                    """{"subscription_id":"sub_1","plan_id":"sub_lite","checkout_url":"alipays://platformapi/startapp?appId=20000067"}""",
                )
                "/v1/billing/alipay/subscription/sync" -> jsonResponse(
                    req,
                    200,
                    """{"added_credits":1200,"credits":1400}""",
                )
                "/v1/account/me" -> {
                    val callIdx = meCallCount.incrementAndGet()
                    if (callIdx == 1) {
                        staleEntered.countDown()
                        releaseStale.await(3, TimeUnit.SECONDS)
                        try {
                            jsonResponse(
                                req,
                                200,
                                """{
                                    "account":{"id":"u1","email":"user@example.com","credits":200,"subscription_credits":0,"permanent_credits":200},
                                    "voices":[],
                                    "billing":{"subscription_enabled":true,"auto_renewal_enabled":false,"subscription":null}
                                }""",
                            )
                        } finally {
                            staleFinished.countDown()
                        }
                    } else {
                        jsonResponse(
                            req,
                            200,
                            """{
                                "account":{"id":"u1","email":"user@example.com","credits":1400,"subscription_credits":1200,"permanent_credits":200},
                                "voices":[],
                                "billing":{
                                    "subscription_enabled":true,
                                    "auto_renewal_enabled":true,
                                    "subscription":{"subscription_id":"sub_1","plan_id":"sub_lite","plan_name":"轻练月卡","price_yuan":"9.90","status":"ACTIVE","period_credits":1200,"remaining_credits":1200,"current_period_start":1765200000,"current_period_end":1767878400,"cancel_at_period_end":false}
                                }
                            }""",
                        )
                    }
                }
                else -> jsonResponse(req, 404, """{}""")
            }
        }
        seedSignedIn(token = "tok-ooo", credits = 200L, enabled = true)
        val controller = newController(client)

        controller.requestSubscriptionCheckout("sub_lite")
        awaitUntil { !controller.busy.value && controller.pendingTopupUrl.value != null }

        controller.refreshAccount()
        assertTrue(staleEntered.await(2, TimeUnit.SECONDS))

        controller.onForegroundResume()
        awaitUntil {
            settingsStore.settings.value.hosted.credits == 1400L &&
                controller.billingState.value.subscription?.status == "ACTIVE"
        }

        releaseStale.countDown()
        assertTrue(staleFinished.await(2, TimeUnit.SECONDS))
        delay(80L)

        assertEquals(1400L, settingsStore.settings.value.hosted.credits)
        assertEquals("ACTIVE", controller.billingState.value.subscription?.status)
        assertEquals(1200L, controller.billingState.value.subscriptionCredits)
        assertEquals(200L, controller.billingState.value.permanentCredits)
    }

    @Test
    fun `redeemCode 同步更新 permanentCredits 保持拆分余额与总额一致`() = runBlocking {
        val client = fakeClient { req ->
            when (req.url.encodedPath) {
                "/v1/account/me" -> jsonResponse(
                    req,
                    200,
                    """{
                        "account":{"id":"u1","email":"user@example.com","credits":1400,"subscription_credits":1200,"permanent_credits":200},
                        "voices":[],
                        "billing":{"subscription_enabled":true,"auto_renewal_enabled":false}
                    }""",
                )
                "/v1/account/redeem" -> jsonResponse(
                    req,
                    200,
                    """{"credited_credits":500,"credits":1900}""",
                )
                else -> jsonResponse(req, 404, """{}""")
            }
        }
        seedSignedIn(token = "tok-redeem-sync", credits = 1400L, enabled = true)
        val controller = newController(client)

        controller.refreshAccount()
        awaitUntil { controller.billingState.value.subscriptionCredits == 1200L }

        controller.redeemCode("VOCA-500")
        awaitUntil { !controller.busy.value }

        val hostedCredits = settingsStore.settings.value.hosted.credits
        val billing = controller.billingState.value
        assertEquals(1900L, hostedCredits)
        assertEquals(1200L, billing.subscriptionCredits)
        assertEquals(700L, billing.permanentCredits)
        assertEquals(hostedCredits, billing.subscriptionCredits + billing.permanentCredits)
    }

    @Test
    fun `旧版服务端未返回 billing 字段时默认关闭订阅与自动续购能力`() = runBlocking {
        val client = fakeClient { req ->
            jsonResponse(
                req,
                200,
                """{"account":{"id":"u1","email":"legacy@example.com","credits":350},"voices":[]}""",
            )
        }
        seedSignedIn(token = "tok-legacy-server", credits = 100L, enabled = true)
        val controller = newController(client)

        controller.refreshAccount()
        awaitUntil { settingsStore.settings.value.hosted.credits == 350L }

        val billing = controller.billingState.value
        assertFalse(billing.subscriptionEnabled)
        assertFalse(billing.autoRenewalEnabled)
        assertNull(billing.subscription)
        assertNull(billing.autoRenewal)
        assertEquals(0L, billing.subscriptionCredits)
        assertEquals(350L, billing.permanentCredits)
    }

    @Test
    fun `resolveSubscriptionCta 在 PAST_DUE 宽限期内禁用全部升降级与签约按钮`() {
        val plans = HostedBillingState.DefaultSubscriptionPlans
        val lite = plans[0]
        val pro = plans[1]
        val max = plans[2]

        val pastDuePro = ActiveSubscription(
            subscriptionId = "sub_pd",
            planId = pro.id,
            planName = pro.name,
            priceYuan = pro.priceYuan,
            status = "PAST_DUE",
            periodCredits = pro.creditsPerCycle,
            remainingCredits = 500L,
            currentPeriodStartSec = 1_765_200_000L,
            currentPeriodEndSec = 1_767_878_400L,
            cancelAtPeriodEnd = false,
        )
        assertEquals(SubscriptionCta("账单待处理", "", false), resolveSubscriptionCta(pastDuePro, pro, pro, busy = false))
        assertEquals(SubscriptionCta("账单待处理", "", false), resolveSubscriptionCta(pastDuePro, pro, max, busy = false))
        assertEquals(SubscriptionCta("账单待处理", "", false), resolveSubscriptionCta(pastDuePro, pro, lite, busy = false))

        val activePro = pastDuePro.copy(status = "ACTIVE")
        assertFalse(resolveSubscriptionCta(activePro, pro, pro, busy = false).enabled)
        assertEquals("upgrade", resolveSubscriptionCta(activePro, pro, max, busy = false).action)
        assertEquals("downgrade", resolveSubscriptionCta(activePro, pro, lite, busy = false).action)
        assertEquals("subscribe", resolveSubscriptionCta(null, null, lite, busy = false).action)
    }

    @Test
    fun `HostedSpeechSynthesizer 解析 X-Voca-Auto-Renewed 响应头并保留尾随 onCredits 回调`() = runBlocking {
        var renewHeader: String? = "1000"
        val http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val builder = Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header(HostedHttp.HEADER_CREDITS, "1080")
                    .body(byteArrayOf(1, 2, 3, 4).toResponseBody("audio/pcm".toMediaType()))
                renewHeader?.let { builder.header(HostedHttp.HEADER_AUTO_RENEWED, it) }
                builder.build()
            })
            .build()

        val autoRenewedLog = mutableListOf<Long>()
        val creditsLog = mutableListOf<Long>()
        val synth = HostedSpeechSynthesizer(
            baseUrl = TEST_BASE_URL,
            token = "tok-tts-ar",
            client = http,
            onAutoRenewed = { autoRenewedLog += it },
        ) { creditsLog += it }

        assertEquals(TtsResult.Done, synth.synthesize("Hello world.") {})
        assertEquals(listOf(1000L), autoRenewedLog)
        assertEquals(listOf(1080L), creditsLog)

        renewHeader = "0"
        assertEquals(TtsResult.Done, synth.synthesize("Second.") {})
        renewHeader = null
        assertEquals(TtsResult.Done, synth.synthesize("Third.") {})
        assertEquals(listOf(1000L), autoRenewedLog)
        assertEquals(listOf(1080L, 1080L, 1080L), creditsLog)
    }

    private fun newController(
        client: HostedAccountClient,
        onHostedActivated: (() -> Unit)? = null,
        isDebug: Boolean = true,
        nowMs: () -> Long = System::currentTimeMillis,
        cooldownTickMs: Long = 20L,
    ): HostedAccountController = HostedAccountController(
        scope = scope,
        settingsStore = settingsStore,
        hostedClient = client,
        showNotice = { notices.add(it) },
        onHostedActivated = onHostedActivated,
        isDebug = isDebug,
        nowMs = nowMs,
        cooldownTickMs = cooldownTickMs,
    )

    private fun seedSignedIn(
        token: String,
        email: String = "user@example.com",
        credits: Long = 100L,
        enabled: Boolean = true,
        voice: String = "multi_female_lisa_v3_uranus_bigtts",
        expiresAt: Long? = null,
    ) {
        settingsStore.update {
            it.copy(
                hosted = HostedSettings(
                    enabled = enabled,
                    baseUrl = TEST_BASE_URL,
                    sessionToken = token,
                    email = email,
                    voice = voice,
                    credits = credits,
                    expiresAt = expiresAt,
                ),
            )
        }
    }

    private fun fakeClient(handler: (Request) -> Response): HostedAccountClient = HostedAccountClient(
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build(),
    )

    private fun jsonResponse(request: Request, code: Int, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code in 200..299) "OK" else "Error")
        .body(body.toResponseBody(VocaNet.JSON_MEDIA_TYPE))
        .build()

    private suspend fun awaitUntil(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("condition not met within ${timeoutMs}ms")
            }
            delay(10L)
        }
    }

    private companion object {
        const val TEST_BASE_URL = "https://hosted.voca.test"
    }
}
