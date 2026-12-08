package com.voca.speaker.ui.review

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.domain.DiffMark
import com.voca.speaker.domain.DiffSpan
import com.voca.speaker.domain.GrammarFix
import com.voca.speaker.domain.PhonemeIssue
import com.voca.speaker.domain.PronunciationReview
import com.voca.speaker.domain.Register
import com.voca.speaker.domain.ShadowState
import com.voca.speaker.domain.Turn
import com.voca.speaker.domain.WordScore
import com.voca.speaker.domain.diffSentence
import com.voca.speaker.ui.chat.formatClockShort
import com.voca.speaker.ui.component.NightButton
import com.voca.speaker.ui.component.NightButtonKind
import com.voca.speaker.ui.component.NightButtonSize
import com.voca.speaker.ui.component.NightCard
import com.voca.speaker.ui.component.NightIconButton
import com.voca.speaker.ui.component.NightIconButtonKind
import com.voca.speaker.ui.component.NightPill
import com.voca.speaker.ui.component.NightSegmented
import com.voca.speaker.ui.component.NightSheetHeader
import com.voca.speaker.ui.component.NightWaveBars
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Type
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val SheetScrim = Color.Black.copy(alpha = 0.50f)

private val OriginalChangedSpan = SpanStyle(
    color = Palette.danger,
    fontWeight = FontWeight.Medium,
)

private val RewriteChangedSpan = SpanStyle(
    color = Palette.lime,
    fontWeight = FontWeight.Bold,
)

private val WordExtractRegex = Regex("[A-Za-z]+(?:['’\\-][A-Za-z]+)*")

private val StaticWave28: List<Float> = List(28) { i ->
    (0.25 + 0.75 * abs(sin(i * 0.9) * cos(i * 0.37 + 1.0))).toFloat()
}

