package com.voca.speaker.ui.component

/**
 * 播放器向正文流光投影的瞬时时钟快照：
 * 音频尚未推完时由估算时长兜底，音频推完后改为实测音频总时长驱动游标。
 */
data class PlaybackState(
    val playedMs: Long,
    val enqueuedMs: Long,
    val audioStreaming: Boolean,
    val active: Boolean,
) {
    companion object {
        val Idle = PlaybackState(0L, 0L, false, false)
    }
}

/**
 * 朗读时间权重模型：依据中英文字符与标点停顿估算字符级进度，
 * 避免流式语音刚到达前几秒就把整段正文高亮推进到末尾。
 */
internal object SpeechTiming {

    private const val MsPerUnit = 58f
    private const val MinDurationMs = 300L

    fun cumulativeWeights(text: String): FloatArray {
        val out = FloatArray(text.length + 1)
        var sum = 0f
        for (index in text.indices) {
            sum += charWeight(text[index])
            out[index + 1] = sum
        }
        return out
    }

    fun estimateDurationMs(totalWeight: Float): Long =
        (totalWeight * MsPerUnit).toLong().coerceAtLeast(MinDurationMs)

    fun cursorFor(
        cumulative: FloatArray,
        playedMs: Long,
        enqueuedMs: Long,
        audioStreaming: Boolean,
    ): Float {
        val textLen = cumulative.size - 1
        if (textLen <= 0) return 0f
        val totalWeight = cumulative[textLen]
        if (totalWeight <= 0f || playedMs <= 0L) return 0f

        val effectiveTotalMs = if (audioStreaming) {
            maxOf(estimateDurationMs(totalWeight), enqueuedMs, 1L)
        } else {
            enqueuedMs.coerceAtLeast(1L)
        }
        val fraction = (playedMs.toFloat() / effectiveTotalMs.toFloat()).coerceIn(0f, 1f)
        if (fraction <= 0f) return 0f
        if (fraction >= 1f) return textLen.toFloat()

        val target = fraction * totalWeight
        var lo = 0
        var hi = textLen
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (cumulative[mid] <= target) {
                lo = mid
            } else {
                hi = mid
            }
        }
        val segStart = cumulative[lo]
        val segSpan = cumulative[lo + 1] - segStart
        val within = if (segSpan > 0f) ((target - segStart) / segSpan).coerceIn(0f, 1f) else 0f
        return (lo + within).coerceIn(0f, textLen.toFloat())
    }

    private fun charWeight(ch: Char): Float {
        val code = ch.code
        return when {
            code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0xF900..0xFAFF -> 3.6f
            ch == '.' || ch == '!' || ch == '?' || ch == '。' || ch == '！' || ch == '？' || ch == '\n' -> 6.2f
            ch == ',' || ch == ';' || ch == ':' || ch == '，' || ch == '、' || ch == '；' || ch == '：' || ch == '—' || ch == '-' -> 3.0f
            ch == ' ' || ch == '\t' -> 0.35f
            ch.isLetterOrDigit() -> 1.0f
            else -> 0.1f
        }
    }
}
