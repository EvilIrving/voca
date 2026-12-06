package com.voca.speaker.ui.component

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.domain.AnalysisStatus
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.overallScore
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.floor

/** 转写按帧柔和放出，让正文顺着气泡平滑长出来，不整块砸出。 */
private const val StreamTickNanos = 16_000_000L

/** 放字的速度：整段两百字上下两秒，长段不超过三秒；和声音的播放头各走各的。 */
private const val RevealCharsPerSecond = 100f

/** 卡顿时最多补这一段时间的字，不把停下来的那一截一次倒出来。 */
private const val RevealMaxStepNanos = 32_000_000L

/** 放出来的尾巴这一段做淡入，字看着是长出来的，不是一块贴上去的。 */
private const val StreamFadeChars = 10

/** 流光半宽十个字，中心最亮，向两侧平方衰减。 */
private const val LightHalfChars = 10f
private const val LightPeak = 0.95f

/** GestureGuide 的 DEFAULT 弹簧：k=290、b=24，换成 Compose 的刚度与阻尼比。 */
private const val BubbleSpringStiffness = 290f
private const val BubbleSpringRatio = 0.705f

/**
 * 气泡正文。文字以固定速率柔和放出，只占已经出来的那几行，未出现的字不占位置；
 * 声音读到何处由 playbackState 结合中英文时间权重推算，读过的字停在墨色，未读到的字呈淡灰，游标前后十个字掺陶土色。
 * 文字放完以后只要声音仍在继续，流光就留在这条气泡上；历史消息首次直接全量绘制。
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
                // 半字一格，一秒钟最多几十次重排；光带本身有二十一个字，看不出台阶。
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
 * 已经出来的整段字按声音位置上色：读过的取墨色，没读到的取四级灰，
 * 游标前后各十个字按距离平方掺陶土色，掺到头就是那束流光。
 */
internal fun litProse(text: String, head: Float): AnnotatedString {
    if (text.isEmpty()) return AnnotatedString("")
    val center = head.coerceIn(0f, text.length - 1f)
    return buildAnnotatedString {
        var start = 0
        var color = lightColor(0, center)
        for (index in 1 until text.length) {
            val next = lightColor(index, center)
            if (next != color) {
                withStyle(SpanStyle(color = color)) { append(text.substring(start, index)) }
                start = index
                color = next
            }
        }
        withStyle(SpanStyle(color = color)) { append(text.substring(start)) }
    }
}

private fun lightColor(index: Int, center: Float): Color {
    val base = if (index < center) Palette.ink else Palette.ink4
    val distance = abs(index - center) / LightHalfChars
    val lift = (1f - distance * distance).coerceAtLeast(0f) * LightPeak
    return if (lift <= 0f) base else lerp(base, Palette.clay, lift)
}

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

val BubbleWidth = 258.dp

/**
 * 智能体气泡只剩正文与译文两种元素，朗读、翻译、收藏、复制重试删除平铺在它下面那条动作条里。
 * 气泡本身不接指针，正文就没有按下的底色与长按菜单，读它不改变任何状态。
 */
