package com.voca.speaker.data.hosted

import android.content.Context
import android.content.SharedPreferences
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.voca.speaker.data.analysis.DialogueMessage
import com.voca.speaker.data.analysis.DialogueOutcome
import com.voca.speaker.data.assessor.AssessFailure
import com.voca.speaker.data.assessor.AssessOutcome
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.settings.putHosted
import com.voca.speaker.data.settings.readHosted
import com.voca.speaker.data.speech.RecordedAudio
import com.voca.speaker.data.speech.TranscribeOutcome
import com.voca.speaker.data.speech.TtsResult
import com.voca.speaker.domain.HostedSettings
import com.voca.speaker.domain.HostedVoiceCatalog
import com.voca.speaker.domain.PhonemeIssue
import com.voca.speaker.ui.settings.hostedBalanceDuration
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
class HostedAdaptersTest {

    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient = OkHttpClient()

    private val prefs: SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("hosted_test", Context.MODE_PRIVATE)

    @Before
    fun clearPrefs() {
        prefs.edit().clear().commit()
        VocaNet.setUnauthorizedHandler(null)
    }

    @After
    fun tearDown() {
        VocaNet.setUnauthorizedHandler(null)
    }

    @Test
    fun `HostedSettings 计算登录态、就绪态、预估轮次与分钟数、地址归一化及展示文案`() {
        val empty = HostedSettings()
        assertFalse(empty.signedIn)
        assertFalse(empty.ready)
        assertEquals(0L, empty.credits)
        assertEquals(0L, empty.estimatedTurns)
        assertEquals(0L, empty.estimatedMinutes)
        assertEquals("multi_female_lisa_v3_uranus_bigtts", empty.resolvedVoice)
        assertEquals("", hostedBalanceDuration(empty))

        val signedOutToggle = HostedSettings(
            enabled = true,
            baseUrl = "  https://api.voca.example///  ",
            sessionToken = "",
        )
        assertEquals("https://api.voca.example", signedOutToggle.normalizedBaseUrl)
        assertFalse(signedOutToggle.signedIn)
        assertFalse(signedOutToggle.ready)

        val signedInPaused = HostedSettings(
            enabled = false,
            baseUrl = "https://api.voca.example/",
            sessionToken = "voca_tok_123",
            email = "user@example.com",
            voice = "multi_male_tim_v3_uranus_bigtts",
            credits = 1_000L,
        )
        assertTrue(signedInPaused.signedIn)
        assertFalse(signedInPaused.ready)
        assertEquals(1_000L, signedInPaused.credits)
        assertEquals(100L, signedInPaused.estimatedTurns)
        assertEquals(90L, signedInPaused.estimatedMinutes)
        assertEquals("multi_male_tim_v3_uranus_bigtts", signedInPaused.resolvedVoice)
        assertEquals("约 90 分钟", hostedBalanceDuration(signedInPaused))

        val lowCredits = signedInPaused.copy(credits = 10L)
        assertEquals(1L, lowCredits.estimatedTurns)
        assertEquals(0L, lowCredits.estimatedMinutes)
        assertEquals("", hostedBalanceDuration(lowCredits))

        val active = signedInPaused.copy(enabled = true, voice = "UnknownVoice", credits = -100L)
        assertTrue(active.ready)
        assertEquals(0L, active.estimatedTurns)
        assertEquals(0L, active.estimatedMinutes)
        assertEquals(HostedVoiceCatalog.DefaultId, active.resolvedVoice)
        assertEquals("", hostedBalanceDuration(active))

        val activeWithVoice = signedInPaused.copy(enabled = true)
        assertEquals("约 90 分钟", hostedBalanceDuration(activeWithVoice))
        assertEquals("", hostedBalanceDuration(activeWithVoice.copy(credits = 10L)))
    }

