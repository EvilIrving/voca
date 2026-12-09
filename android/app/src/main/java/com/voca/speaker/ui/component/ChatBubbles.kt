package com.voca.speaker.ui.component

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.domain.AnalysisStatus
import com.voca.speaker.domain.DiffMark
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.diffSentence
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlin.math.floor

/** 转写按帧柔和放出，让正文顺着气泡平滑长出来，不整块砸出。 */
private const val StreamTickNanos = 16_000_000L

/** 放字的速度：整段两百字上下两秒，长段不超过三秒；和声音的播放头各走各的。 */
private const val RevealCharsPerSecond = 100f

/** 卡顿时最多补这一段时间的字，不把停下来的那一截一次倒出来。 */
private const val RevealMaxStepNanos = 32_000_000L

/** 放出来的尾巴这一段做淡入，字看着是长出来的，不是一块贴上去的。 */
private const val StreamFadeChars = 10

/** 单次按词点亮的最大词长上限，超出时退回逐字游标以防超长无空格串整段变色。 */
private const val MaxIlluminatedWordLen = 18

/** GestureGuide 的 DEFAULT 弹簧：k=290、b=24，换成 Compose 的刚度与阻尼比。 */
private const val BubbleSpringStiffness = 290f
private const val BubbleSpringRatio = 0.705f

private val CoachBubbleShape = RoundedCornerShape(
    topStart = Radius.bubble,
    topEnd = Radius.bubble,
    bottomEnd = Radius.bubble,
    bottomStart = Radius.bubbleTail,
)

private val UserBubbleShape = RoundedCornerShape(
    topStart = Radius.bubble,
    topEnd = Radius.bubble,
    bottomEnd = Radius.bubbleTail,
    bottomStart = Radius.bubble,
)

/**
 * 气泡正文。文字以固定速率柔和放出，只占已经出来的那几行，未出现的字不占位置；
 * 声音读到何处由 playbackState 结合中英文时间权重推算，读过的词亮白，当前词青柠下划线，未读到的词呈弱灰。
 * 文字放完以后只要声音仍在继续，朗读点亮就留在这条气泡上；历史消息首次直接全量绘制。
 */
