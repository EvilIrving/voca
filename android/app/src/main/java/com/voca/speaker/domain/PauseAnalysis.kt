package com.voca.speaker.domain

import androidx.compose.runtime.Immutable

enum class PauseKind {
    /** 停在从句、连接词之前，或口头填充词之后，属于在组织下一句。 */
    Planning,

    /** 停在冠词、介词、助动词之后，短语还没说完，属于在找后面的词。 */
    WordSearch,

    Unclassified,
}

@Immutable
data class Pause(
    val beforeIndex: Int,
    val lengthMs: Int,
    val kind: PauseKind,
)

@Immutable
data class PauseReport(
    val wordsPerMinute: Int,
    val pauses: List<Pause>,
    val longestPauseMs: Int,
    val pausedShare: Double,
) {
    val planning: Int get() = pauses.count { it.kind == PauseKind.Planning }
    val wordSearch: Int get() = pauses.count { it.kind == PauseKind.WordSearch }
}

/**
 * 词级时间只从评测引擎来，这里只做停顿统计与归类。归类看停顿两侧的词形，
 * 是启发式判断，只用于给流利度反馈挑出值得回看的位置，不当作确定结论展示。
 */
fun analyzePauses(words: List<WordScore>, minPauseMs: Int = MIN_PAUSE_MS): PauseReport? {
    val timed = words.filter { it.startMs != null && it.endMs != null }
    if (timed.size < MIN_WORDS_FOR_REPORT) return null

    val spanMs = timed.last().endMs!! - timed.first().startMs!!
    if (spanMs <= 0) return null

    val pauses = timed.zipWithNext().mapIndexedNotNull { index, (prev, next) ->
        val gap = next.startMs!! - prev.endMs!!
        if (gap < minPauseMs) return@mapIndexedNotNull null
        Pause(beforeIndex = index + 1, lengthMs = gap, kind = classify(prev.word, next.word))
    }

    return PauseReport(
        wordsPerMinute = (timed.size * 60_000.0 / spanMs).toInt(),
        pauses = pauses,
        longestPauseMs = pauses.maxOfOrNull { it.lengthMs } ?: 0,
        pausedShare = pauses.sumOf { it.lengthMs }.toDouble() / spanMs,
    )
}

private fun classify(before: String, after: String): PauseKind {
    val prev = before.lowercase().trim('.', ',', '?', '!')
    val next = after.lowercase().trim('.', ',', '?', '!')
    return when {
        prev in FILLERS -> PauseKind.Planning
        next in CLAUSE_STARTERS -> PauseKind.Planning
        prev in OPEN_PHRASE_WORDS -> PauseKind.WordSearch
        else -> PauseKind.Unclassified
    }
}

const val MIN_PAUSE_MS = 400
private const val MIN_WORDS_FOR_REPORT = 5

private val FILLERS = setOf("um", "uh", "er", "erm", "hmm", "ah")

private val CLAUSE_STARTERS = setOf(
    "and", "but", "because", "so", "which", "that", "when", "if", "although", "while",
    "however", "then", "since", "whereas", "or",
)

private val OPEN_PHRASE_WORDS = setOf(
    "a", "an", "the", "to", "of", "in", "on", "at", "for", "with", "from", "by", "about",
    "my", "your", "his", "her", "their", "our", "is", "are", "was", "were", "have", "has", "had",
    "would", "could", "will", "can", "be", "been", "very", "really",
)