    @Test
    fun `SettingsStore 读写 hosted_credits 并从旧版 hosted_balance_micro 平滑迁移且写入后移除旧键`() {
        val seeded = readHosted(prefs, defaultBaseUrl = " https://hosted.voca.test ")
        assertFalse(seeded.enabled)
        assertEquals("https://hosted.voca.test", seeded.baseUrl)
        assertEquals("", seeded.sessionToken)
        assertEquals("multi_female_lisa_v3_uranus_bigtts", seeded.voice)
        assertEquals(0L, seeded.credits)

        // 旧版仅存在 hosted_balance_micro 时按 6_400 微元 = 1 Credit 迁移。
        prefs.edit()
            .putBoolean("hosted_enabled", true)
            .putString("hosted_base_url", "https://legacy.voca.test/")
            .putString("hosted_token", "voca_tok_legacy")
            .putString("hosted_email", "legacy@example.com")
            .putString("hosted_voice", "multi_female_xiaohe_taiwan_v3_uranus_bigtts")
            .putLong("hosted_balance_micro", 6_400_000L)
            .commit()

        val migrated = readHosted(prefs, defaultBaseUrl = "https://hosted.voca.test")
        assertTrue(migrated.enabled)
        // 内置托管地址始终优先生效，避免旧缓存地址困住无法手动编辑地址的客户端。
        assertEquals("https://hosted.voca.test", migrated.baseUrl)
        assertEquals("voca_tok_legacy", migrated.sessionToken)
        assertEquals("legacy@example.com", migrated.email)
        assertEquals("multi_female_xiaohe_taiwan_v3_uranus_bigtts", migrated.voice)
        assertEquals(1_000L, migrated.credits)
        assertEquals(100L, migrated.estimatedTurns)
        assertEquals(90L, migrated.estimatedMinutes)

        // 写回后落地 hosted_credits 并清理旧键 hosted_balance_micro。
        prefs.edit().putHosted(migrated).commit()
        assertFalse(prefs.contains("hosted_balance_micro"))
        assertEquals(1_000L, prefs.getLong("hosted_credits", -1L))

        val saved = HostedSettings(
            enabled = true,
            baseUrl = "https://custom.voca.test/",
            sessionToken = "voca_tok_abc",
            email = "alice@example.com",
            voice = "multi_male_tim_v3_uranus_bigtts",
            credits = 1_080L,
        )
        prefs.edit().putHosted(saved).commit()

        val loaded = readHosted(prefs)
        assertTrue(loaded.enabled)
        assertEquals("https://custom.voca.test", loaded.baseUrl)
        assertEquals("voca_tok_abc", loaded.sessionToken)
        assertEquals("alice@example.com", loaded.email)
        assertEquals("multi_male_tim_v3_uranus_bigtts", loaded.voice)
        assertEquals(1_080L, loaded.credits)
        assertEquals(108L, loaded.estimatedTurns)
        assertEquals(97L, loaded.estimatedMinutes)

        // 负值旧键迁移时归零。
        prefs.edit().clear().putLong("hosted_balance_micro", -50_000L).commit()
        assertEquals(0L, readHosted(prefs).credits)
    }

