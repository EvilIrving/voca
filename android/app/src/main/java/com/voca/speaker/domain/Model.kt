package com.voca.speaker.domain

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

@Serializable
enum class Speaker { Echo, User }

@Immutable
@Serializable
data class PhonemeIssue(
    val word: String,
    val phonetic: String,
    val note: String,
)

@Immutable
@Serializable
data class WordScore(
    val word: String,
    val score: Int,
    val startMs: Int? = null,
    val endMs: Int? = null,
)

@Immutable
@Serializable
data class GrammarFix(
    val original: String,
    val fixed: String,
    val reason: String,
)

@Immutable
@Serializable
data class PronunciationReview(
    val score: Int,
    val note: String,
    val phonemes: List<PhonemeIssue> = emptyList(),
    val accuracy: Int? = null,
    val fluency: Int? = null,
    val prosody: Int? = null,
    val words: List<WordScore> = emptyList(),
)

@Immutable
@Serializable
data class GrammarReview(
    val score: Int,
    val note: String,
    val issues: List<GrammarFix> = emptyList(),
)

@Serializable
enum class Register(val label: String) {
    Idiomatic("地道表达"),
    Advanced("高级表达"),
}

@Immutable
@Serializable
data class Rewrite(
    val register: Register,
    val text: String,
    val gloss: String,
)

@Immutable
@Serializable
data class Review(
    val original: String,
    val grammar: GrammarReview,
    val pronunciation: PronunciationReview?,
    val rewrites: List<Rewrite>,
    val chunks: List<String> = emptyList(),
)

/**
 * 综合分给气泡角上那枚角标用：发音与语法取算术平均再四舍五入，没有发音分就退回语法分。
 * 历史轮次没有单独存过这一项，读的时候现算，不往存档里补字段。
 */
val Review.overallScore: Int
    get() = pronunciation?.let { ((it.score + grammar.score) / 2.0).roundToInt() } ?: grammar.score

@Serializable
enum class AnalysisStatus { None, Pending, Ready, Failed }

@Immutable
@Serializable
data class Turn(
    val id: String,
    val speaker: Speaker,
    val text: String,
    val review: Review? = null,
    val audioPath: String? = null,
    val analysis: AnalysisStatus = AnalysisStatus.None,
    val saved: Boolean = false,
    /** 气泡译文的落库位。非空表示这一轮已经译过，重开对话不再请求文本模型。 */
    val translation: String? = null,
    val sessionId: String? = null,
    /** 这一轮话筒录了多久。打卡按录音本身算，3 秒的录音就是 3 秒，通关文案不参与。 */
    val durationMs: Long = 0,
    /**
     * 会话内的先后。排轮次只认它，不认落库时刻：助手那一轮在流式期间就写库，
     * 用户那一轮要到收尾才写，拿写库时间排序会把回复排到提问前面。
     */
    val seq: Long = 0,
)

/** 语块掌握度：待激活、提示后用出、无提示主动掌握。 */
@Serializable
enum class VocabMastery(val code: Int, val label: String) {
    New(0, "待激活"),
    Prompted(1, "提示后用出"),
    Mastered(2, "已主动掌握");

    companion object {
        fun of(code: Int): VocabMastery = entries.firstOrNull { it.code == code } ?: New
    }
}

/** 评测抽屉改写句声学跟读状态：同一时刻只绑定一条改写文本。 */
@Immutable
sealed interface ShadowState {
    data object Idle : ShadowState
    data class Recording(val targetText: String) : ShadowState
    data class Assessing(val targetText: String) : ShadowState
    data class Result(val targetText: String, val review: PronunciationReview) : ShadowState
}

@Immutable
@Serializable
data class VocabCard(
    val id: String,
    val word: String,
    val phonetic: String,
    val meaning: String,
    val example: String,
    val highlight: String,
    val repeats: Int,
    /** 0 表示这份词条还没从库里读出来，写入时由存储层盖上当下时间。 */
    val lastSeenAt: Long = 0,
    val mastery: VocabMastery = VocabMastery.New,
    val register: String = "",
)

/**
 * 释义只要一句中文：模型爱在后面跟一条「（日常随口问候）」这类场景注释，
 * 收词与读库两头都过这一道，旧词条不用重新分析也干净了。
 */
fun String.withoutAnnotation(): String = replace(Regex("[（(][^（()）]*[）)]"), "")
    .trim()
    .trimEnd('，', ',', '；', ';', '、', ' ')
    .replace(Regex("\\s+"), " ")
    .trim()

