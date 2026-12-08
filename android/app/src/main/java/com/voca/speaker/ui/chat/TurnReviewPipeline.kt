package com.voca.speaker.ui.chat

import com.voca.speaker.data.DiagLog
import com.voca.speaker.data.analysis.AnalysisOutcome
import com.voca.speaker.data.analysis.TurnAnalyzer
import com.voca.speaker.data.assessor.AssessFailure
import com.voca.speaker.data.assessor.AssessOutcome
import com.voca.speaker.data.assessor.SpeechAssessor
import com.voca.speaker.data.assessor.scorableText
import com.voca.speaker.domain.PronunciationReview
import com.voca.speaker.domain.Review
import com.voca.speaker.domain.Speaker
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.VocabCard
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * 按轮次归属的用户上行音频池。
 * 采集缓冲只归当前录音轮，一进入分析就把快照绑定到 turnId；
 * 点击气泡角标重试分析时仍能按 turnId 取回原音频补全发音分，淘汰超出上限的最旧条目。
 */
internal class TurnUplinkCache(private val maxEntries: Int = DefaultMaxEntries) {

    private val lock = Any()
    private val entries = LinkedHashMap<String, ByteArray>()

    fun put(turnId: String, pcm: ByteArray) {
        if (pcm.isEmpty()) return
        synchronized(lock) {
            entries.remove(turnId)
            entries[turnId] = pcm
            while (entries.size > maxEntries) {
                val oldest = entries.keys.first()
                entries.remove(oldest)
            }
        }
    }

    fun get(turnId: String): ByteArray = synchronized(lock) { entries[turnId] ?: ByteArray(0) }

    fun remove(turnId: String) {
        synchronized(lock) { entries.remove(turnId) }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    companion object {
        const val DefaultMaxEntries = 12
    }
}

/** 单轮评测汇总结果：文本分析与发音评测并发跑完后在这里收敛成唯一出口。 */
internal sealed interface TurnReviewOutcome {
    data class Done(
        val review: Review,
        val vocab: List<VocabCard>,
        val pronunciationNotice: String? = null,
    ) : TurnReviewOutcome

    data class Failed(val notice: String) : TurnReviewOutcome
}

internal data class PronunciationOutcome(
    val review: PronunciationReview? = null,
    val notice: String? = null,
)

/** 取这一轮用户发言之前最近一句非空助手文本，供语法分析对齐对话语境。 */
internal fun previousAssistantText(turns: List<Turn>, userTurnId: String): String? {
    val index = turns.indexOfFirst { it.id == userTurnId }
    if (index <= 0) return null
    for (cursor in index - 1 downTo 0) {
        val candidate = turns[cursor]
        if (candidate.speaker == Speaker.Echo && candidate.text.isNotBlank()) {
            return candidate.text.trim()
        }
    }
    return null
}

/**
 * 单轮评测协调器：语法分析与发音评测真正并发发出，总等待时间取两者较大值而非串行累加；
 * 文本分析失败时立即取消未完的发音请求，发音评测失败不阻断语法报告落库。
 */
internal suspend fun evaluateTurn(
    analyzer: TurnAnalyzer,
    assessor: SpeechAssessor?,
    turnId: String,
    text: String,
    context: String?,
    pcm: ByteArray,
    locale: String,
): TurnReviewOutcome = coroutineScope {
    val analysisJob = async { analyzer.analyzeOutcome(text, turnId, context) }
    val pronJob = async { assessPronunciation(text, assessor, pcm, locale) }

    val analysis = when (val outcome = analysisJob.await()) {
        is AnalysisOutcome.Done -> outcome.analysis
        is AnalysisOutcome.Failed -> {
            pronJob.cancel()
            return@coroutineScope TurnReviewOutcome.Failed(outcome.notice)
        }
    }
    val pron = pronJob.await()
    val chunks = analysis.vocab.map { it.word }
    val merged = analysis.review.copy(
        pronunciation = pron.review ?: analysis.review.pronunciation,
        chunks = chunks,
    )
    TurnReviewOutcome.Done(
        review = merged,
        vocab = analysis.vocab,
        pronunciationNotice = pron.notice,
    )
}

/** 复用声学评测管线：主对话单轮评测与评测抽屉改写句跟读共用同一套打分、音素提取与错误归类。 */
internal suspend fun assessPronunciation(
    text: String,
    assessor: SpeechAssessor?,
    pcm: ByteArray,
    locale: String,
): PronunciationOutcome {
    if (assessor == null) {
        DiagLog.log("ASSESS", "skip reason=unconfigured")
        return PronunciationOutcome()
    }
    if (!scorableText(text)) {
        DiagLog.log("ASSESS", "skip reason=non-english chars=${text.length}")
        return PronunciationOutcome()
    }
    if (pcm.isEmpty()) {
        DiagLog.log("ASSESS", "skip reason=empty-pcm")
        return PronunciationOutcome()
    }
    val started = System.currentTimeMillis()
    val outcome = try {
        assessor.assess(pcm, text, locale)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        DiagLog.w("ASSESS", "exception", mapOf("ms" to (System.currentTimeMillis() - started)), error = e)
        AssessOutcome.Failed(AssessFailure.Service)
    }
    val elapsed = System.currentTimeMillis() - started
    val result = when (outcome) {
        is AssessOutcome.Failed -> {
            DiagLog.log("ASSESS", "fail ms=$elapsed failure=${outcome.failure.name}")
            return PronunciationOutcome(notice = outcome.failure.notice)
        }
        is AssessOutcome.Scored -> outcome.result
    }
    val score = (result.total ?: result.accuracy)?.roundToInt() ?: run {
        DiagLog.log("ASSESS", "empty-score ms=$elapsed")
        return PronunciationOutcome()
    }
    DiagLog.log("ASSESS", "done ms=$elapsed score=$score issues=${result.issues.size}")
    val note = listOfNotNull(
        result.accuracy?.let { "准确度 ${it.roundToInt()}" },
        result.fluency?.let { "流利度 ${it.roundToInt()}" },
        result.prosody?.let { "韵律 ${it.roundToInt()}" },
    ).joinToString(" · ")
    return PronunciationOutcome(
        review = PronunciationReview(
            score = score.coerceIn(0, 100),
            note = note,
            phonemes = result.issues,
            accuracy = result.accuracy?.roundToInt()?.coerceIn(0, 100),
            fluency = result.fluency?.roundToInt()?.coerceIn(0, 100),
            prosody = result.prosody?.roundToInt()?.coerceIn(0, 100),
            words = result.words,
        ),
    )
}