    @Test
    fun `HostedAccountClient 完成发码、登录、查询、兑换、退出与删号全流程`() = runBlocking {
        val requests = mutableListOf<CapturedRequest>()
        var meMode = "full"
        withServer({ ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            requests += CapturedRequest(
                method = ex.requestMethod,
                path = ex.requestURI.rawPath,
                query = ex.requestURI.rawQuery.orEmpty(),
                auth = ex.requestHeaders.getFirst("Authorization"),
                contentType = ex.requestHeaders.getFirst("Content-Type"),
                idempotencyKey = ex.requestHeaders.getFirst(VocaNet.HEADER_IDEMPOTENCY_KEY),
                requestId = ex.requestHeaders.getFirst(VocaNet.HEADER_REQUEST_ID),
                body = body,
            )
            when ("${ex.requestMethod} ${ex.requestURI.rawPath}") {
                "POST /v1/auth/email/send" -> respondJson(ex, 200, """{"ok":true,"cooldown_sec":60,"dev_code":"654321"}""")
                "POST /v1/auth/email/verify" -> respondJson(
                    ex,
                    200,
                    """{"token":"voca_tok_live","expires_at":1893456000,"is_new":true,"account":{"id":"u_1","email":"u@test.com","credits":80,"estimated_turns":8,"estimated_minutes":7}}""",
                )
                "GET /v1/account/me" -> if (meMode == "full") {
                    respondJson(
                        ex,
                        200,
                        """{"account":{"id":"u_1","email":"u@test.com","credits":1000,"estimated_turns":100,"estimated_minutes":90},"voices":[{"id":"multi_female_lisa_v3_uranus_bigtts","name":"Lisa","style":"陪聊口语"},{"id":"multi_male_tim_v3_uranus_bigtts","name":"Tim","style":"陪聊口语"}]}""",
                    )
                } else {
                    // 省略 estimated_turns / estimated_minutes 时由客户端按 credits 推算。
                    respondJson(
                        ex,
                        200,
                        """{"account":{"id":"u_1","email":"u@test.com","credits":250}}""",
                    )
                }
                "POST /v1/account/redeem" -> respondJson(
                    ex,
                    200,
                    """{"credited_credits":1000,"credits":1080,"estimated_turns":108,"estimated_minutes":97}""",
                )
                "POST /v1/auth/logout" -> respondJson(ex, 200, """{"ok":true}""")
                "DELETE /v1/account" -> respondJson(ex, 200, """{"deleted":true}""")
                else -> respondJson(ex, 404, """{"error":{"code":"not_found","message":"nope"}}""")
            }
        }) { baseUrl ->
            val client = HostedAccountClient(httpClient)

            val sent = client.sendEmailOtp("$baseUrl/", "  u@test.com ")
            assertTrue(sent is HostedResult.Ok)
            val sendReply = (sent as HostedResult.Ok).value
            assertEquals(60, sendReply.cooldownSec)
            assertEquals("654321", sendReply.devCode)
            assertEquals("u@test.com", json.parseToJsonElement(requests.last().body).jsonObject["email"]!!.jsonPrimitive.content)

            val verified = client.verifyEmailOtp(baseUrl, "u@test.com", "654321")
            assertTrue(verified is HostedResult.Ok)
            val authReply = (verified as HostedResult.Ok).value
            assertEquals("voca_tok_live", authReply.token)
            assertTrue(authReply.isNew)
            assertEquals(80L, authReply.account.credits)
            assertEquals(8L, authReply.account.estimatedTurns)
            assertEquals(7L, authReply.account.estimatedMinutes)

            val me = client.fetchAccount(baseUrl, authReply.token)
            assertTrue(me is HostedResult.Ok)
            val snapshot = (me as HostedResult.Ok).value
            assertEquals("Bearer voca_tok_live", requests.last().auth)
            assertEquals(1_000L, snapshot.account.credits)
            assertEquals(100L, snapshot.account.estimatedTurns)
            assertEquals(90L, snapshot.account.estimatedMinutes)
            assertEquals(2, snapshot.voices.size)

            meMode = "minimal"
            val derived = (client.fetchAccount(baseUrl, authReply.token) as HostedResult.Ok).value
            assertEquals(250L, derived.account.credits)
            assertEquals(25L, derived.account.estimatedTurns)
            assertEquals(22L, derived.account.estimatedMinutes)

            val redeemed = client.redeemCode(baseUrl, authReply.token, "VOCA-TEST-1234")
            assertTrue(redeemed is HostedResult.Ok)
            val redeemReply = (redeemed as HostedResult.Ok).value
            assertEquals("Bearer voca_tok_live", requests.last().auth)
            assertNotNull("兑换码请求必须携带 Idempotency-Key", requests.last().idempotencyKey)
            assertTrue(requests.last().idempotencyKey!!.isNotBlank())
            assertEquals(1_000L, redeemReply.creditedCredits)
            assertEquals(1_080L, redeemReply.credits)
            assertEquals(108L, redeemReply.estimatedTurns)
            assertEquals(97L, redeemReply.estimatedMinutes)

            val out = client.logout(baseUrl, authReply.token)
            assertTrue(out is HostedResult.Ok)
            assertEquals("POST", requests.last().method)
            assertEquals("Bearer voca_tok_live", requests.last().auth)

            val deleted = client.deleteAccount(baseUrl, authReply.token)
            assertTrue(deleted is HostedResult.Ok)
            assertEquals("DELETE", requests.last().method)
            assertEquals("Bearer voca_tok_live", requests.last().auth)
        }
    }

