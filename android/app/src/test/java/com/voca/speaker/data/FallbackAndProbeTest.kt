package com.voca.speaker.data

import com.voca.speaker.data.analysis.AnalysisOutcome
import com.voca.speaker.data.analysis.DialogueMessage
import com.voca.speaker.data.analysis.DialogueOutcome
import com.voca.speaker.data.analysis.TurnAnalysis
import com.voca.speaker.data.analysis.TurnAnalyzer
import com.voca.speaker.data.assessor.AssessFailure
import com.voca.speaker.data.assessor.AssessOutcome
import com.voca.speaker.data.assessor.AssessResult
import com.voca.speaker.data.assessor.SpeechAssessor
import com.voca.speaker.data.hosted.HostedAccountClient
import com.voca.speaker.data.hosted.HostedResult
import com.voca.speaker.data.net.VocaNet
import com.voca.speaker.data.speech.RecordedAudio
import com.voca.speaker.data.speech.SpeechSynthesizer
import com.voca.speaker.data.speech.SpeechTranscriber
import com.voca.speaker.data.speech.SpeechTranscriberFactory
import com.voca.speaker.data.speech.StreamingTtsSession
import com.voca.speaker.data.speech.TranscribeOutcome
import com.voca.speaker.data.speech.TtsResult
import com.voca.speaker.domain.AsrSettings
import com.voca.speaker.domain.AsrVendor
import com.voca.speaker.domain.GrammarReview
import com.voca.speaker.domain.Review
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FallbackAndProbeTest {

    @Test
    fun `FallbackSpeechTranscriber 主路失败自动回退，空语音与取消绝不回退`() = runBlocking {
        val logs = CopyOnWriteArrayList<String>()
        val sink = DiagSink { level, tag, line ->
            if (level == DiagLevel.WARN && tag == "ASR") logs += line
        }
        DiagLog.addSink(sink)
        try {
            val backupCalls = AtomicInteger(0)
            val fallback = FallbackSpeechTranscriber(
                listOf(
                    "qwen" to fakeTranscriber { TranscribeOutcome.Failed("语音识别：额度已用完，请充值") },
                    "openai" to fakeTranscriber {
                        backupCalls.incrementAndGet()
                        TranscribeOutcome.Done("Hello from backup")
                    },
                ),
            )
            val audio = RecordedAudio(pcm16k = ByteArray(640))
            assertEquals(TranscribeOutcome.Done("Hello from backup"), fallback.transcribe(audio))
            assertEquals(1, backupCalls.get())
            assertTrue(logs.any { it.contains("fallback from=qwen to=openai") })

            val emptyBackupCalls = AtomicInteger(0)
            val silentFallback = FallbackSpeechTranscriber(
                listOf(
                    "qwen" to fakeTranscriber { TranscribeOutcome.Empty },
                    "openai" to fakeTranscriber {
                        emptyBackupCalls.incrementAndGet()
                        TranscribeOutcome.Done("should not run")
                    },
                ),
            )
            assertEquals(TranscribeOutcome.Empty, silentFallback.transcribe(audio))
            assertEquals(0, emptyBackupCalls.get())

            val cancelBackupCalls = AtomicInteger(0)
            val cancellingFallback = FallbackSpeechTranscriber(
                listOf(
                    "qwen" to fakeTranscriber { throw CancellationException("user aborted") },
                    "openai" to fakeTranscriber {
                        cancelBackupCalls.incrementAndGet()
                        TranscribeOutcome.Done("should not run")
                    },
                ),
            )
            try {
                cancellingFallback.transcribe(audio)
                fail("expected CancellationException")
            } catch (_: CancellationException) {
                assertEquals(0, cancelBackupCalls.get())
            }

            val ioBackupCalls = AtomicInteger(0)
            val ioFallback = FallbackSpeechTranscriber(
                listOf(
                    "qwen" to fakeTranscriber { throw IOException("socket reset") },
                    "doubao" to fakeTranscriber {
                        ioBackupCalls.incrementAndGet()
                        TranscribeOutcome.Done("Recovered after IO")
                    },
                ),
            )
            assertEquals(TranscribeOutcome.Done("Recovered after IO"), ioFallback.transcribe(audio))
            assertEquals(1, ioBackupCalls.get())

            assertEquals(
                TranscribeOutcome.Failed(ProviderFault.ASR_FAILED),
                FallbackSpeechTranscriber(emptyList()).transcribe(audio),
            )
        } finally {
            DiagLog.removeSink(sink)
        }
    }

    @Test
    fun `FallbackTurnAnalyzer 吐字前失败可回退，吐字后绝不半句切模型`() = runBlocking {
        val logs = CopyOnWriteArrayList<String>()
        val sink = DiagSink { level, tag, line ->
            if (level == DiagLevel.WARN && tag == "LLM") logs += line
        }
        DiagLog.addSink(sink)
        try {
            val backupCalls = AtomicInteger(0)
            val preDeltaFallback = FallbackTurnAnalyzer(
                listOf(
                    "deepseek" to fakeAnalyzer(
                        onStream = { _, _, _ -> DialogueOutcome.Failed("对话模型：请求太频繁，请稍后重试") },
                    ),
                    "openai" to fakeAnalyzer(
                        onStream = { _, _, onDelta ->
                            backupCalls.incrementAndGet()
                            onDelta("Hi ")
                            onDelta("there!")
                            DialogueOutcome.Done("Hi there!")
                        },
                    ),
                ),
            )
            val received = mutableListOf<String>()
            val outcome = preDeltaFallback.streamReply(
                systemPrompt = "Be concise.",
                history = listOf(DialogueMessage("user", "Hello")),
            ) { received += it }
            assertEquals(DialogueOutcome.Done("Hi there!"), outcome)
            assertEquals(listOf("Hi ", "there!"), received)
            assertEquals(1, backupCalls.get())
            assertTrue(logs.any { it.contains("fallback op=streamReply from=deepseek to=openai") })

            val midStreamBackupCalls = AtomicInteger(0)
            val midStreamFallback = FallbackTurnAnalyzer(
                listOf(
                    "deepseek" to fakeAnalyzer(
                        onStream = { _, _, onDelta ->
                            onDelta("Partial ")
                            DialogueOutcome.Failed("对话服务异常，请稍后重试")
                        },
                    ),
                    "openai" to fakeAnalyzer(
                        onStream = { _, _, onDelta ->
                            midStreamBackupCalls.incrementAndGet()
                            onDelta("Should never append")
                            DialogueOutcome.Done("Should never append")
                        },
                    ),
                ),
            )
            val partial = mutableListOf<String>()
            val midOutcome = midStreamFallback.streamReply(
                systemPrompt = "Be concise.",
                history = listOf(DialogueMessage("user", "Hello")),
            ) { partial += it }
            assertEquals(DialogueOutcome.Failed("对话服务异常，请稍后重试"), midOutcome)
            assertEquals(listOf("Partial "), partial)
            assertEquals(0, midStreamBackupCalls.get())

            val cancelBackupCalls = AtomicInteger(0)
            val cancelFallback = FallbackTurnAnalyzer(
                listOf(
                    "deepseek" to fakeAnalyzer(
                        onStream = { _, _, _ -> throw CancellationException("cancelled") },
                    ),
                    "openai" to fakeAnalyzer(
                        onStream = { _, _, _ ->
                            cancelBackupCalls.incrementAndGet()
                            DialogueOutcome.Done("never")
                        },
                    ),
                ),
            )
            try {
                cancelFallback.streamReply("Be concise.", listOf(DialogueMessage("user", "Hi"))) {}
                fail("expected CancellationException")
            } catch (_: CancellationException) {
                assertEquals(0, cancelBackupCalls.get())
            }
        } finally {
            DiagLog.removeSink(sink)
        }
    }

    @Test
    fun `FallbackTurnAnalyzer 非流式分析、译文、取名与记忆均按序回退并传播取消`() = runBlocking {
        val sampleAnalysis = TurnAnalysis(
            review = Review(
                original = "I go yesterday.",
                grammar = GrammarReview(score = 72, note = "过去时应使用 went。"),
                pronunciation = null,
                rewrites = emptyList(),
            ),
            vocab = emptyList(),
        )
        val fallback = FallbackTurnAnalyzer(
            listOf(
                "primary" to fakeAnalyzer(
                    onAnalyze = { _, _, _ -> AnalysisOutcome.Failed("服务异常，请稍后重试") },
                    onTranslate = { null },
                    onName = { "   " },
                    onMemorize = { _, _ -> throw IOException("timeout") },
                ),
                "secondary" to fakeAnalyzer(
                    onAnalyze = { _, _, _ -> AnalysisOutcome.Done(sampleAnalysis) },
                    onTranslate = { "我昨天去了。" },
                    onName = { "周末出行" },
                    onMemorize = { _, _ -> "正在练习过去时表达。" },
                ),
            ),
        )

        assertEquals(AnalysisOutcome.Done(sampleAnalysis), fallback.analyzeOutcome("I go yesterday.", "turn-1"))
        assertEquals(sampleAnalysis, fallback.analyze("I go yesterday.", "turn-1"))
        assertEquals("我昨天去了。", fallback.translate("I went yesterday."))
        assertEquals("周末出行", fallback.name("User: I went out."))
        assertEquals("正在练习过去时表达。", fallback.memorize("old", "new material"))

        val secondTranslateCalls = AtomicInteger(0)
        val cancelling = FallbackTurnAnalyzer(
            listOf(
                "primary" to fakeAnalyzer(onTranslate = { throw CancellationException("abort") }),
                "secondary" to fakeAnalyzer(
                    onTranslate = {
                        secondTranslateCalls.incrementAndGet()
                        "never"
                    },
                ),
            ),
        )
        try {
            cancelling.translate("Hello")
            fail("expected CancellationException")
        } catch (_: CancellationException) {
            assertEquals(0, secondTranslateCalls.get())
        }
    }

    @Test
    fun `FallbackSpeechSynthesizer 单句与流式在出声前自动回退，出声后绝不切音色`() = runBlocking {
        val logs = CopyOnWriteArrayList<String>()
        val sink = DiagSink { level, tag, line ->
            if (level == DiagLevel.WARN && tag == "TTS") logs += line
        }
        DiagLog.addSink(sink)
        try {
            val backupSynthCalls = AtomicInteger(0)
            val ttsFallback = FallbackSpeechSynthesizer(
                listOf(
                    "qwen" to fakeSynthesizer(
                        onSynthesize = { _, _ -> TtsResult.Failed("语音合成：额度已用完，请充值") },
                    ),
                    "doubao" to fakeSynthesizer(
                        onSynthesize = { _, onAudio ->
                            backupSynthCalls.incrementAndGet()
                            onAudio(byteArrayOf(1, 2, 3, 4))
                            TtsResult.Done
                        },
                    ),
                ),
            )
            val synthChunks = mutableListOf<ByteArray>()
            assertEquals(TtsResult.Done, ttsFallback.synthesize("Hello!") { synthChunks += it })
            assertEquals(1, backupSynthCalls.get())
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), synthChunks.single())
            assertTrue(logs.any { it.contains("fallback op=synthesize from=qwen to=doubao") })

            val midAudioBackupCalls = AtomicInteger(0)
            val midAudioFallback = FallbackSpeechSynthesizer(
                listOf(
                    "qwen" to fakeSynthesizer(
                        onSynthesize = { _, onAudio ->
                            onAudio(byteArrayOf(9, 8))
                            TtsResult.Failed("语音合成连接中断，请重试")
                        },
                    ),
                    "doubao" to fakeSynthesizer(
                        onSynthesize = { _, onAudio ->
                            midAudioBackupCalls.incrementAndGet()
                            onAudio(byteArrayOf(7, 6))
                            TtsResult.Done
                        },
                    ),
                ),
            )
            val midChunks = mutableListOf<ByteArray>()
            assertEquals(
                TtsResult.Failed("语音合成连接中断，请重试"),
                midAudioFallback.synthesize("Hello!") { midChunks += it },
            )
            assertEquals(0, midAudioBackupCalls.get())
            assertArrayEquals(byteArrayOf(9, 8), midChunks.single())

            // 流式会话：主路未出声即失败，finish 时用完整缓冲文本无缝走备用合成。
            var backupText = ""
            val streamFallback = FallbackSpeechSynthesizer(
                listOf(
                    "qwen" to fakeSynthesizer(
                        onOpenStream = { _ ->
                            object : StreamingTtsSession {
                                override suspend fun pushText(delta: String) = Unit
                                override suspend fun finish(): TtsResult = TtsResult.Failed("语音合成未连通，请检查网络")
                                override fun cancel() = Unit
                            }
                        },
                    ),
                    "azure" to fakeSynthesizer(
                        onSynthesize = { text, onAudio ->
                            backupText = text
                            onAudio(byteArrayOf(10, 20, 30, 40))
                            TtsResult.Done
                        },
                    ),
                ),
            )
            val streamChunks = mutableListOf<ByteArray>()
            val streamSession = streamFallback.openStream { streamChunks += it }
            streamSession.pushText("Good ")
            streamSession.pushText("morning!")
            assertEquals(TtsResult.Done, streamSession.finish())
            assertEquals("Good morning!", backupText)
            assertArrayEquals(byteArrayOf(10, 20, 30, 40), streamChunks.single())
            assertTrue(logs.any { it.contains("fallback op=openStream from=qwen to=azure") })

            // 流式会话：主路已吐出首块音频后再失败，绝不触发备用重播。
            val streamMidBackupCalls = AtomicInteger(0)
            val streamMidFallback = FallbackSpeechSynthesizer(
                listOf(
                    "qwen" to fakeSynthesizer(
                        onOpenStream = { onAudio ->
                            object : StreamingTtsSession {
                                override suspend fun pushText(delta: String) {
                                    onAudio(byteArrayOf(5, 6))
                                }

                                override suspend fun finish(): TtsResult = TtsResult.Failed("语音合成连接中断，请重试")
                                override fun cancel() = Unit
                            }
                        },
                    ),
                    "azure" to fakeSynthesizer(
                        onSynthesize = { _, _ ->
                            streamMidBackupCalls.incrementAndGet()
                            TtsResult.Done
                        },
                    ),
                ),
            )
            val streamMidChunks = mutableListOf<ByteArray>()
            val midSession = streamMidFallback.openStream { streamMidChunks += it }
            midSession.pushText("Already playing.")
            assertEquals(TtsResult.Failed("语音合成连接中断，请重试"), midSession.finish())
            assertEquals(0, streamMidBackupCalls.get())
            assertArrayEquals(byteArrayOf(5, 6), streamMidChunks.single())
        } finally {
            DiagLog.removeSink(sink)
        }
    }

    @Test
    fun `FallbackSpeechSynthesizer 流式回退期间调用 cancel 会中止在途合成`() = runBlocking {
        val fallbackStarted = CountDownLatch(1)
        val fallbackCancelled = AtomicBoolean(false)
        val synth = FallbackSpeechSynthesizer(
            listOf(
                "primary" to fakeSynthesizer(
                    onOpenStream = { _ ->
                        object : StreamingTtsSession {
                            override suspend fun pushText(delta: String) = Unit
                            override suspend fun finish(): TtsResult = TtsResult.Failed("语音合成未连通，请检查网络")
                            override fun cancel() = Unit
                        }
                    },
                ),
                "backup" to fakeSynthesizer(
                    onSynthesize = { _, _ ->
                        fallbackStarted.countDown()
                        try {
                            delay(10_000L)
                            TtsResult.Done
                        } catch (e: CancellationException) {
                            fallbackCancelled.set(true)
                            throw e
                        }
                    },
                ),
            ),
        )
        val session = synth.openStream {}
        session.pushText("Cancel during fallback.")
        val finishDeferred = async(Dispatchers.IO) { session.finish() }
        assertTrue(fallbackStarted.await(3, TimeUnit.SECONDS))
        session.cancel()
        assertEquals(TtsResult.Done, finishDeferred.await())
        assertTrue(fallbackCancelled.get())
    }

    @Test
    fun `ProviderProbe 覆盖四路空配置、正常响应、静音通过、失败提示与超时`() = runBlocking {
        // ASR
        assertEquals(ProbeResult.Failed("请先配置语音识别"), ProviderProbe.probeAsr(null))
        var capturedAudio: RecordedAudio? = null
        val asrDone = ProviderProbe.probeAsr(
            fakeTranscriber { audio ->
                capturedAudio = audio
                TranscribeOutcome.Done("ok")
            },
        )
        assertTrue(asrDone is ProbeResult.Ok)
        assertTrue((asrDone as ProbeResult.Ok).latencyMs >= 0L)
        assertEquals(ProviderProbe.PROBE_PCM_BYTES, capturedAudio?.pcm16k?.size)
        assertNull(capturedAudio?.oggOpus)

        val asrEmpty = ProviderProbe.probeAsr(fakeTranscriber { TranscribeOutcome.Empty })
        assertTrue(asrEmpty is ProbeResult.Ok)
        assertEquals(
            ProbeResult.Failed("语音识别：apikey 无效，请在设置中检查"),
            ProviderProbe.probeAsr(fakeTranscriber { TranscribeOutcome.Failed("语音识别：apikey 无效，请在设置中检查") }),
        )
        assertEquals(
            ProbeResult.Failed(ProviderFault.ASR_TIMEOUT),
            ProviderProbe.probeAsr(fakeTranscriber { delay(2_000L); TranscribeOutcome.Empty }, timeoutMs = 40L),
        )

        // Text
        assertEquals(ProbeResult.Failed("请先配置对话模型"), ProviderProbe.probeText(null))
        val textOk = ProviderProbe.probeText(
            fakeAnalyzer(onStream = { _, _, _ -> DialogueOutcome.Done("OK") }),
        )
        assertTrue(textOk is ProbeResult.Ok)
        assertEquals(
            ProbeResult.Failed("对话模型未返回内容"),
            ProviderProbe.probeText(fakeAnalyzer(onStream = { _, _, _ -> DialogueOutcome.Done("   ") })),
        )
        assertEquals(
            ProbeResult.Failed("对话模型：apikey 无效，请在设置中检查"),
            ProviderProbe.probeText(
                fakeAnalyzer(onStream = { _, _, _ -> DialogueOutcome.Failed("对话模型：apikey 无效，请在设置中检查") }),
            ),
        )
        assertEquals(
            ProbeResult.Failed("对话模型响应超时，请稍后重试"),
            ProviderProbe.probeText(
                fakeAnalyzer(onStream = { _, _, _ -> delay(2_000L); DialogueOutcome.Done("OK") }),
                timeoutMs = 40L,
            ),
        )

        // TTS
        assertEquals(ProbeResult.Failed("请先配置语音合成"), ProviderProbe.probeTts(null))
        val ttsOk = ProviderProbe.probeTts(
            fakeSynthesizer(
                onSynthesize = { _, onAudio ->
                    onAudio(ByteArray(320))
                    TtsResult.Done
                },
            ),
        )
        assertTrue(ttsOk is ProbeResult.Ok)
        assertEquals(
            ProbeResult.Failed("语音合成未返回音频"),
            ProviderProbe.probeTts(fakeSynthesizer(onSynthesize = { _, _ -> TtsResult.Done })),
        )
        assertEquals(
            ProbeResult.Failed("语音合成：apikey 无效，请在设置中检查"),
            ProviderProbe.probeTts(
                fakeSynthesizer(onSynthesize = { _, _ -> TtsResult.Failed("语音合成：apikey 无效，请在设置中检查") }),
            ),
        )
        assertEquals(
            ProbeResult.Failed(ProviderFault.TTS_TIMEOUT),
            ProviderProbe.probeTts(
                fakeSynthesizer(onSynthesize = { _, _ -> delay(2_000L); TtsResult.Done }),
                timeoutMs = 40L,
            ),
        )

        // Assessor
        assertEquals(ProbeResult.Failed("请先选择发音评测"), ProviderProbe.probeAssessor(null))
        var capturedPcmLen = 0
        var capturedRef: String? = null
        var capturedLocale: String? = null
        val assessScored = ProviderProbe.probeAssessor(
            fakeAssessor { pcm, ref, locale ->
                capturedPcmLen = pcm.size
                capturedRef = ref
                capturedLocale = locale
                AssessOutcome.Scored(AssessResult(total = 88.0))
            },
        )
        assertTrue(assessScored is ProbeResult.Ok)
        assertEquals(ProviderProbe.PROBE_PCM_BYTES, capturedPcmLen)
        assertEquals("Hi", capturedRef)
        assertEquals("en-US", capturedLocale)

        val assessSilentAccepted = ProviderProbe.probeAssessor(
            fakeAssessor { _, _, _ -> AssessOutcome.Failed(AssessFailure.Audio) },
        )
        assertTrue("静音探针仅返回 Audio 失败应视为鉴权与连通正常", assessSilentAccepted is ProbeResult.Ok)
        assertEquals(
            ProbeResult.Failed(AssessFailure.Key.notice),
            ProviderProbe.probeAssessor(fakeAssessor { _, _, _ -> AssessOutcome.Failed(AssessFailure.Key) }),
        )
        assertEquals(
            ProbeResult.Failed(AssessFailure.Quota.notice),
            ProviderProbe.probeAssessor(fakeAssessor { _, _, _ -> AssessOutcome.Failed(AssessFailure.Quota) }),
        )
        assertEquals(
            ProbeResult.Failed(AssessFailure.Offline.notice),
            ProviderProbe.probeAssessor(
                fakeAssessor { _, _, _ -> delay(2_000L); AssessOutcome.Failed(AssessFailure.Audio) },
                timeoutMs = 40L,
            ),
        )

        // 调用方主动取消必须向上传播，不能被探针吞成普通失败。
        val entered = CountDownLatch(1)
        val probeCancelled = AtomicBoolean(false)
        val job = launch(Dispatchers.IO) {
            try {
                ProviderProbe.probeAsr(
                    fakeTranscriber {
                        entered.countDown()
                        delay(10_000L)
                        TranscribeOutcome.Empty
                    },
                )
            } catch (e: CancellationException) {
                probeCancelled.set(true)
                throw e
            }
        }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        job.cancel()
        job.join()
        assertTrue(probeCancelled.get())
    }

    @Test
    fun `HostedAccountClient 仅对幂等 fetchAccount 在瞬态 IO 异常时重试一次，变更接口绝不重试`() = runBlocking {
        val fetchAttempts = AtomicInteger(0)
        val retryClient = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val count = fetchAttempts.incrementAndGet()
                    if (count == 1) throw IOException("transient connection reset")
                    jsonResponse(
                        chain = chain,
                        code = 200,
                        body = """{"account":{"id":"u_1","email":"u@test.com","credits":500,"estimated_turns":20,"estimated_minutes":18}}""",
                    )
                },
            )
            .build()
        val accountClient = HostedAccountClient(retryClient)
        val ok = accountClient.fetchAccount("https://hosted.example.com", "tok_live")
        assertTrue(ok is HostedResult.Ok)
        assertEquals(2, fetchAttempts.get())
        assertEquals(500L, (ok as HostedResult.Ok).value.account.credits)

        val exhaustedFetchAttempts = AtomicInteger(0)
        val exhaustedClient = HostedAccountClient(
            OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor {
                        exhaustedFetchAttempts.incrementAndGet()
                        throw IOException("still offline")
                    },
                )
                .build(),
        )
        val failedFetch = exhaustedClient.fetchAccount("https://hosted.example.com", "tok_live")
        assertEquals(HostedResult.Failed("network", ProviderFault.HOSTED_NETWORK_FAILED), failedFetch)
        assertEquals(2, exhaustedFetchAttempts.get())

        val unauthAttempts = AtomicInteger(0)
        val unauthClient = HostedAccountClient(
            OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        unauthAttempts.incrementAndGet()
                        jsonResponse(chain, 401, """{"error":{"code":"unauthorized","message":"expired"}}""")
                    },
                )
                .build(),
        )
        val unauth = unauthClient.fetchAccount("https://hosted.example.com", "tok_expired")
        assertTrue(unauth is HostedResult.Failed)
        assertEquals(1, unauthAttempts.get())

        val mutationAttempts = AtomicInteger(0)
        val failingMutationClient = HostedAccountClient(
            OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor {
                        mutationAttempts.incrementAndGet()
                        throw IOException("socket closed")
                    },
                )
                .build(),
        )
        assertTrue(failingMutationClient.redeemCode("https://hosted.example.com", "tok", "CODE-1") is HostedResult.Failed)
        assertEquals(1, mutationAttempts.get())
        assertTrue(failingMutationClient.sendEmailOtp("https://hosted.example.com", "u@test.com") is HostedResult.Failed)
        assertEquals(2, mutationAttempts.get())
        assertTrue(failingMutationClient.verifyEmailOtp("https://hosted.example.com", "u@test.com", "123456") is HostedResult.Failed)
        assertEquals(3, mutationAttempts.get())
        assertTrue(failingMutationClient.deleteAccount("https://hosted.example.com", "tok") is HostedResult.Failed)
        assertEquals(4, mutationAttempts.get())
    }

    @Test
    fun `单次 REST 语音识别在 502_503_504 与 IO 异常时自动重试一次，鉴权错误绝不重试`() = runBlocking {
        val audio = RecordedAudio(pcm16k = ByteArray(640))

        // Qwen: 503 -> 200
        val qwen503Attempts = AtomicInteger(0)
        val qwen503 = SpeechTranscriberFactory.create(
            AsrSettings(qwenApiKey = "sk-qwen").select(AsrVendor.Qwen),
            clientWith { chain ->
                if (qwen503Attempts.incrementAndGet() == 1) {
                    jsonResponse(chain, 503, """{"message":"upstream unavailable"}""")
                } else {
                    jsonResponse(chain, 200, """{"output":{"text":"Qwen recovered"}}""")
                }
            },
        )!!
        assertEquals(TranscribeOutcome.Done("Qwen recovered"), qwen503.transcribe(audio))
        assertEquals(2, qwen503Attempts.get())

        // Qwen: IOException -> 200
        val qwenIoAttempts = AtomicInteger(0)
        val qwenIo = SpeechTranscriberFactory.create(
            AsrSettings(qwenApiKey = "sk-qwen").select(AsrVendor.Qwen),
            clientWith { chain ->
                if (qwenIoAttempts.incrementAndGet() == 1) throw IOException("eof")
                jsonResponse(chain, 200, """{"output":{"text":"Qwen IO recovered"}}""")
            },
        )!!
        assertEquals(TranscribeOutcome.Done("Qwen IO recovered"), qwenIo.transcribe(audio))
        assertEquals(2, qwenIoAttempts.get())

        // Qwen: 连续两次 503 耗尽重试后返回归类失败且不泄漏异常
        val qwenExhaustedAttempts = AtomicInteger(0)
        val qwenExhausted = SpeechTranscriberFactory.create(
            AsrSettings(qwenApiKey = "sk-qwen").select(AsrVendor.Qwen),
            clientWith { chain ->
                qwenExhaustedAttempts.incrementAndGet()
                jsonResponse(chain, 503, """{"message":"upstream down"}""")
            },
        )!!
        assertEquals(TranscribeOutcome.Failed(ProviderFault.ASR_FAILED), qwenExhausted.transcribe(audio))
        assertEquals(2, qwenExhaustedAttempts.get())

        // Qwen: 401 -> 不重试
        val qwen401Attempts = AtomicInteger(0)
        val qwen401 = SpeechTranscriberFactory.create(
            AsrSettings(qwenApiKey = "sk-bad").select(AsrVendor.Qwen),
            clientWith { chain ->
                qwen401Attempts.incrementAndGet()
                jsonResponse(chain, 401, """{"message":"unauthorized"}""")
            },
        )!!
        assertEquals(TranscribeOutcome.Failed("语音识别：${ProviderFault.Key}"), qwen401.transcribe(audio))
        assertEquals(1, qwen401Attempts.get())

        // Doubao: 502 -> 200
        val doubaoAttempts = AtomicInteger(0)
        val doubao = SpeechTranscriberFactory.create(
            AsrSettings(doubaoApiKey = "db-key").select(AsrVendor.Doubao),
            clientWith { chain ->
                if (doubaoAttempts.incrementAndGet() == 1) {
                    jsonResponse(chain, 502, """{"message":"bad gateway"}""")
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("X-Api-Status-Code", "20000000")
                        .body("""{"result":{"text":"Doubao recovered"}}""".toResponseBody(VocaNet.JSON_MEDIA_TYPE))
                        .build()
                }
            },
        )!!
        assertEquals(TranscribeOutcome.Done("Doubao recovered"), doubao.transcribe(audio))
        assertEquals(2, doubaoAttempts.get())

        // Gemini: 504 -> 200
        val geminiAttempts = AtomicInteger(0)
        val gemini = SpeechTranscriberFactory.create(
            AsrSettings(geminiKey = "AIza-test").select(AsrVendor.Gemini),
            clientWith { chain ->
                if (geminiAttempts.incrementAndGet() == 1) {
                    jsonResponse(chain, 504, """{"error":{"message":"gateway timeout"}}""")
                } else {
                    jsonResponse(
                        chain,
                        200,
                        """{"candidates":[{"content":{"parts":[{"audioTranscription":{"text":"Gemini recovered"}}]}}]}""",
                    )
                }
            },
        )!!
        assertEquals(TranscribeOutcome.Done("Gemini recovered"), gemini.transcribe(audio))
        assertEquals(2, geminiAttempts.get())

        // OpenAI: 503 -> 200
        val openAiAttempts = AtomicInteger(0)
        val openAi = SpeechTranscriberFactory.create(
            AsrSettings(openAiKey = "sk-openai").select(AsrVendor.OpenAi),
            clientWith { chain ->
                if (openAiAttempts.incrementAndGet() == 1) {
                    jsonResponse(chain, 503, """{"error":{"message":"overloaded"}}""")
                } else {
                    jsonResponse(chain, 200, """{"text":"OpenAI recovered"}""")
                }
            },
        )!!
        assertEquals(TranscribeOutcome.Done("OpenAI recovered"), openAi.transcribe(audio))
        assertEquals(2, openAiAttempts.get())
    }

    private fun clientWith(block: (Interceptor.Chain) -> Response): OkHttpClient =
        OkHttpClient.Builder().addInterceptor(Interceptor(block)).build()

    private fun jsonResponse(chain: Interceptor.Chain, code: Int, body: String): Response =
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(body.toResponseBody(VocaNet.JSON_MEDIA_TYPE))
            .build()

    private fun fakeTranscriber(block: suspend (RecordedAudio) -> TranscribeOutcome): SpeechTranscriber =
        object : SpeechTranscriber {
            override suspend fun transcribe(audio: RecordedAudio): TranscribeOutcome = block(audio)
        }

    private fun fakeAnalyzer(
        onStream: suspend (String, List<DialogueMessage>, suspend (String) -> Unit) -> DialogueOutcome =
            { _, _, _ -> DialogueOutcome.Failed("unused") },
        onAnalyze: suspend (String, String, String?) -> AnalysisOutcome =
            { _, _, _ -> AnalysisOutcome.Failed("unused") },
        onTranslate: suspend (String) -> String? = { null },
        onName: suspend (String) -> String? = { null },
        onMemorize: suspend (String, String) -> String? = { _, _ -> null },
    ): TurnAnalyzer = object : TurnAnalyzer {
        override suspend fun streamReply(
            systemPrompt: String,
            history: List<DialogueMessage>,
            onDelta: suspend (String) -> Unit,
        ): DialogueOutcome = onStream(systemPrompt, history, onDelta)

        override suspend fun analyze(text: String, turnId: String, context: String?): TurnAnalysis? =
            (onAnalyze(text, turnId, context) as? AnalysisOutcome.Done)?.analysis

        override suspend fun analyzeOutcome(text: String, turnId: String, context: String?): AnalysisOutcome =
            onAnalyze(text, turnId, context)

        override suspend fun translate(text: String): String? = onTranslate(text)

        override suspend fun name(transcript: String): String? = onName(transcript)

        override suspend fun memorize(memory: String, material: String): String? = onMemorize(memory, material)
    }

    private fun fakeSynthesizer(
        onSynthesize: suspend (String, (ByteArray) -> Unit) -> TtsResult = { _, _ -> TtsResult.Done },
        onOpenStream: ((ByteArray) -> Unit) -> StreamingTtsSession = { onAudio ->
            object : StreamingTtsSession {
                private val buffer = StringBuilder()
                override suspend fun pushText(delta: String) {
                    buffer.append(delta)
                }

                override suspend fun finish(): TtsResult = onSynthesize(buffer.toString(), onAudio)
                override fun cancel() = Unit
            }
        },
    ): SpeechSynthesizer = object : SpeechSynthesizer {
        override fun openStream(onAudio: (ByteArray) -> Unit): StreamingTtsSession = onOpenStream(onAudio)
        override suspend fun synthesize(text: String, onAudio: (ByteArray) -> Unit): TtsResult =
            onSynthesize(text, onAudio)
    }

    private fun fakeAssessor(
        block: suspend (ByteArray, String?, String) -> AssessOutcome,
    ): SpeechAssessor = object : SpeechAssessor {
        override val requiresReferenceText: Boolean = false
        override val maxAudioMillis: Int = 30_000
        override suspend fun assess(pcm16k: ByteArray, referenceText: String?, locale: String): AssessOutcome =
            block(pcm16k, referenceText, locale)
    }
}
