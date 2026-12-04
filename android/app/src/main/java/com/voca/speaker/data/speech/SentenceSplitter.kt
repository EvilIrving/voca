package com.voca.speaker.data.speech

/**
 * 朗读文本清洗：去掉偶发混入的 Markdown 符号，避免合成引擎念出星号、反引号或分隔线。
 */
internal object SpeechSanitizer {

    private val HorizontalRule = Regex("""(?m)^\s*([-*_])\1{2,}\s*$""")
    private val HeadingPrefix = Regex("""(?m)^\s*#{1,6}\s+""")
    private val BulletPrefix = Regex("""(?m)^\s*[-*•]\s+""")
    private val InlineMarkers = Regex("""[*_`~]+""")
    private val MultiSpace = Regex("""[ \t]{2,}""")

    /** 整句送合成前清洗。 */
    fun cleanSentence(text: String): String = text
        .replace(HorizontalRule, "")
        .replace(HeadingPrefix, "")
        .replace(BulletPrefix, "")
        .replace(InlineMarkers, "")
        .replace('\n', ' ')
        .replace(MultiSpace, " ")
        .trim()

    /** 流式字符块直推实时 TTS 前做轻量清洗，保留单词前后空格。 */
    fun cleanDelta(delta: String): String = delta
        .replace(InlineMarkers, "")
        .replace("#", "")
        .replace('\r', ' ')
        .replace('\n', ' ')
}

/**
 * 流式分句器：把大模型逐字吐出的文本切成适合语音合成的自然句段。
 *
 * 规避三类误切：小数点（6.5）、省略号（...）、常见英文缩写（Mr.、Dr.、e.g.、U.S.）。
 * 当单句超过 [clauseFlushChars] 时，遇到逗号或冒号即可提前切出，压低首包语音延迟。
 */
internal class SentenceSplitter(private val clauseFlushChars: Int = DefaultClauseFlushChars) {

    private val buffer = StringBuilder()

    /** 推入一段流式增量，返回此刻已经成形的句段列表（可能为空）。 */
    fun push(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        buffer.append(delta)
        val out = mutableListOf<String>()
        while (true) {
            val cut = findBreak(buffer)
            if (cut < 0) break
            val segment = SpeechSanitizer.cleanSentence(buffer.substring(0, cut))
            buffer.delete(0, cut)
            if (segment.isNotEmpty()) out += segment
        }
        return out
    }

    /** 流结束时吐出剩余不足一句的尾巴。 */
    fun flush(): String? {
        if (buffer.isEmpty()) return null
        val tail = SpeechSanitizer.cleanSentence(buffer.toString())
        buffer.setLength(0)
        return tail.takeIf { it.isNotEmpty() }
    }

    private fun findBreak(text: CharSequence): Int {
        val len = text.length
        for (i in 0 until len) {
            val ch = text[i]
            when {
                ch == '\n' -> return i + 1
                ch in HardBreaks -> {
                    // 紧跟引号或括号一并收进本句，免得下一句以孤立的引号开头。
                    val end = consumeClosing(text, i + 1)
                    // 英文句点后面还没收到下一个字符时，暂缓一拍避免把 "6.5" 或 "..." 劈开。
                    if (ch == '.' && end == len) return -1
                    if (ch == '.' && !isSentencePeriod(text, i)) continue
                    // 连续标点（如 "?!"、"..."）等串结束再切。
                    if (ch == '.' && i + 1 < len && text[i + 1] == '.') continue
                    if (end < len && text[end] in HardBreaks) continue
                    return end
                }
                ch in ClauseBreaks && i + 1 >= clauseFlushChars -> {
                    val end = consumeClosing(text, i + 1)
                    if (end < len && text[end] == ' ' || ch !in AsciiClauseBreaks) {
                        return end
                    }
                }
            }
        }
        return -1
    }

    private fun consumeClosing(text: CharSequence, from: Int): Int {
        var cursor = from
        while (cursor < text.length && text[cursor] in ClosingChars) cursor++
        return cursor
    }

    private fun isSentencePeriod(text: CharSequence, dotIndex: Int): Boolean {
        // 小数点：前后都是数字（如 6.5）
        if (dotIndex > 0 && dotIndex + 1 < text.length &&
            text[dotIndex - 1].isDigit() && text[dotIndex + 1].isDigit()
        ) {
            return false
        }
        // 省略号：等最后一个点且后面是空白/结尾再作为句末断点。
        if (dotIndex > 0 && text[dotIndex - 1] == '.') {
            val next = text.getOrNull(dotIndex + 1)
            return next != '.' && (next == null || next.isWhitespace())
        }
        // 紧跟字母且不是空白/引号/括号，例如 "e.g." 或域名 "a.com"
        if (dotIndex + 1 < text.length) {
            val next = text[dotIndex + 1]
            if (next.isLetterOrDigit()) return false
        }
        // 常见英文称谓与缩写
        val token = trailingWordBefore(text, dotIndex).lowercase()
        if (token in Abbreviations) return false
        // 单字母首字母缩写（如 "U.S." 或 "J. K."）
        if (token.length == 1 && token[0].isLetter()) return false
        return true
    }

    private fun trailingWordBefore(text: CharSequence, dotIndex: Int): String {
        var start = dotIndex
        while (start > 0 && (text[start - 1].isLetter() || text[start - 1] == '.')) start--
        return text.substring(start, dotIndex)
    }

    companion object {
        const val DefaultClauseFlushChars = 64

        private val HardBreaks = setOf('.', '!', '?', '。', '！', '？', ';', '；')
        private val ClauseBreaks = setOf(',', '，', ':', '：', '—')
        private val AsciiClauseBreaks = setOf(',', ':')
        private val ClosingChars = setOf('"', '\'', '”', '’', ')', '）', '」', '』')
        private val Abbreviations = setOf(
            "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st",
            "vs", "etc", "fig", "no", "vol", "e.g", "i.e", "u.s", "u.k", "a.m", "p.m",
        )
    }
}