    @Test
    fun `HostedAccountClient 归类服务端错误码且无效地址不发请求`() = runBlocking {
        val client = HostedAccountClient(httpClient)
        val badUrl = client.sendEmailOtp("not-a-url", "u@test.com")
        assertTrue(badUrl is HostedResult.Failed)
        assertEquals("invalid_url", (badUrl as HostedResult.Failed).code)

        withServer({ ex ->
            when (ex.requestURI.rawPath) {
                "/v1/auth/email/verify" -> respondJson(ex, 401, """{"error":{"code":"otp_invalid","message":"raw"}}""")
                "/v1/account/me" -> respondJson(ex, 401, """{"error":{"code":"unauthorized","message":"expired"}}""")
                "/v1/account/redeem" -> respondJson(ex, 404, """{"error":{"code":"code_not_found","message":"missing"}}""")
                "/v1/auth/email/send" -> respondJson(ex, 429, """{"error":{"code":"rate_limited","message":"slow down"}}""")
                else -> respondJson(ex, 500, "<html>raw proxy error</html>")
            }
        }) { baseUrl ->
            val badOtp = client.verifyEmailOtp(baseUrl, "u@test.com", "000000") as HostedResult.Failed
            assertEquals("otp_invalid", badOtp.code)
            assertEquals(401, badOtp.httpStatus)
            assertEquals("验证码无效或已过期", badOtp.notice)

            val expired = client.fetchAccount(baseUrl, "bad-tok") as HostedResult.Failed
            assertEquals("unauthorized", expired.code)
            assertEquals("登录状态已失效，请重新登录", expired.notice)

            val missingCode = client.redeemCode(baseUrl, "tok", "NOPE") as HostedResult.Failed
            assertEquals("code_not_found", missingCode.code)
            assertEquals("兑换码无效", missingCode.notice)

            val throttled = client.sendEmailOtp(baseUrl, "u@test.com") as HostedResult.Failed
            assertEquals(429, throttled.httpStatus)
            assertEquals("请求过于频繁，请稍后重试", throttled.notice)

            assertEquals("额度已用完，请充值", classifyAccountFault(402, "quota_exhausted"))
        }
    }

    @Test
    fun `HostedSpeechTranscriber 优先上传 OGG 回退 WAV 并同步 Credits 与映射 402 与 401`() = runBlocking {
        var mode = "ok"
        var lastContentType: String? = null
        var lastDurationHeader: String? = null
        var lastAuth: String? = null
        var lastPayload = ByteArray(0)

        withServer({ ex ->
            lastContentType = ex.requestHeaders.getFirst("Content-Type")
            lastDurationHeader = ex.requestHeaders.getFirst("X-Audio-Duration-Ms")
            lastAuth = ex.requestHeaders.getFirst("Authorization")
            lastPayload = ex.requestBody.readBytes()
            when (mode) {
                "ok" -> {
                    ex.responseHeaders.add("X-Voca-Credits", "995")
                    respondJson(ex, 200, """{"text":"  How is it going? ","duration_sec":1.0,"credits":995}""")
                }
                "empty" -> {
                    ex.responseHeaders.add("X-Voca-Credits", "994")
                    respondJson(ex, 200, """{"text":"   ","duration_sec":1.0}""")
                }
                "quota" -> {
                    ex.responseHeaders.add("X-Voca-Credits", "0")
                    respondJson(ex, 402, """{"error":{"code":"quota_exhausted","message":"额度已用完，请充值"}}""")
                }
                "unauth" -> respondJson(ex, 401, """{"error":{"code":"unauthorized","message":"expired"}}""")
            }
        }) { baseUrl ->
            val creditsLog = mutableListOf<Long>()
            val transcriber = HostedSpeechTranscriber(baseUrl, "voca_tok_1", httpClient) { creditsLog += it }

            val oggBytes = byteArrayOf(0x4F, 0x67, 0x67, 0x53, 1, 2, 3)
            val pcm100ms = ByteArray(3_200)
            val oggRes = transcriber.transcribe(RecordedAudio(pcm16k = pcm100ms, oggOpus = oggBytes))
            assertEquals(TranscribeOutcome.Done("How is it going?"), oggRes)
            assertEquals("Bearer voca_tok_1", lastAuth)
            assertTrue(lastContentType.orEmpty().startsWith("audio/ogg"))
            assertEquals("100", lastDurationHeader)
            assertArrayEquals(oggBytes, lastPayload)
            assertEquals(listOf(995L), creditsLog)

            mode = "empty"
            val wavRes = transcriber.transcribe(RecordedAudio(pcm16k = pcm100ms, oggOpus = null))
            assertEquals(TranscribeOutcome.Empty, wavRes)
            assertTrue(lastContentType.orEmpty().startsWith("audio/wav"))
            assertEquals("RIFF", String(lastPayload.copyOfRange(0, 4), Charsets.US_ASCII))
            assertEquals(994L, creditsLog.last())

            mode = "quota"
            val quotaRes = transcriber.transcribe(RecordedAudio(pcm16k = pcm100ms, oggOpus = oggBytes))
            assertEquals(TranscribeOutcome.Failed("语音识别：额度已用完，请充值"), quotaRes)
            assertEquals(0L, creditsLog.last())

            mode = "unauth"
            val unauthRes = transcriber.transcribe(RecordedAudio(pcm16k = pcm100ms, oggOpus = oggBytes))
            assertEquals(TranscribeOutcome.Failed("语音识别：请重新登录托管账号"), unauthRes)
        }
    }