/** 生词按复习状态分档：今天新收录的、该回看的、以及更早收下但还不用复习的。 */
enum class VocabBucket(val label: String) {
    Today("今天"),
    Due("待复习"),
    Earlier("更早"),
}

/** 筛选条的三档。词条类型不占档位，它是卡片属性。 */
enum class VocabFilter(val label: String) {
    Today("今天"),
    Due("待复习"),
    All("全部"),
}

/** 带空格的词形算地道搭配，单个词算生词。 */
enum class VocabEntryType(val label: String) {
    Collocation("地道搭配"),
    Word("生词"),
}

val VocabCard.entryType: VocabEntryType
    get() = if (word.trim().contains(' ')) VocabEntryType.Collocation else VocabEntryType.Word

enum class VocabTagKind { Type, Repeats }

data class VocabTag(val text: String, val kind: VocabTagKind)

/** 卡片上的两枚标签：词条类型在前，复现次数跟在后面。 */
fun VocabCard.tags(): List<VocabTag> = listOf(
    VocabTag(entryType.label, VocabTagKind.Type),
    VocabTag("复现 $repeats 次", VocabTagKind.Repeats),
)

data class VocabSection(val bucket: VocabBucket, val cards: List<VocabCard>)

data class VocabCounts(val today: Int, val due: Int, val all: Int) {
    operator fun get(filter: VocabFilter): Int = when (filter) {
        VocabFilter.Today -> today
        VocabFilter.Due -> due
        VocabFilter.All -> all
    }
}

data class VocabPage(val counts: VocabCounts, val sections: List<VocabSection>)

/**
 * 生词库一页的全部口径：按复习状态分档，搜索收窄，筛选决定摊开哪几档。
 * 档位计数与列表从同一份分档结果来；计数按搜索后的集合算，所以档位上的数字
 * 与点进去看到的条数始终一致。
 */
fun vocabPage(
    cards: List<VocabCard>,
    todayStart: Long,
    filter: VocabFilter,
    query: String = "",
): VocabPage {
    val matched = cards.filter { it.matches(query) }.groupBy { it.bucket(todayStart) }
    val sections = VocabBucket.entries.mapNotNull { bucket ->
        val cards = matched[bucket].orEmpty().sortedWith(bucket.order())
        if (cards.isEmpty()) null else VocabSection(bucket, cards)
    }.filter { filter == VocabFilter.All || it.bucket == filter.bucket }
    return VocabPage(
        counts = VocabCounts(
            today = matched[VocabBucket.Today].orEmpty().size,
            due = matched[VocabBucket.Due].orEmpty().size,
            all = matched.values.sumOf { it.size },
        ),
        sections = sections,
    )
}

private val VocabFilter.bucket: VocabBucket?
    get() = when (this) {
        VocabFilter.Today -> VocabBucket.Today
        VocabFilter.Due -> VocabBucket.Due
        VocabFilter.All -> null
    }

// 口径与 VocabDao.due 的 WHERE 一致：今天露过面的进今天，其余按复现次数分待复习与更早。
private fun VocabCard.bucket(todayStart: Long): VocabBucket = when {
    lastSeenAt >= todayStart -> VocabBucket.Today
    repeats > 0 -> VocabBucket.Due
    else -> VocabBucket.Earlier
}

/** 待复习优先排未掌握语块，同掌握度按复现次数升序、旧日期在前；今天与更早按最近露面时间倒序。 */
private fun VocabBucket.order(): Comparator<VocabCard> = when (this) {
    VocabBucket.Due -> compareBy({ it.mastery.code }, { it.repeats }, { it.lastSeenAt }, { it.word.lowercase() })
    else -> compareByDescending<VocabCard> { it.lastSeenAt }.thenBy { it.word.lowercase() }
}

private fun VocabCard.matches(query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    return word.contains(needle, ignoreCase = true) ||
        phonetic.contains(needle, ignoreCase = true) ||
        meaning.contains(needle, ignoreCase = true)
}

/** 设置页四组独立服务：语音识别、对话与分析、语音合成、发音评测。同组可并存，选中者生效。 */
enum class ProviderGroup { Asr, Text, Tts, Assessor }

val AssessorProvider.key: String get() = name.lowercase()

/**
 * 设置页一行：家名、第二行的模型号或端点，这一家自己配没配好，以及是不是生效那家。
 * 收起一组只画生效那 1 行，摊开画同组全部几家。
 */
data class ProviderLine(
    val group: ProviderGroup,
    val key: String,
    val name: String,
    val detail: String,
    val configured: Boolean,
    val active: Boolean,
)
