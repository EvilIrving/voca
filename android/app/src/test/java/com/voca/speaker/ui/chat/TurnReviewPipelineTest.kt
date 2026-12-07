package com.voca.speaker.ui.chat

import com.voca.speaker.data.analysis.AnalysisOutcome
import com.voca.speaker.data.analysis.TurnAnalysis
import com.voca.speaker.data.analysis.TurnAnalyzer
import com.voca.speaker.data.assessor.AssessFailure
import com.voca.speaker.data.assessor.AssessOutcome
import com.voca.speaker.data.assessor.AssessResult
import com.voca.speaker.data.assessor.SpeechAssessor
import com.voca.speaker.domain.GrammarReview
import com.voca.speaker.domain.PhonemeIssue
import com.voca.speaker.domain.Review
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.Turn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 评测协调器与按轮音频池的验收：
 * 语法分析与发音评测真正并发启动（相互栅栏验证，串行必死锁）；
 * 上下文透传上一句助手提问；按 turnId 保留音频供重试复用；发音失败不阻断语法结果。
 */
class TurnReviewPipelineTest {

    @Test
    fun `语法分析与发音评测并发启动并汇合双分`() = runBlocking {
        val analysisStarted = CompletableDeferred<Unit>()
        val pronStarted = CompletableDeferred<Unit>()
        var seenContext: String? = null

        val analyzer = object : StubAnalyzer() {
            override suspend fun analyzeOutcome(text: String, turnId: String, context: String?): AnalysisOutcome {
                seenContext = context
                analysisStarted.complete(Unit)
                withTimeout(1_000) { pronStarted.await() }
                return AnalysisOutcome.Done(
                    TurnAnalysis(
                        review = Review(text, GrammarReview(86, "自然"), null, emptyList()),
                        vocab = emptyList(),
                    ),
                )
            }
        }
        val assessor = object : SpeechAssessor {
            override val requiresReferenceText = false
            override val maxAudioMillis = 30_000
            override suspend fun assess(pcm16k: ByteArray, referenceText: String?, locale: String): AssessOutcome {
                pronStarted.complete(Unit)
                withTimeout(1_000) { analysisStarted.await() }
                return AssessOutcome.Scored(AssessResult(accuracy = 90.0, fluency = 84.0, total = 88.0))
            }
        }

        val outcome = evaluateTurn(
            analyzer = analyzer,
            assessor = assessor,
            turnId = "u-2",
            text = "Yes, I went hiking yesterday.",
            context = "Did you do anything fun this weekend?",
            pcm = ByteArray(64) { 1 },
            locale = "en-US",
        ) as TurnReviewOutcome.Done

        assertEquals("Did you do anything fun this weekend?", seenContext)
        assertEquals(86, outcome.review.grammar.score)
        assertEquals(88, outcome.review.pronunciation?.score)
        assertNull(outcome.pronunciationNotice)
    }

    @Test
    fun `发音评测失败不阻断语法结果并透出提示`() = runBlocking {
        val analyzer = object : StubAnalyzer() {
            override suspend fun analyzeOutcome(text: String, turnId: String, context: String?): AnalysisOutcome =
                AnalysisOutcome.Done(
                    TurnAnalysis(
                        review = Review(text, GrammarReview(78, "注意时态"), null, emptyList()),
                        vocab = emptyList(),
                    ),
                )
        }
        val failingAssessor = object : SpeechAssessor {
            override val requiresReferenceText = false
            override val maxAudioMillis = 30_000
            override suspend fun assess(pcm16k: ByteArray, referenceText: String?, locale: String): AssessOutcome =
                AssessOutcome.Failed(AssessFailure.Offline)
        }

        val outcome = evaluateTurn(
            analyzer = analyzer,
            assessor = failingAssessor,
            turnId = "u-3",
            text = "I go there yesterday",
            context = null,
            pcm = ByteArray(64) { 2 },
            locale = "en-US",
        ) as TurnReviewOutcome.Done

        assertEquals(78, outcome.review.grammar.score)
        assertNull(outcome.review.pronunciation)
        assertEquals(AssessFailure.Offline.notice, outcome.pronunciationNotice)
    }

    @Test
    fun `按轮音频池保留最近轮次并在超限时淘汰最旧一条`() {
        val cache = TurnUplinkCache(maxEntries = 2)
        cache.put("u-1", byteArrayOf(1, 2))
        cache.put("u-2", byteArrayOf(3, 4))
        cache.put("u-3", byteArrayOf(5, 6))

        assertTrue("最旧的 u-1 已被淘汰", cache.get("u-1").isEmpty())
        assertArrayEquals(byteArrayOf(3, 4), cache.get("u-2"))
        assertArrayEquals(byteArrayOf(5, 6), cache.get("u-3"))
    }

    @Test
    fun `提取上一句非空助手提问作为语境`() {
        val turns = listOf(
            Turn(id = "e-1", speaker = Speaker.Echo, text = "What did you have for lunch?"),
            Turn(id = "u-1", speaker = Speaker.User, text = "Just noodles."),
            Turn(id = "e-2", speaker = Speaker.Echo, text = "   "),
            Turn(id = "u-2", speaker = Speaker.User, text = "Beef noodles."),
        )

        assertEquals("What did you have for lunch?", previousAssistantText(turns, "u-1"))
        assertEquals("What did you have for lunch?", previousAssistantText(turns, "u-2"))
        assertNull(previousAssistantText(turns, "e-1"))
    }

    @Test
    fun `改写句声学跟读复用 assessPronunciation 透传参考文本并返回分值与音素建议`() = runBlocking {
        var seenRef: String? = null
        val assessor = object : SpeechAssessor {
            override val requiresReferenceText = true
            override val maxAudioMillis = 30_000
            override suspend fun assess(pcm16k: ByteArray, referenceText: String?, locale: String): AssessOutcome {
                seenRef = referenceText
                return AssessOutcome.Scored(
                    AssessResult(
                        accuracy = 91.0,
                        fluency = 86.0,
                        prosody = 88.0,
                        total = 89.0,
                        issues = listOf(PhonemeIssue("snowed", "/snəʊd/", "元音偏短")),
                    ),
                )
            }
        }

        val outcome = assessPronunciation(
            text = "I've been snowed under lately.",
            assessor = assessor,
            pcm = ByteArray(128) { 3 },
            locale = "en-US",
        )

        assertEquals("I've been snowed under lately.", seenRef)
        assertEquals(89, outcome.review?.score)
        assertEquals("准确度 91 · 流利度 86 · 韵律 88", outcome.review?.note)
        assertEquals("snowed", outcome.review?.phonemes?.single()?.word)
        assertNull(outcome.notice)
    }

    private open class StubAnalyzer : TurnAnalyzer {
        override suspend fun analyze(text: String, turnId: String, context: String?): TurnAnalysis? = null
        override suspend fun translate(text: String): String? = null
        override suspend fun name(transcript: String): String? = null
        override suspend fun memorize(memory: String, material: String): String? = null
    }
}
