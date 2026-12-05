package com.voca.speaker.domain

enum class DiffMark { Same, Changed }

data class DiffSpan(
    val text: String,
    val mark: DiffMark,
)

data class SentenceDiff(
    val original: List<DiffSpan>,
    val rewrite: List<DiffSpan>,
    val hasDiff: Boolean,
)

private val WordTokenRegex = Regex("[A-Za-z]+(?:['’\\-][A-Za-z]+)*|[0-9]+(?:\\.[0-9]+)?|[\\u4E00-\\u9FFF]")

/** 超过该乘积退回无高亮，避免极端长段落的动态规划占用界面线程。 */
private const val MaxDiffCells = 40_000

private data class RawToken(
    val text: String,
    val key: String?,
)

/**
 * 对比用户原句与改写句的逐词差异。
 * 只拿英文词、数字与汉字参与最长公共子序列对齐，保留原始空格与标点不失真；
 * 当两句完全一致或毫无重叠词（例如纯中文原句翻译成英文）时不高亮，避免整段变色失去对照意义。
 */
fun diffSentence(original: String, rewrite: String): SentenceDiff {
    val origTokens = tokenize(original)
    val rewTokens = tokenize(rewrite)
    val origWords = origTokens.withIndex().filter { it.value.key != null }
    val rewWords = rewTokens.withIndex().filter { it.value.key != null }

    if (origWords.isEmpty() || rewWords.isEmpty() || origWords.size * rewWords.size > MaxDiffCells) {
        return plainDiff(original, rewrite)
    }

    val m = origWords.size
    val n = rewWords.size
    val dp = Array(m + 1) { IntArray(n + 1) }
    for (i in m - 1 downTo 0) {
        val ok = origWords[i].value.key
        for (j in n - 1 downTo 0) {
            dp[i][j] = if (ok == rewWords[j].value.key) {
                dp[i + 1][j + 1] + 1
            } else {
                maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
    }

    val matched = dp[0][0]
    if (matched == 0 || (matched == m && matched == n)) {
        return plainDiff(original, rewrite)
    }

    val matchedOrig = BooleanArray(origTokens.size)
    val matchedRew = BooleanArray(rewTokens.size)
    var i = 0
    var j = 0
    while (i < m && j < n) {
        if (origWords[i].value.key == rewWords[j].value.key) {
            matchedOrig[origWords[i].index] = true
            matchedRew[rewWords[j].index] = true
            i++
            j++
        } else if (dp[i + 1][j] >= dp[i][j + 1]) {
            i++
        } else {
            j++
        }
    }

    return SentenceDiff(
        original = buildSpans(origTokens, matchedOrig),
        rewrite = buildSpans(rewTokens, matchedRew),
        hasDiff = true,
    )
}

private fun plainDiff(original: String, rewrite: String): SentenceDiff = SentenceDiff(
    original = if (original.isEmpty()) emptyList() else listOf(DiffSpan(original, DiffMark.Same)),
    rewrite = if (rewrite.isEmpty()) emptyList() else listOf(DiffSpan(rewrite, DiffMark.Same)),
    hasDiff = false,
)

private fun tokenize(text: String): List<RawToken> {
    if (text.isEmpty()) return emptyList()
    val tokens = mutableListOf<RawToken>()
    var cursor = 0
    for (match in WordTokenRegex.findAll(text)) {
        if (match.range.first > cursor) {
            tokens += RawToken(text.substring(cursor, match.range.first), key = null)
        }
        val word = match.value
        tokens += RawToken(word, key = word.replace('’', '\'').lowercase())
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        tokens += RawToken(text.substring(cursor), key = null)
    }
    return tokens
}

private fun buildSpans(tokens: List<RawToken>, matched: BooleanArray): List<DiffSpan> {
    if (tokens.isEmpty()) return emptyList()
    val marks = Array(tokens.size) { index ->
        if (tokens[index].key == null || matched[index]) DiffMark.Same else DiffMark.Changed
    }
    // 夹在两个连续改动词之间的空格一并归入改动段，避免删除线或高亮在词间断开。
    for (k in 1 until tokens.lastIndex) {
        if (tokens[k].key == null && tokens[k].text.isBlank() &&
            marks[k - 1] == DiffMark.Changed && marks[k + 1] == DiffMark.Changed
        ) {
            marks[k] = DiffMark.Changed
        }
    }
    val spans = mutableListOf<DiffSpan>()
    var currentMark = marks[0]
    val buffer = StringBuilder(tokens[0].text)
    for (k in 1 until tokens.size) {
        if (marks[k] == currentMark) {
            buffer.append(tokens[k].text)
        } else {
            spans += DiffSpan(buffer.toString(), currentMark)
            buffer.clear()
            buffer.append(tokens[k].text)
            currentMark = marks[k]
        }
    }
    spans += DiffSpan(buffer.toString(), currentMark)
    return spans
}