@Composable
fun StreamingProse(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    streaming: Boolean = false,
    streamingText: StateFlow<String>? = null,
    playbackState: (() -> PlaybackState)? = null,
    playbackSessionId: Long = 0L,
) {
    val liveText by (streamingText?.collectAsState() ?: remember { mutableStateOf("") })
    val activeText = if (streaming && liveText.isNotEmpty()) liveText else text
    var shown by remember { mutableIntStateOf(if (streaming) 0 else activeText.length) }
    val clock = remember { RevealClock() }
    val target by rememberUpdatedState(activeText)
    // 用整条气泡生命周期的协程追字，避免 shown 追平瞬间与新块到达撞帧导致 LaunchedEffect(active) 键不变而停死。
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            if (shown < target.length) {
                val now = withFrameNanos { it }
                if (last == 0L) {
                    last = now
                    continue
                }
                val elapsed = now - last
                if (elapsed < StreamTickNanos) continue
                last = now
                shown = clock.advance(shown, target.length, elapsed)
            } else {
                snapshotFlow { target.length }.first { it > shown }
                last = 0L
            }
        }
    }
    // 声音读到何处以播放时钟和字符权重映射，流式吐字结束切换 streaming 时保持同一会话游标连续，
    // 仅在 playbackSessionId 切换或脱离播放态时归零，避免重播残留旧游标。
    val cumulative = remember(activeText) { SpeechTiming.cumulativeWeights(activeText) }
    val cumulativeRef = rememberUpdatedState(cumulative)
    val shownRef = rememberUpdatedState(shown)
    val stateSource by rememberUpdatedState(playbackState)
    var lit by remember { mutableStateOf(playbackState != null) }
    var light by remember { mutableFloatStateOf(0f) }
    var lastSession by remember { mutableLongStateOf(-1L) }
    LaunchedEffect(playbackSessionId, playbackState != null, streaming) {
        if (stateSource == null) {
            lit = false
            light = 0f
            lastSession = -1L
            return@LaunchedEffect
        }
        if (playbackSessionId != lastSession) {
            light = 0f
            lastSession = playbackSessionId
        }
        var seenActive = light > 0f
        while (true) {
            val snap = (stateSource ?: break)()
            if (!snap.active) {
                lit = false
                if (seenActive && !streaming) break
            } else if (!snap.audioStreaming && snap.enqueuedMs > 0L && snap.playedMs >= snap.enqueuedMs) {
                lit = false
                if (!streaming) break
            } else {
                seenActive = true
                val rawCursor = SpeechTiming.cursorFor(
                    cumulative = cumulativeRef.value,
                    playedMs = snap.playedMs,
                    enqueuedMs = snap.enqueuedMs,
                    audioStreaming = snap.audioStreaming,
                )
                val capped = rawCursor.coerceAtMost(shownRef.value.toFloat())
                // 半字一格，降低高频重排次数，同时保证逐词推进平滑。
                val bucket = floor(capped * 2f) / 2f
                if (bucket > light) light = bucket
                if (!lit) lit = true
            }
            withFrameNanos { }
        }
    }
    if (activeText.isEmpty()) {
        Box(modifier = modifier)
    } else if (!streaming && shown >= activeText.length && playbackState == null) {
        Text(activeText, style = style, modifier = modifier)
    } else {
        val textMeasurer = rememberTextMeasurer()
        val density = LocalDensity.current
        BoxWithConstraints(modifier = modifier) {
            val maxWidthPx = constraints.maxWidth
            val layout = remember(activeText, style, maxWidthPx) {
                textMeasurer.measure(
                    text = AnnotatedString(activeText),
                    style = style,
                    constraints = Constraints(maxWidth = maxWidthPx),
                )
            }
            val widthDp = with(density) { layout.size.width.toDp() }
            // 气泡只占已经放出来的那几行：还没出到屏幕上的字不参与测量，
            // 否则一段长回复刚开口就把整块高度撑满，后面的字只是往空位里填。
            val shownBottomPx = if (shown <= 0) {
                0f
            } else {
                val lastIdx = (shown - 1).coerceIn(0, layout.layoutInput.text.length - 1)
                layout.getLineBottom(layout.getLineForOffset(lastIdx))
            }
            val heightDp = with(density) { shownBottomPx.toDp() }
            val stillRevealing = shown < activeText.length
            val paintLayout = if (lit) {
                remember(activeText, light, style, maxWidthPx) {
                    textMeasurer.measure(
                        text = litProse(activeText, light),
                        style = style,
                        constraints = Constraints(maxWidth = maxWidthPx),
                    )
                }
            } else {
                layout
            }
            Box(
                modifier = Modifier
                    .size(widthDp, heightDp)
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        val count = shown.coerceIn(0, layout.layoutInput.text.length)
                        if (count <= 0) return@drawWithContent
                        val lastIdx = count - 1
                        val line = layout.getLineForOffset(lastIdx)
                        val lineTop = layout.getLineTop(line)
                        val lineBottom = layout.getLineBottom(line)
                        val cursorX = if (layout.layoutInput.text[lastIdx] == '\n') {
                            layout.getLineRight(line)
                        } else {
                            maxOf(
                                layout.getBoundingBox(lastIdx).right,
                                layout.getHorizontalPosition(count, usePrimaryDirection = true),
                            )
                        }.coerceIn(0f, size.width)
                        if (line > 0) {
                            clipRect(left = 0f, top = 0f, right = size.width, bottom = lineTop) {
                                drawText(paintLayout)
                            }
                        }
                        if (cursorX > 0f) {
                            clipRect(left = 0f, top = lineTop, right = cursorX, bottom = lineBottom) {
                                drawText(paintLayout)
                            }
                            val fadeStartIdx = (count - StreamFadeChars).coerceAtLeast(layout.getLineStart(line))
                            val fadeLeft = layout.getBoundingBox(fadeStartIdx).left.coerceIn(0f, cursorX)
                            if (stillRevealing && cursorX > fadeLeft) {
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colors = listOf(Color.Black, Color.Black.copy(alpha = 0.4f)),
                                        startX = fadeLeft,
                                        endX = cursorX,
                                    ),
                                    topLeft = Offset(fadeLeft, lineTop),
                                    size = Size(cursorX - fadeLeft, lineBottom - lineTop),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        }
                    },
            )
        }
    }
}

/**
 * 夜光朗读点亮：读过的词停在亮白 text1，当前词以青柠高亮加下划线，未读到的词呈弱灰 text4。
 * 遇到超长无空格串时退回单字游标，避免整段误亮。
 */