@Suppress("UNUSED_PARAMETER")
@Composable
fun ReviewSheet(
    turn: Turn,
    roundNumber: Int = 1,
    onDismiss: () -> Unit,
    onSaveToVocab: () -> Unit,
    onContinue: () -> Unit,
    onReplay: () -> Unit = {},
    onSpeak: (String) -> Unit = {},
    onOpenShadow: (targetText: String, baseline: PronunciationReview?) -> Unit = { _, _ -> },
    shadowState: ShadowState = ShadowState.Idle,
    onStartShadow: (String) -> Unit = {},
    onStopShadow: () -> Unit = {},
    onCancelShadow: () -> Unit = {},
) {
    val review = turn.review ?: return
    DisposableEffect(turn.id) {
        onDispose { onCancelShadow() }
    }

    var register by remember(turn.id) { mutableStateOf(Register.Idiomatic) }
    val rewrite = review.rewrites.firstOrNull { it.register == register } ?: review.rewrites.firstOrNull()
    val diff = remember(review.original, rewrite?.text) {
        rewrite?.text?.let { diffSentence(review.original, it) }
    }
    val originalText = remember(diff, review.original) {
        if (diff != null && diff.hasDiff) diffAnnotated(diff.original, OriginalChangedSpan)
        else AnnotatedString(review.original)
    }
    val rewriteText = remember(diff, rewrite?.text) {
        val text = rewrite?.text.orEmpty()
        if (diff != null && diff.hasDiff) diffAnnotated(diff.rewrite, RewriteChangedSpan)
        else AnnotatedString(text)
    }
    val grammarNote = review.grammar.note.trim()
    val pronunciation = review.pronunciation
    val wordScores = remember(pronunciation, review.original) {
        pronunciation?.let { deriveWordScores(it, review.original) }.orEmpty()
    }
    val sheetTitle = if (roundNumber > 0) "第 $roundNumber 回合" else "本轮评测"
    val maxSheetHeight = LocalConfiguration.current.screenHeightDp.dp * 0.9f
    val sheetShape = RoundedCornerShape(topStart = Radius.sheet, topEnd = Radius.sheet)

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(SheetScrim)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .clip(sheetShape)
                .background(Palette.bg)
                .drawBehind {
                    val radius = size.width * 0.62f
                    val center = Offset(size.width * 0.88f, 0f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Palette.pink.copy(alpha = 0.16f),
                                Palette.pink.copy(alpha = 0.05f),
                                Color.Transparent,
                            ),
                            center = center,
                            radius = radius,
                        ),
                        radius = radius,
                        center = center,
                    )
                }
                .border(1.dp, Palette.strokeSubtle, sheetShape)
                // 吞掉抽屉空白处的点击，避免透传到背后遮罩误关闭。
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            NightSheetHeader(
                title = sheetTitle,
                onClose = onDismiss,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 10.dp),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                OriginalReplayCard(
                    originalText = originalText,
                    durationMs = turn.durationMs,
                    onReplay = onReplay,
                )

                DualGaugeRow(
                    pronunciationScore = pronunciation?.score,
                    grammarScore = review.grammar.score,
                )

                if (pronunciation != null &&
                    (pronunciation.accuracy != null || pronunciation.fluency != null || pronunciation.prosody != null)
                ) {
                    NightCard(
                        modifier = Modifier.fillMaxWidth(),
                        fill = Palette.s1,
                        borderColor = null,
                        radius = 22.dp,
                        padding = 16.dp,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            pronunciation.accuracy?.let { NightMetricBar(label = "准确", value = it) }
                            pronunciation.fluency?.let { NightMetricBar(label = "流利", value = it) }
                            pronunciation.prosody?.let { NightMetricBar(label = "韵律", value = it) }
                        }
                    }
                }

                if (pronunciation != null && (wordScores.isNotEmpty() || pronunciation.phonemes.isNotEmpty())) {
                    WordHeatmapCard(
                        words = wordScores,
                        phonemes = pronunciation.phonemes,
                        onSpeak = onSpeak,
                    )
                }

                GrammarCard(
                    issues = review.grammar.issues,
                    note = grammarNote,
                )

                if (rewrite != null) {
                    NightSegmented(
                        leftLabel = Register.Idiomatic.label,
                        rightLabel = Register.Advanced.label,
                        leftSelected = register == Register.Idiomatic,
                        onSelectLeft = {
                            if (register != Register.Idiomatic) {
                                onCancelShadow()
                                register = Register.Idiomatic
                            }
                        },
                        onSelectRight = {
                            if (register != Register.Advanced) {
                                onCancelShadow()
                                register = Register.Advanced
                            }
                        },
                    )
                    RewriteCard(
                        rewriteText = rewriteText,
                        gloss = rewrite.gloss,
                        onSpeak = { onSpeak(rewrite.text) },
                        onOpenShadow = { onOpenShadow(rewrite.text, pronunciation) },
                    )
                }

                Spacer(Modifier.height(6.dp))
            }

            PinnedSheetFooter(
                onContinue = onContinue,
                onSaveToVocab = onSaveToVocab,
            )
        }
    }
}

/**
 * 发音分项条（对应夜光组件 MetricBar）：左标签、粉进度条、等宽分值，跟读后追加青柠涨幅。
 */