    @Test
    fun `HostedSpeechSynthesizer 流式输出偶数字节 PCM 并同步 X-Voca-Credits 头与 402 401 错误`() = runBlocking {
        var mode = "ok"
        val receivedTexts = mutableListOf<String>()
        var lastVoice: String? = null
        var lastAuth: String? = null

        withServer({ ex ->
            lastAuth = ex.requestHeaders.getFirst("Authorization")
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val obj = json.parseToJsonElement(body).jsonObject
            receivedTexts += obj["text"]!!.jsonPrimitive.content
            lastVoice = obj["voice"]!!.jsonPrimitive.content
            when (mode) {
                "ok" -> {
                    ex.responseHeaders.add("Content-Type", "audio/pcm; rate=24000; channels=1")
                    ex.responseHeaders.add("X-Voca-Credits", "988")
                    ex.sendResponseHeaders(200, 0)
                    ex.responseBody.use { out ->
                        // 刻意发奇数长度块验证 PcmByteAligner 对齐。
                        out.write(byteArrayOf(1, 2, 3))
                        out.flush()
                        out.write(byteArrayOf(4, 5, 6))
                        out.flush()
                    }
                }
                "quota" -> {
                    ex.responseHeaders.add("X-Voca-Credits", "0")
                    respondJson(ex, 402, """{"error":{"code":"quota_exhausted","message":"额度已用完，请充值"}}""")
                }
                "unauth" -> respondJson(ex, 401, """{"error":{"code":"unauthorized","message":"expired"}}""")
            }
        }) { baseUrl ->
            val creditsLog = mutableListOf<Long>()
            val synth = HostedSpeechSynthesizer(baseUrl, "voca_tok_2", "Ethan", httpClient) { creditsLog += it }

            val chunks = mutableListOf<ByteArray>()
            val single = synth.synthesize("Hello there!") { chunks += it }
            assertEquals(TtsResult.Done, single)
            assertEquals("Bearer voca_tok_2", lastAuth)
            assertEquals("Ethan", lastVoice)
            assertTrue(chunks.all { it.size % 2 == 0 })
            assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), chunks.fold(ByteArray(0)) { acc, b -> acc + b })
            assertEquals(listOf(988L), creditsLog)

            receivedTexts.clear()
            val streamed = mutableListOf<ByteArray>()
            val session = synth.openStream { streamed += it }
            session.pushText("First sentence. ")
            session.pushText("Second one!")
            assertEquals(TtsResult.Done, session.finish())
            assertEquals(listOf("First sentence.", "Second one!"), receivedTexts)
            assertEquals(12, streamed.sumOf { it.size })

            mode = "quota"
            assertEquals(TtsResult.Failed("语音合成：额度已用完，请充值"), synth.synthesize("Quota check") {})
            assertEquals(0L, creditsLog.last())