internal fun litProse(text: String, head: Float): AnnotatedString {
    if (text.isEmpty()) return AnnotatedString("")
    val idx = head.toInt().coerceIn(0, text.lastIndex)
    val (wordStart, wordEnd) = currentWordRange(text, idx)
    return buildAnnotatedString {
        if (wordStart > 0) {
            withStyle(SpanStyle(color = Palette.text1)) {
                append(text.substring(0, wordStart))
            }
        }
        if (wordEnd > wordStart) {
            withStyle(
                SpanStyle(
                    color = Palette.lime,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = TextDecoration.Underline,
                ),
            ) {
                append(text.substring(wordStart, wordEnd))
            }
        }
        if (wordEnd < text.length) {
            withStyle(SpanStyle(color = Palette.text4)) {
                append(text.substring(wordEnd))
            }
        }
    }
}

private fun currentWordRange(text: String, index: Int): Pair<Int, Int> {
    var anchor = index
    if (!isWordChar(text[anchor])) {
        var back = anchor - 1
        while (back >= 0 && anchor - back <= 2 && !isWordChar(text[back])) {
            back--
        }
        if (back >= 0 && isWordChar(text[back])) {
            anchor = back
        } else {
            return index to (index + 1).coerceAtMost(text.length)
        }
    }
    var start = anchor
    while (start > 0 && isWordChar(text[start - 1])) start--
    var end = anchor + 1
    while (end < text.length && isWordChar(text[end])) end++
    return if (end - start <= MaxIlluminatedWordLen) {
        start to end
    } else {
        index to (index + 1).coerceAtMost(text.length)
    }
}

private fun isWordChar(ch: Char): Boolean =
    ch.isLetterOrDigit() || ch == '\'' || ch == '’' || ch == '-'

/**
 * 放字的时间账：每秒固定一百字，按这一帧过去的时间攒出整字；攒不够就等下一帧。
 * 网络一次推来一大段也只按这个速度放，卡顿后最多补三十二毫秒的账。
 */
internal class RevealClock(private val charsPerSecond: Float = RevealCharsPerSecond) {
    private var carry = 0f

    fun advance(shown: Int, total: Int, elapsedNanos: Long): Int {
        if (shown >= total) {
            carry = 0f
            return total
        }
        val seconds = elapsedNanos.coerceIn(0L, RevealMaxStepNanos) / 1_000_000_000f
        carry += seconds * charsPerSecond
        val step = carry.toInt()
        if (step <= 0) return shown
        val applied = step.coerceAtMost(total - shown)
        carry -= applied
        return shown + applied
    }
}

/** 已经放出来的那截加一道尾巴：末几个字从四成淡上来，最后一个字就是实色。 */
internal fun fadingTail(text: String, shown: Int): AnnotatedString {
    val tailStart = (shown - StreamFadeChars).coerceAtLeast(0)
    val span = (shown - tailStart).coerceAtLeast(1)
    val base = Palette.ink
    return buildAnnotatedString {
        append(text.substring(0, tailStart))
        for (index in tailStart until shown) {
            val share = (index - tailStart + 1).toFloat() / span
            withStyle(SpanStyle(color = base.copy(alpha = 0.4f + 0.6f * share))) {
                append(text[index])
            }
        }
    }
}

val BubbleWidth = 284.dp

/**
 * 陪练气泡：深灰 surface-1、左下小尾角；流式出字或朗读时外圈亮起紫光描边与呼吸辉光。
 * 气泡本身不接指针，正文读起来不触发按压态，操作全落在下方常驻动作条。
 */