@Composable
fun NightMetricBar(
    label: String,
    value: Int,
    delta: Int? = null,
    modifier: Modifier = Modifier,
) {
    val clamped = value.coerceIn(0, 100)
    val fillFraction = remember(clamped) { Animatable(0f) }
    LaunchedEffect(clamped) {
        fillFraction.animateTo(
            targetValue = clamped / 100f,
            animationSpec = tween(durationMillis = 550, easing = FastOutSlowInEasing),
        )
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = Type.nightLabel.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = Palette.text3,
            ),
            modifier = Modifier.width(32.dp),
            maxLines = 1,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Palette.text1.copy(alpha = 0.07f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fillFraction.value)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Palette.pink),
            )
        }
        Text(
            text = clamped.toString(),
            style = Type.mono.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Palette.text1,
            ),
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 24.dp),
            maxLines = 1,
        )
        if (delta != null) {
            val deltaText = if (delta > 0) "+$delta" else delta.toString()
            val deltaColor = when {
                delta > 0 -> Palette.lime
                delta < 0 -> Palette.danger
                else -> Palette.text3
            }
            Text(
                text = deltaText,
                style = Type.nightLabel.copy(
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = deltaColor,
                ),
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 26.dp),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun OriginalReplayCard(
    originalText: AnnotatedString,
    durationMs: Long,
    onReplay: () -> Unit,
) {
    NightCard(
        modifier = Modifier.fillMaxWidth(),
        fill = Palette.s1,
        borderColor = null,
        radius = 22.dp,
        padding = 14.dp,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NightIconButton(
                    icon = FluentIcons.Play,
                    contentDescription = "复听原文",
                    kind = NightIconButtonKind.Solid,
                    size = 40.dp,
                    iconSize = 18.dp,
                    onClick = onReplay,
                )
                NightWaveBars(
                    levels = StaticWave28,
                    activeColor = Palette.lime,
                    barWidth = 3.dp,
                    barGap = 2.dp,
                    modifier = Modifier
                        .weight(1f)
                        .height(26.dp),
                )
                Text(
                    text = formatClockShort(durationMs),
                    style = Type.mono.copy(fontSize = 12.sp, color = Palette.text3),
                )
            }
            Text(
                text = originalText,
                style = Type.nightChat.copy(
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = Palette.text2,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun DualGaugeRow(
    pronunciationScore: Int?,
    grammarScore: Int,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (pronunciationScore != null) {
            ScoreGaugeCard(
                label = "发音",
                score = pronunciationScore,
                accent = Palette.pink,
                modifier = Modifier.weight(1f),
            )
            ScoreGaugeCard(
                label = "语法",
                score = grammarScore,
                accent = Palette.lavender,
                modifier = Modifier.weight(1f),
            )
        } else {
            ScoreGaugeCard(
                label = "语法",
                score = grammarScore,
                accent = Palette.lavender,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ScoreGaugeCard(
    label: String,
    score: Int,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val clamped = score.coerceIn(0, 100)
    val animated = remember(clamped) { Animatable(0f) }
    LaunchedEffect(clamped) {
        animated.animateTo(
            targetValue = clamped / 100f,
            animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        )
    }

    Surface(
        modifier = modifier,
        color = Palette.s1,
        shape = RoundedCornerShape(26.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier.size(96.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokePx = 8.dp.toPx()
                    val inset = strokePx / 2f
                    val arcSize = Size(size.width - strokePx, size.height - strokePx)
                    drawArc(
                        color = Palette.text1.copy(alpha = 0.07f),
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokePx),
                    )
                    val sweep = 360f * animated.value
                    if (sweep > 0f) {
                        drawArc(
                            color = accent,
                            startAngle = -90f,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round),
                        )
                    }
                }
                Text(
                    text = (animated.value * 100f).roundToInt().toString(),
                    style = Type.nightDisplay.copy(
                        fontSize = 34.sp,
                        lineHeight = 38.sp,
                        letterSpacing = (-0.5).sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Palette.text1,
                    ),
                )
            }
            Text(
                text = label,
                style = Type.nightLabel.copy(
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                ),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordHeatmapCard(
    words: List<WordScore>,
    phonemes: List<PhonemeIssue>,
    onSpeak: (String) -> Unit,
) {
    NightCard(
        modifier = Modifier.fillMaxWidth(),
        fill = Palette.s1,
        borderColor = null,
        radius = 22.dp,
        padding = 16.dp,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (words.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    words.forEach { item ->
                        WordHeatChip(
                            word = item.word,
                            score = item.score,
                            onClick = { onSpeak(item.word) },
                        )
                    }
                }
            }
            phonemes.forEach { issue ->
                PhonemeTipRow(issue = issue, onSpeak = { onSpeak(issue.word) })
            }
        }
    }
}

@Composable
private fun WordHeatChip(
    word: String,
    score: Int,
    onClick: () -> Unit,
) {
    val (fill, contentColor) = when {
        score < 65 -> Palette.pink to Palette.bg
        score < 75 -> Palette.pink.copy(alpha = 0.35f) to Palette.text1
        else -> Palette.s3 to Palette.text2
    }
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(Radius.pill))
            .background(fill)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = word,
            style = Type.nightChat.copy(
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = contentColor,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun PhonemeTipRow(
    issue: PhonemeIssue,
    onSpeak: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Palette.pink.copy(alpha = 0.10f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (issue.phonetic.isNotBlank()) {
            Text(
                text = issue.phonetic,
                style = Type.nightIpa.copy(fontSize = 15.sp, color = Palette.pink),
            )
        }
        Text(
            text = issue.note,
            style = Type.nightBody.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = Palette.text2,
            ),
            modifier = Modifier.weight(1f),
        )
        NightIconButton(
            icon = FluentIcons.Speaker,
            contentDescription = "朗读 ${issue.word}",
            size = 32.dp,
            iconSize = 16.dp,
            fillOverride = Palette.pink.copy(alpha = 0.18f),
            tintOverride = Palette.pink,
            onClick = onSpeak,
        )
    }
}

@Composable
private fun GrammarCard(
    issues: List<GrammarFix>,
    note: String,
) {
    NightCard(
        modifier = Modifier.fillMaxWidth(),
        fill = Palette.lavender.copy(alpha = 0.08f),
        borderColor = Palette.lavender.copy(alpha = 0.25f),
        radius = 22.dp,
        padding = 16.dp,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "语法",
                    style = Type.uiStrong.copy(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Palette.lavender,
                    ),
                    modifier = Modifier.weight(1f),
                )
                NightPill(
                    label = if (issues.isNotEmpty()) "${issues.size} 处" else "✓",
                    height = 24.dp,
                    horizontalPadding = 10.dp,
                    fill = Palette.lavender,
                    contentColor = Palette.bg,
                    textStyle = Type.nightLabel.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
            issues.forEach { fix ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = Palette.danger, fontWeight = FontWeight.SemiBold)) {
                                append(fix.original)
                            }
                            withStyle(SpanStyle(color = Palette.text3)) {
                                append("  →  ")
                            }
                            withStyle(SpanStyle(color = Palette.lime, fontWeight = FontWeight.SemiBold)) {
                                append(fix.fixed)
                            }
                        },
                        style = Type.nightChat.copy(
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    if (fix.reason.isNotBlank()) {
                        Text(
                            text = fix.reason,
                            style = Type.nightBody.copy(
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = Palette.text3,
                            ),
                        )
                    }
                }
            }
            if (note.isNotEmpty()) {
                Text(
                    text = note,
                    style = Type.nightBody.copy(
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = Palette.text2,
                    ),
                )
            }
        }
    }
}

@Composable
private fun RewriteCard(
    rewriteText: AnnotatedString,
    gloss: String,
    onSpeak: () -> Unit,
    onOpenShadow: () -> Unit,
) {
    NightCard(
        modifier = Modifier.fillMaxWidth(),
        fill = Palette.s1,
        borderColor = Palette.lime.copy(alpha = 0.30f),
        radius = 22.dp,
        padding = 16.dp,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = rewriteText,
                style = Type.nightChat.copy(
                    fontSize = 18.sp,
                    lineHeight = 26.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Palette.text1,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            if (gloss.isNotBlank()) {
                Text(
                    text = gloss,
                    style = Type.nightBody.copy(
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = Palette.text3,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                NightButton(
                    label = "朗读",
                    onClick = onSpeak,
                    kind = NightButtonKind.Secondary,
                    size = NightButtonSize.M,
                    icon = FluentIcons.Speaker,
                    modifier = Modifier.weight(1f),
                )
                NightButton(
                    label = "跟读",
                    onClick = onOpenShadow,
                    kind = NightButtonKind.Tint,
                    size = NightButtonSize.M,
                    icon = FluentIcons.Mic,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun PinnedSheetFooter(
    onContinue: () -> Unit,
    onSaveToVocab: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(12.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Palette.bg),
                    ),
                ),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Palette.bg)
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            NightButton(
                label = "继续对话",
                onClick = onContinue,
                kind = NightButtonKind.Secondary,
                size = NightButtonSize.L,
                modifier = Modifier.weight(1f),
            )
            NightButton(
                label = "收进语块",
                onClick = onSaveToVocab,
                kind = NightButtonKind.Primary,
                size = NightButtonSize.L,
                icon = FluentIcons.Bookmark,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private fun deriveWordScores(
    pronunciation: PronunciationReview,
    original: String,
): List<WordScore> {
    if (pronunciation.words.isNotEmpty()) return pronunciation.words
    val badWords = pronunciation.phonemes
        .map { it.word.trim().lowercase() }
        .filter { it.isNotEmpty() }
        .toSet()
    return WordExtractRegex.findAll(original).map { match ->
        val word = match.value
        val score = if (word.lowercase() in badWords) 58 else 85
        WordScore(word = word, score = score)
    }.toList()
}

private fun diffAnnotated(spans: List<DiffSpan>, changedStyle: SpanStyle): AnnotatedString =
    buildAnnotatedString {
        spans.forEach { span ->
            if (span.mark == DiffMark.Changed) {
                withStyle(changedStyle) { append(span.text) }
            } else {
                append(span.text)
            }
        }
    }