            mode = "unauth"
            assertEquals(TtsResult.Failed("语音合成：请重新登录托管账号"), synth.synthesize("Auth check") {})
        }
    }

    @Test
    fun `HostedSpeechAssessor 解析音素评分、省略含汉字参考文本并同步 Credits 与映射 402 与 401`() = runBlocking {
        var mode = "ok"
        var lastQuery: String? = null
        var lastAuth: String? = null
        var lastBodyLen = 0

        withServer({ ex ->
            lastQuery = ex.requestURI.rawQuery
            lastAuth = ex.requestHeaders.getFirst("Authorization")
            lastBodyLen = ex.requestBody.readBytes().size
            when (mode) {
                "ok" -> {
                    ex.responseHeaders.add("X-Voca-Credits", "980")
                    respondJson(
                        ex,
                        200,
                        """{"accuracy":88.5,"fluency":82.0,"prosody":79.0,"completeness":95.0,"total":85.5,"issues":[{"word":"thought","phonetic":"/θɔːt/","note":"音素偏误"}],"credits":980}""",
                    )
                }
                "quota" -> {
                    ex.responseHeaders.add("X-Voca-Credits", "2")
                    respondJson(ex, 402, """{"error":{"code":"quota_exhausted","message":"额度已用完，请充值"}}""")
                }
                "unauth" -> respondJson(ex, 401, """{"error":{"code":"unauthorized","message":"expired"}}""")
            }
        }) { baseUrl ->
            val creditsLog = mutableListOf<Long>()
            val assessor = HostedSpeechAssessor(baseUrl, "voca_tok_3", httpClient) { creditsLog += it }
            assertFalse(assessor.requiresReferenceText)
            assertEquals(60_000, assessor.maxAudioMillis)

            val pcm = ByteArray(16_000)
            val scored = assessor.assess(pcm, "I thought so.", "en-US")
            assertTrue(scored is AssessOutcome.Scored)
            val result = (scored as AssessOutcome.Scored).result
            assertEquals("Bearer voca_tok_3", lastAuth)
            assertEquals(16_000, lastBodyLen)
            val params = parseQuery(lastQuery)
            assertEquals("en-US", params["locale"])
            assertEquals("I thought so.", params["ref_text"])
            assertEquals(88.5, result.accuracy!!, 0.001)
            assertEquals(82.0, result.fluency!!, 0.001)
            assertEquals(79.0, result.prosody!!, 0.001)
            assertEquals(95.0, result.completeness!!, 0.001)
            assertEquals(85.5, result.total!!, 0.001)
            assertEquals(listOf(PhonemeIssue("thought", "/θɔːt/", "音素偏误")), result.issues)
            assertEquals(listOf(980L), creditsLog)

            val hanOutcome = assessor.assess(pcm, "今天天气不错", "en-US")
            assertTrue(hanOutcome is AssessOutcome.Scored)
            assertNull(parseQuery(lastQuery)["ref_text"])

            mode = "quota"
            assertEquals(AssessOutcome.Failed(AssessFailure.Quota), assessor.assess(pcm, "Hello", "en-US"))
            assertEquals(2L, creditsLog.last())

            mode = "unauth"
            assertEquals(AssessOutcome.Failed(AssessFailure.Key), assessor.assess(pcm, "Hello", "en-US"))
        }
    }

    @Test
    fun `hostedTurnAnalyzer 走托管对话端点支持 SSE 流式、非流式与 402 并读取 X-Voca-Credits 头`() = runBlocking {
        var mode = "ok"
        var lastPath = ""
        var lastAuth: String? = null
        var lastModel = ""

        withServer({ ex ->
            lastPath = ex.requestURI.rawPath
            lastAuth = ex.requestHeaders.getFirst("Authorization")
            val req = json.parseToJsonElement(ex.requestBody.readBytes().toString(Charsets.UTF_8)).jsonObject
            lastModel = req["model"]!!.jsonPrimitive.content
            val stream = req["stream"]?.jsonPrimitive?.content == "true"
            if (mode == "quota") {
                ex.responseHeaders.add("X-Voca-Credits", "0")
                respondJson(ex, 402, """{"error":{"code":"quota_exhausted","message":"额度已用完，请充值"}}""")
            } else if (stream) {
                ex.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
                ex.sendResponseHeaders(200, 0)
                val sse = buildString {
                    append("data: {\"choices\":[{\"delta\":{\"content\":\"Sounds \"}}]}\n\n")
                    append("data: {\"choices\":[{\"delta\":{\"content\":\"great!\"}}]}\n\n")
                    append("data: [DONE]\n\n")
                    append(": voca-credits=970\n\n")
                }
                ex.responseBody.use { it.write(sse.toByteArray(Charsets.UTF_8)) }
            } else {
                ex.responseHeaders.add("X-Voca-Credits", "965")
                respondJson(ex, 200, """{"choices":[{"message":{"content":"听起来不错"}}]}""")
            }
        }) { baseUrl ->
            val creditsLog = mutableListOf<Long>()
            val hosted = HostedSettings(
                enabled = true,
                baseUrl = "$baseUrl/",
                sessionToken = "voca_tok_chat",
            )
            val engine = hostedTurnAnalyzer(hosted, httpClient) { creditsLog += it }

            val deltas = mutableListOf<String>()
            val streamed = engine.streamReply("Be concise.", listOf(DialogueMessage("user", "Hi"))) { deltas += it }
            assertEquals(DialogueOutcome.Done("Sounds great!"), streamed)
            assertEquals(listOf("Sounds ", "great!"), deltas)
            assertEquals("/v1/chat/completions", lastPath)
            assertEquals("Bearer voca_tok_chat", lastAuth)
            assertEquals("voca-hosted", lastModel)
            assertEquals(listOf(970L), creditsLog)

            val translated = engine.translate("Sounds great!")
            assertEquals("听起来不错", translated)
            assertEquals(listOf(970L, 965L), creditsLog)

            mode = "quota"
            val exhausted = engine.streamReply("Be concise.", listOf(DialogueMessage("user", "Hi"))) {}
            assertEquals(DialogueOutcome.Failed("对话模型：额度已用完，请充值"), exhausted)
            assertEquals(listOf(970L, 965L, 0L), creditsLog)
        }
    }

    @Test
    fun `托管链路收到 401 统一上报令牌快照且默认客户端携带 X-Request-Id`() = runBlocking {
        val unauthorizedTokens = mutableListOf<String>()
        val requestIds = mutableListOf<String?>()
        VocaNet.setUnauthorizedHandler { unauthorizedTokens += it }

        withServer({ ex ->
            requestIds += ex.requestHeaders.getFirst(VocaNet.HEADER_REQUEST_ID)
            when (ex.requestURI.rawPath) {
                "/v1/auth/email/verify" -> respondJson(ex, 401, """{"error":{"code":"otp_invalid","message":"bad otp"}}""")
                else -> respondJson(ex, 401, """{"error":{"code":"unauthorized","message":"expired"}}""")
            }
        }) { baseUrl ->
            // 默认托管客户端自带 RequestIdInterceptor，所有请求均应携带 X-Request-Id。
            val accountClient = HostedAccountClient()
            accountClient.verifyEmailOtp(baseUrl, "u@test.com", "000000")
            assertTrue("验证码错误不带会话令牌，不应触发全局 401 失效回调", unauthorizedTokens.isEmpty())

            accountClient.fetchAccount(baseUrl, "tok-account")
            HostedSpeechTranscriber(baseUrl, "tok-asr").transcribe(RecordedAudio(ByteArray(3_200)))
            HostedSpeechSynthesizer(baseUrl, "tok-tts").synthesize("Hello.") {}
            HostedSpeechAssessor(baseUrl, "tok-assess").assess(ByteArray(3_200), "Hello", "en-US")
            hostedTurnAnalyzer(
                HostedSettings(enabled = true, baseUrl = baseUrl, sessionToken = "tok-chat"),
            ).streamReply("Be concise.", listOf(DialogueMessage("user", "Hi"))) {}

            assertEquals(
                listOf("tok-account", "tok-asr", "tok-tts", "tok-assess", "tok-chat"),
                unauthorizedTokens,
            )
            assertEquals(6, requestIds.size)
            assertTrue("每个托管请求都应自动附带 16 位 X-Request-Id", requestIds.all { !it.isNullOrBlank() && it.length == 16 })
        }
    }

    @Test
    fun `托管四段适配器携带同一轮次 X-Voca-Turn-Id 并在未指定轮次时省略该请求头`() = runBlocking {
        val turnHeaders = mutableListOf<Pair<String, String?>>()

        withServer({ ex ->
            val path = ex.requestURI.rawPath
            turnHeaders += path to ex.requestHeaders.getFirst(HostedHttp.HEADER_TURN_ID)
            when (path) {
                "/v1/speech/transcribe" -> respondJson(ex, 200, """{"text":"Hello","credits":0}""")
                "/v1/speech/synthesize" -> {
                    ex.responseHeaders.add("Content-Type", "audio/pcm; rate=24000; channels=1")
                    ex.responseHeaders.add("X-Voca-Credits", "0")
                    ex.sendResponseHeaders(200, 0)
                    ex.responseBody.use { it.write(byteArrayOf(1, 2, 3, 4)) }
                }
                "/v1/speech/assess" -> respondJson(ex, 200, """{"accuracy":90.0,"total":90.0,"issues":[],"credits":0}""")
                "/v1/chat/completions" -> {
                    val req = json.parseToJsonElement(ex.requestBody.readBytes().toString(Charsets.UTF_8)).jsonObject
                    if (req["stream"]?.jsonPrimitive?.content == "true") {
                        ex.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
                        ex.sendResponseHeaders(200, 0)
                        ex.responseBody.use {
                            it.write("data: {\"choices\":[{\"delta\":{\"content\":\"Hi!\"}}]}\n\ndata: [DONE]\n\n: voca-credits=0\n\n".toByteArray())
                        }
                    } else {
                        respondJson(ex, 200, """{"choices":[{"message":{"content":"你好"}}]}""")
                    }
                }
                else -> respondJson(ex, 404, """{"error":{"code":"not_found","message":"nope"}}""")
            }
        }) { baseUrl ->
            val turnId = "user-turn-42"
            val hosted = HostedSettings(enabled = true, baseUrl = baseUrl, sessionToken = "tok-turn")

            HostedSpeechTranscriber(baseUrl, "tok-turn", httpClient, turnId = turnId)
                .transcribe(RecordedAudio(ByteArray(3_200)))
            HostedSpeechSynthesizer(baseUrl, "tok-turn", HostedVoiceCatalog.DefaultId, httpClient, turnId = turnId)
                .synthesize("Hi there.") {}
            HostedSpeechAssessor(baseUrl, "tok-turn", httpClient, turnId = turnId)
                .assess(ByteArray(3_200), "Hello", "en-US")
            val turnEngine = hostedTurnAnalyzer(hosted, httpClient, turnId = turnId)
            turnEngine.streamReply("Be concise.", listOf(DialogueMessage("user", "Hello"))) {}
            turnEngine.translate("Hi!")

            // 未绑定轮次的独立请求不得携带 X-Voca-Turn-Id。
            hostedTurnAnalyzer(hosted, httpClient).translate("Standalone")

            assertEquals(
                listOf(
                    "/v1/speech/transcribe" to turnId,
                    "/v1/speech/synthesize" to turnId,
                    "/v1/speech/assess" to turnId,
                    "/v1/chat/completions" to turnId,
                    "/v1/chat/completions" to turnId,
                    "/v1/chat/completions" to null,
                ),
                turnHeaders,
            )
        }
    }

    @Test
    fun `hostedTurnAnalyzer 使用百万级真实窗口，超过 128000 字符的长历史完整送达`() = runBlocking {
        var sentMessages = 0
        withServer({ ex ->
            val raw = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val parsed = Json.parseToJsonElement(raw).jsonObject
            sentMessages = parsed["messages"]!!.jsonArray.size
            ex.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.use {
                it.write("data: {\"choices\":[{\"delta\":{\"content\":\"Got it.\"}}]}\n\ndata: [DONE]\n\n".toByteArray())
            }
        }) { baseUrl ->
            val hosted = HostedSettings(enabled = true, baseUrl = baseUrl, sessionToken = "tok-ctx")
            val hugeHistory = (1..20).map { i ->
                DialogueMessage(if (i % 2 == 1) "user" else "assistant", "T$i:" + "a".repeat(10_000))
            }
            val engine = hostedTurnAnalyzer(hosted, httpClient)
            val outcome = engine.streamReply("System prompt.", hugeHistory) {}
            assertEquals(DialogueOutcome.Done("Got it."), outcome)
            // 1 条 system + 20 条历史全部保留，不再被旧 128000 字符兜底截断。
            assertEquals(21, sentMessages)
        }
    }

    private data class CapturedRequest(
        val method: String,
        val path: String,
        val query: String,
        val auth: String?,
        val contentType: String?,
        val idempotencyKey: String?,
        val requestId: String?,
        val body: String,
    )

    private suspend fun withServer(
        handler: (HttpExchange) -> Unit,
        block: suspend (baseUrl: String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/") { ex ->
            try {
                handler(ex)
            } catch (t: Throwable) {
                runCatching {
                    val bytes = """{"error":{"code":"test_err","message":"${t.message}"}}""".toByteArray()
                    ex.sendResponseHeaders(500, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private fun respondJson(ex: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
        }.toMap()
    }
}