@Composable
fun EchoTurn(
    turn: Turn,
    translation: String?,
    expanded: Boolean,
    streaming: Boolean = false,
    isPlaying: Boolean = false,
    streamingText: StateFlow<String>? = null,
    playbackState: (() -> PlaybackState)? = null,
    playbackSessionId: Long = 0L,
) {
    val live = streaming || isPlaying
    val liveGlowAlpha = if (live) {
        val pulse = rememberInfiniteTransition(label = "coachGlow")
        val alpha by pulse.animateFloat(
            initialValue = 0.24f,
            targetValue = 0.44f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "coachGlowAlpha",
        )
        alpha
    } else {
        0f
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier
                .widthIn(max = BubbleWidth)
                .then(
                    if (live) {
                        Modifier.nightGlow(Palette.violet, alpha = liveGlowAlpha, radius = 24.dp)
                    } else {
                        Modifier
                    },
                ),
            shape = CoachBubbleShape,
            color = Palette.s1,
            border = if (live) BorderStroke(1.5.dp, Palette.violet.copy(alpha = 0.7f)) else null,
        ) {
            StreamingProse(
                text = turn.text,
                style = Type.nightChat,
                // 高度按弹簧追：换行那 23 的高度差不再硬跳，底边钉在动作条上方，上沿连续抬。
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .animateContentSize(
                        animationSpec = spring(
                            dampingRatio = BubbleSpringRatio,
                            stiffness = BubbleSpringStiffness,
                        ),
                    ),
                streaming = streaming,
                streamingText = streamingText,
                playbackState = playbackState,
                playbackSessionId = playbackSessionId,
            )
        }
        if (expanded && translation != null) {
            Spacer(Modifier.height(Spacing.iconText))
            Surface(
                color = Palette.s2,
                shape = RoundedCornerShape(Radius.chip),
                border = BorderStroke(1.dp, Palette.strokeSubtle),
                modifier = Modifier.widthIn(max = BubbleWidth),
            ) {
                Text(
                    translation,
                    style = Type.nightChatCn.copy(
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = Palette.text2,
                    ),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** 陪练思考中占位气泡（C2）：surface-1 叠紫光描边与三颗交替呼吸的薰衣草圆点。 */
@Composable
fun CoachTypingBubble(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "coachTyping")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1050, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "typingPhase",
    )
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Surface(
            modifier = Modifier.nightGlow(Palette.violet, alpha = 0.35f, radius = 24.dp),
            shape = CoachBubbleShape,
            color = Palette.s1,
            border = BorderStroke(1.dp, Palette.violet.copy(alpha = 0.6f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(3) { index ->
                    val dist = kotlin.math.abs(phase - index)
                    val wrapped = minOf(dist, 3f - dist)
                    val dotAlpha = (1f - wrapped * 0.55f).coerceIn(0.28f, 1f)
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(Palette.lavender.copy(alpha = dotAlpha)),
                    )
                }
            }
        }
    }
}

/** 用户转写中占位气泡（C1）：右对齐青柠 18% 气泡与两条呼吸骨架条。 */
@Composable
fun YouPendingBubble(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "youPending")
    val pulse by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pendingPulse",
    )
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(
            shape = UserBubbleShape,
            color = Palette.lime.copy(alpha = 0.18f),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 200.dp, height = 10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Palette.lime.copy(alpha = 0.6f * pulse)),
                )
                Box(
                    modifier = Modifier
                        .size(width = 130.dp, height = 10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Palette.lime.copy(alpha = 0.35f * pulse)),
                )
            }
        }
    }
}

/** 回合成绩与语块芯片的四档语义色（对应夜光组件集 ScoreChip）。 */
enum class ScoreChipKind { Sound, Grammar, Retry, Chunk }