@Composable
fun EchoTurn(
    turn: Turn,
    translation: String?,
    expanded: Boolean,
    streaming: Boolean = false,
    streamingText: StateFlow<String>? = null,
    playbackState: (() -> PlaybackState)? = null,
    playbackSessionId: Long = 0L,
) {
    val bubbleShape = RoundedCornerShape(
        topStart = Radius.bubbleTail,
        topEnd = Radius.bubble,
        bottomEnd = Radius.bubble,
        bottomStart = Radius.bubble,
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier.width(BubbleWidth),
            shape = bubbleShape,
            color = Palette.card,
            border = BorderStroke(1.dp, Palette.hair),
        ) {
            StreamingProse(
                text = turn.text,
                style = Type.prose,
                // 高度按弹簧追：换行那 23 的高度差不再硬跳，底边钉在动作条上方，上沿连续抬。
                modifier = Modifier
                    .padding(start = 14.dp, end = 14.dp, top = 13.dp, bottom = 12.dp)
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
                color = Palette.tint,
                shape = RoundedCornerShape(Radius.chip),
                modifier = Modifier.width(BubbleWidth),
            ) {
                Text(
                    translation,
                    style = Type.translation,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
fun UserBubble(
    turn: Turn,
    onOpenReview: () -> Unit,
    onRetryAnalysis: () -> Unit,
    replyFailed: Boolean = false,
    onRetryReply: () -> Unit = {},
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
    ) {
        Box {
            Surface(
                color = Palette.tint,
                shape = RoundedCornerShape(
                    topStart = Radius.bubble,
                    topEnd = Radius.bubbleTail,
                    bottomEnd = Radius.bubble,
                    bottomStart = Radius.bubble,
                ),
                modifier = Modifier.widthIn(max = 268.dp),
            ) {
                Text(
                    turn.text,
                    style = Type.prose,
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 13.dp, bottom = 12.dp),
                )
            }
            ScoreBadge(
                turn = turn,
                onOpenReview = onOpenReview,
                onRetryAnalysis = onRetryAnalysis,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = BadgeTouchOut, y = BadgeTouchDrop),
            )
        }
        if (replyFailed) {
            Spacer(Modifier.height(18.dp))
            Pressable(
                shape = RoundedCornerShape(Radius.pill),
                resting = Palette.clayTint,
                contentDescription = "重试回复",
                onClick = onRetryReply,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = FluentIcons.Sync,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = Palette.clayDeep,
                    )
                    Text(
                        text = "重试回复",
                        style = Type.caption.copy(color = Palette.clayDeep),
                    )
                }
            }
        }
    }
}

/**
 * 综合分角标：白纸小片骑在气泡右下角的底边上，右沿内缩 2、下半 8 落在气泡外，
 * 用绝对定位的偏移画在气泡轮廓之外，因此不参与测量、不把气泡或列表撑高。
 * 数字按分数换色：85 以上鼠尾草、70 到 84 陶土深、70 以下危险色；分析失败时改写成「重试」。
 * 视觉框 35×21，外面那圈 11 的透明内缩把命中区撑到 57×43。
 */
private val BadgeShape = RoundedCornerShape(Radius.pill)
private val BadgeTouch = 11.dp
private val BadgeTouchOut = BadgeTouch - 2.dp
private val BadgeTouchDrop = BadgeTouch + 8.dp
private val BadgeShadow = Shadow(
    radius = 4.dp,
    color = Palette.shade,
    offset = DpOffset(0.dp, 1.dp),
)

@Composable
private fun ScoreBadge(
    turn: Turn,
    onOpenReview: () -> Unit,
    onRetryAnalysis: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val failed = turn.analysis == AnalysisStatus.Failed
    val score = turn.review?.overallScore
    if (score == null && !failed) return
    val ink = when {
        failed -> Palette.danger
        score!! >= 85 -> Palette.olive
        score >= 70 -> Palette.clayDeep
        else -> Palette.danger
    }
    Pressable(
        modifier = modifier,
        contentDescription = if (failed) "重新分析" else "本轮评测",
        onClick = { if (failed) onRetryAnalysis() else onOpenReview() },
    ) {
        Box(Modifier.padding(BadgeTouch)) {
            Box(
                modifier = Modifier
                    .dropShadow(BadgeShape, BadgeShadow)
                    .clip(BadgeShape)
                    .background(Palette.card)
                    .border(1.dp, Palette.hair, BadgeShape)
                    .height(21.dp)
                    .padding(horizontal = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (failed) "重试" else score.toString(),
                    style = Type.mono.copy(fontSize = 12.5.sp, lineHeight = 17.sp, color = ink),
                )
            }
        }
    }
}

@Composable
fun HintCard(text: String) {
    Surface(
        color = Palette.oliveTint,
        shape = RoundedCornerShape(Radius.card),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                FluentIcons.Bulb,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = Palette.olive,
            )
            Spacer(Modifier.width(Spacing.iconText))
            Text(
                text,
                style = Type.prose.copy(fontSize = 14.sp, lineHeight = 21.sp).let {
                    it.copy(fontStyle = FontStyle.Italic)
                },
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
            style = Type.mono.copy(color = Palette.clayDeep),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
    if (onClick == null) {
        Surface(
            color = Palette.clayTint,
            shape = RoundedCornerShape(Radius.chip),
        ) {
            label()
        }
    } else {
        Pressable(
            shape = RoundedCornerShape(Radius.chip),
            resting = Palette.clayTint,
            onClick = onClick,
        ) {
            label()
        }
    }
}