@Composable
fun NightScoreChip(
    kind: ScoreChipKind,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (fill, contentColor, icon) = when (kind) {
        ScoreChipKind.Sound -> Triple(Palette.pink, Palette.bg, FluentIcons.Sparkle)
        ScoreChipKind.Grammar -> Triple(Palette.lavender.copy(alpha = 0.16f), Palette.lavender, null)
        ScoreChipKind.Retry -> Triple(Palette.danger.copy(alpha = 0.16f), Palette.danger, FluentIcons.Retry)
        ScoreChipKind.Chunk -> Triple(Palette.lime.copy(alpha = 0.12f), Palette.lime, FluentIcons.Add)
    }
    NightPill(
        label = label,
        fill = fill,
        contentColor = contentColor,
        height = 28.dp,
        horizontalPadding = 11.dp,
        icon = icon,
        iconTint = contentColor,
        iconSize = 13.dp,
        textStyle = Type.nightLabel.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * 用户气泡：右对齐青柠实底、深黑半粗字；下沿紧跟发音/语法成绩芯片、就地重述卡与失败重试键。
 */
@Composable
fun UserBubble(
    turn: Turn,
    onOpenReview: () -> Unit,
    onRetryAnalysis: () -> Unit,
    replyFailed: Boolean = false,
    onRetryReply: () -> Unit = {},
    onShadowRewrite: ((String) -> Unit)? = null,
) {
    val review = turn.review
    val analysisFailed = turn.analysis == AnalysisStatus.Failed
    val topRewrite = remember(review, turn.text) {
        review?.rewrites?.firstOrNull()?.takeIf {
            it.text.isNotBlank() && !it.text.trim().equals(turn.text.trim(), ignoreCase = true)
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
    ) {
        Surface(
            color = Palette.lime,
            shape = UserBubbleShape,
            modifier = Modifier.widthIn(max = 268.dp),
        ) {
            Text(
                text = turn.text,
                style = Type.nightChat.copy(
                    lineHeight = 24.sp,
                    letterSpacing = 0.sp,
                    fontWeight = FontWeight.Medium,
                    color = Palette.bg,
                ),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        if (review != null || analysisFailed) {
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (review != null) {
                    review.pronunciation?.let { pron ->
                        NightScoreChip(
                            kind = ScoreChipKind.Sound,
                            label = "发音 ${pron.score}",
                            onClick = onOpenReview,
                        )
                    }
                    val issuesCount = review.grammar.issues.size
                    val grammarLabel = when {
                        issuesCount > 0 -> "语法 $issuesCount 处"
                        review.grammar.score >= 90 -> "语法 ✓"
                        else -> "语法 ${review.grammar.score}"
                    }
                    NightScoreChip(
                        kind = ScoreChipKind.Grammar,
                        label = grammarLabel,
                        onClick = onOpenReview,
                    )
                } else if (analysisFailed) {
                    NightScoreChip(
                        kind = ScoreChipKind.Retry,
                        label = "重试评测",
                        onClick = onRetryAnalysis,
                    )
                }
            }
        }

        if (topRewrite != null) {
            Spacer(Modifier.height(8.dp))
            InlineRecastCard(
                original = turn.text,
                rewrite = topRewrite.text,
                onShadow = { onShadowRewrite?.invoke(topRewrite.text) ?: onOpenReview() },
            )
        }

        if (replyFailed) {
            Spacer(Modifier.height(8.dp))
            NightButton(
                label = "重试回复",
                onClick = onRetryReply,
                kind = NightButtonKind.Secondary,
                size = NightButtonSize.M,
                icon = FluentIcons.Retry,
            )
        }
    }
}

/** 就地重述卡（Recast）：改动处青柠加粗，右侧 30dp 青柠麦克风直达跟读。 */
@Composable
private fun InlineRecastCard(
    original: String,
    rewrite: String,
    onShadow: () -> Unit,
) {
    val styled = remember(original, rewrite) {
        val diff = diffSentence(original, rewrite)
        buildAnnotatedString {
            for (span in diff.rewrite) {
                if (span.mark == DiffMark.Changed) {
                    withStyle(SpanStyle(color = Palette.lime, fontWeight = FontWeight.SemiBold)) {
                        append(span.text)
                    }
                } else {
                    withStyle(SpanStyle(color = Palette.text2)) {
                        append(span.text)
                    }
                }
            }
        }
    }
    Surface(
        color = Palette.lime.copy(alpha = 0.07f),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Palette.lime.copy(alpha = 0.30f)),
        modifier = Modifier.widthIn(max = 280.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = styled,
                style = Type.nightBody,
                modifier = Modifier.weight(1f, fill = false),
            )
            NightIconButton(
                icon = FluentIcons.Mic,
                contentDescription = "跟读改写",
                size = 30.dp,
                iconSize = 15.dp,
                fillOverride = Palette.lime.copy(alpha = 0.16f),
                tintOverride = Palette.lime,
                onClick = onShadow,
            )
        }
    }
}

@Composable
fun HintCard(text: String) {
    Surface(
        color = Palette.lavenderTint,
        shape = RoundedCornerShape(Radius.card),
        border = BorderStroke(1.dp, Palette.lavender.copy(alpha = 0.25f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                FluentIcons.Lightbulb,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = Palette.lavender,
            )
            Spacer(Modifier.width(Spacing.iconText))
            Text(
                text,
                style = Type.nightBody.copy(
                    color = Palette.text1,
                    fontStyle = FontStyle.Italic,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun WordChip(word: String, onClick: (() -> Unit)? = null) {
    val label: @Composable () -> Unit = {
        Text(
            text = word,
            style = Type.mono.copy(fontSize = 13.sp, color = Palette.text2),
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
        )
    }
    if (onClick == null) {
        Surface(
            color = Palette.s3,
            shape = RoundedCornerShape(Radius.pill),
        ) {
            label()
        }
    } else {
        Pressable(
            shape = RoundedCornerShape(Radius.pill),
            resting = Palette.s3,
            onClick = onClick,
        ) {
            label()
        }
    }
}
