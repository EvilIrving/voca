package com.voca.speaker.ui.review

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.domain.PhonemeIssue
import com.voca.speaker.domain.PronunciationReview
import com.voca.speaker.domain.ShadowState
import com.voca.speaker.ui.chat.formatClockShort
import com.voca.speaker.ui.component.NightAmbientCanvas
import com.voca.speaker.ui.component.NightButton
import com.voca.speaker.ui.component.NightButtonKind
import com.voca.speaker.ui.component.NightButtonSize
import com.voca.speaker.ui.component.NightCard
import com.voca.speaker.ui.component.NightIconButton
import com.voca.speaker.ui.component.NightIconButtonKind
import com.voca.speaker.ui.component.NightPill
import com.voca.speaker.ui.component.NightTopBar
import com.voca.speaker.ui.component.NightTopBarKind
import com.voca.speaker.ui.component.NightWaveBars
import com.voca.speaker.ui.component.SpeechTiming
import com.voca.speaker.ui.component.nightGlow
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

private const val ShadowWaveBarCount = 36

private val IdleWaveBars: List<Float> = List(ShadowWaveBarCount) { 0.12f }

private data class ConfettiDot(
    val nx: Float,
    val ny: Float,
    val color: Color,
    val diameter: Dp,
)

private data class ConfettiSquare(
    val nx: Float,
    val ny: Float,
    val color: Color,
    val size: Dp,
    val radius: Dp,
    val degrees: Float,
)

private val ResultDots = listOf(
    ConfettiDot(0.17f, 0.22f, Palette.lime, 10.dp),
    ConfettiDot(0.82f, 0.28f, Palette.pink, 12.dp),
    ConfettiDot(0.22f, 0.78f, Palette.lavender, 8.dp),
    ConfettiDot(0.79f, 0.78f, Palette.amber, 9.dp),
    ConfettiDot(0.11f, 0.52f, Palette.pink, 6.dp),
    ConfettiDot(0.89f, 0.56f, Palette.lime, 6.dp),
)

private val ResultSquares = listOf(
    ConfettiSquare(0.34f, 0.14f, Palette.lavender, 18.dp, 4.dp, 30f),
    ConfettiSquare(0.70f, 0.88f, Palette.lime, 14.dp, 3.dp, -20f),
)

@Composable
fun ShadowPracticeScreen(
    targetText: String,
    baseline: PronunciationReview?,
    shadowState: ShadowState,
    elapsedMs: Long,
    levels: FloatArray,
    levelFrame: Long,
    onDismiss: () -> Unit,
    onStart: (String) -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onSpeak: (String) -> Unit,
) {
    when (shadowState) {
        is ShadowState.Result -> ShadowResultView(
            result = shadowState.review,
            baseline = baseline,
            onDismiss = onDismiss,
            onRetry = onRetry,
            onSpeak = onSpeak,
        )

        ShadowState.Idle,
        is ShadowState.Recording,
        is ShadowState.Assessing,
        -> ShadowActiveView(
            targetText = targetText,
            shadowState = shadowState,
            elapsedMs = elapsedMs,
            levels = levels,
            levelFrame = levelFrame,
            onDismiss = onDismiss,
            onStart = onStart,
            onStop = onStop,
            onSpeak = onSpeak,
        )
    }
}

@Composable
private fun ShadowActiveView(
    targetText: String,
    shadowState: ShadowState,
    elapsedMs: Long,
    levels: FloatArray,
    levelFrame: Long,
    onDismiss: () -> Unit,
    onStart: (String) -> Unit,
    onStop: () -> Unit,
    onSpeak: (String) -> Unit,
) {
    val isRecording = shadowState is ShadowState.Recording
    val isAssessing = shadowState is ShadowState.Assessing

    val displayText = remember(targetText) { targetText.trim() }
    val cumulative = remember(displayText) { SpeechTiming.cumulativeWeights(displayText) }
    val estimatedMs = remember(cumulative) {
        val total = cumulative.lastOrNull() ?: 0f
        // 跟读语速略慢于合成朗读，放宽估计时长让高亮点亮更贴合真实开口节奏。
        (SpeechTiming.estimateDurationMs(total) * 1.25f).toLong().coerceAtLeast(1600L)
    }
    val highlightedSentence = remember(displayText, cumulative, estimatedMs, elapsedMs, shadowState) {
        buildProgressiveSentence(
            text = displayText,
            cumulative = cumulative,
            estimatedMs = estimatedMs,
            elapsedMs = elapsedMs,
            shadowState = shadowState,
        )
    }

    val pulseTransition = rememberInfiniteTransition(label = "shadowAssessPulse")
    val assessAlpha by pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "assessAlpha",
    )
    val assessPhase by pulseTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "assessPhase",
    )

    val waveLevels = remember(levelFrame, isRecording, isAssessing, assessPhase) {
        when {
            isRecording -> resampleLevels(levels, ShadowWaveBarCount)
            isAssessing -> List(ShadowWaveBarCount) { i ->
                val v = sin(assessPhase + i * 0.35f)
                (0.22f + 0.34f * abs(v)).coerceIn(0.12f, 0.72f)
            }

            else -> IdleWaveBars
        }
    }
    val waveProgress = when {
        isRecording -> (elapsedMs.toFloat() / estimatedMs.toFloat()).coerceIn(0.12f, 1f)
        isAssessing -> 1f
        else -> 0f
    }
    val currentAmplitude = remember(levelFrame, isRecording) {
        if (isRecording && levels.isNotEmpty()) levels.last().coerceIn(0f, 1f) else 0f
    }

    NightAmbientCanvas(
        topGlowColor = Palette.lime,
        topGlowAlpha = 0.20f,
        bottomGlowColor = Palette.lime,
        bottomGlowAlpha = 0.20f,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            NightTopBar(
                kind = NightTopBarKind.Close,
                title = "跟读",
                onLeadingClick = onDismiss,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 24.dp),
            ) {
                Spacer(Modifier.height(36.dp))

                Text(
                    text = highlightedSentence,
                    style = Type.nightTitle.copy(
                        fontSize = 30.sp,
                        lineHeight = 40.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(18.dp))

                NightIconButton(
                    icon = FluentIcons.Speaker,
                    contentDescription = "朗读示范",
                    kind = NightIconButtonKind.Surface,
                    size = 40.dp,
                    iconSize = 20.dp,
                    onClick = { onSpeak(targetText) },
                )

                Spacer(Modifier.weight(1f))

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isAssessing) {
                        Text(
                            text = "正在评测…",
                            style = Type.uiStrong.copy(
                                fontSize = 16.sp,
                                color = Palette.lime,
                            ),
                            modifier = Modifier.alpha(assessAlpha),
                        )
                    } else {
                        Text(
                            text = formatClockShort(if (isRecording) elapsedMs else 0L),
                            style = Type.mono.copy(
                                fontSize = 18.sp,
                                lineHeight = 24.sp,
                                fontWeight = FontWeight.Medium,
                                color = Palette.text2,
                            ),
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                NightWaveBars(
                    levels = waveLevels,
                    activeColor = if (isAssessing) Palette.lime.copy(alpha = 0.55f) else Palette.lime,
                    inactiveColor = Palette.text4,
                    progressRatio = waveProgress,
                    barWidth = 4.dp,
                    barGap = 4.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                )

                Spacer(Modifier.height(28.dp))
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 36.dp),
                contentAlignment = Alignment.Center,
            ) {
                ShadowOrb(
                    isRecording = isRecording,
                    isAssessing = isAssessing,
                    amplitude = currentAmplitude,
                    assessAlpha = assessAlpha,
                    onClick = {
                        when {
                            isRecording -> onStop()
                            !isAssessing -> onStart(targetText)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ShadowOrb(
    isRecording: Boolean,
    isAssessing: Boolean,
    amplitude: Float,
    assessAlpha: Float,
    onClick: () -> Unit,
) {
    val ringScale by animateFloatAsState(
        targetValue = if (isRecording) 1f + amplitude * 0.12f else 1f,
        animationSpec = tween(durationMillis = 120),
        label = "shadowRingScale",
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val sink by animateDpAsState(
        targetValue = if (pressed && !isAssessing) 2.dp else 0.dp,
        animationSpec = tween(90),
        label = "shadowOrbSink",
    )
    val ringAlpha = when {
        isRecording -> 0.25f
        isAssessing -> 0.25f * assessAlpha
        else -> 0.14f
    }

    Box(
        modifier = Modifier.size(170.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = ringScale
                    scaleY = ringScale
                },
        ) {
            val strokePx = 2.dp.toPx()
            drawCircle(
                color = Palette.lime.copy(alpha = ringAlpha),
                radius = (size.minDimension - strokePx) / 2f,
                style = Stroke(width = strokePx),
            )
        }

        Box(
            modifier = Modifier
                .offset(y = sink)
                .size(104.dp)
                .nightGlow(
                    color = Palette.lime,
                    alpha = if (isRecording) 0.65f else 0.48f,
                    radius = 36.dp,
                )
                .clip(CircleShape)
                .background(Palette.lime)
                .alpha(if (isAssessing) assessAlpha else 1f)
                .semantics {
                    contentDescription = when {
                        isRecording -> "停止跟读"
                        isAssessing -> "正在评测"
                        else -> "开始跟读"
                    }
                }
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = !isAssessing,
                    role = Role.Button,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (isRecording) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Palette.bg),
                )
            } else {
                Icon(
                    imageVector = FluentIcons.Mic,
                    contentDescription = null,
                    tint = Palette.bg,
                    modifier = Modifier.size(40.dp),
                )
            }
        }
    }
}

@Composable
private fun ShadowResultView(
    result: PronunciationReview,
    baseline: PronunciationReview?,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onSpeak: (String) -> Unit,
) {
    NightAmbientCanvas(
        topGlowColor = Palette.pink,
        topGlowAlpha = 0.30f,
        bottomGlowColor = Palette.lime,
        bottomGlowAlpha = 0.20f,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            NightTopBar(
                kind = NightTopBarKind.Close,
                title = "跟读",
                onLeadingClick = onDismiss,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ShadowResultHero(
                    resultKey = result,
                    score = result.score,
                    baselineScore = baseline?.score,
                )

                if (result.accuracy != null || result.fluency != null || result.prosody != null) {
                    NightCard(
                        modifier = Modifier.fillMaxWidth(),
                        fill = Palette.s1,
                        borderColor = null,
                        radius = 22.dp,
                        padding = 16.dp,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            result.accuracy?.let { value ->
                                NightMetricBar(
                                    label = "准确",
                                    value = value,
                                    delta = baseline?.accuracy?.let { value - it },
                                )
                            }
                            result.fluency?.let { value ->
                                NightMetricBar(
                                    label = "流利",
                                    value = value,
                                    delta = baseline?.fluency?.let { value - it },
                                )
                            }
                            result.prosody?.let { value ->
                                NightMetricBar(
                                    label = "韵律",
                                    value = value,
                                    delta = baseline?.prosody?.let { value - it },
                                )
                            }
                        }
                    }
                }

                val firstIssue = result.phonemes.firstOrNull()
                if (firstIssue != null) {
                    ShadowPhonemeTipCard(
                        issue = firstIssue,
                        onSpeak = { onSpeak(firstIssue.word) },
                    )
                } else if (result.note.isNotBlank()) {
                    NightCard(
                        modifier = Modifier.fillMaxWidth(),
                        fill = Palette.s1,
                        borderColor = null,
                        radius = 20.dp,
                        padding = 14.dp,
                    ) {
                        Text(
                            text = result.note,
                            style = Type.nightBody.copy(
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.Medium,
                                color = Palette.text2,
                            ),
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                NightButton(
                    label = "再来一次",
                    onClick = onRetry,
                    kind = NightButtonKind.Secondary,
                    size = NightButtonSize.L,
                    icon = FluentIcons.Retry,
                    modifier = Modifier.weight(1f),
                )
                NightButton(
                    label = "完成",
                    onClick = onDismiss,
                    kind = NightButtonKind.Primary,
                    size = NightButtonSize.L,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ShadowResultHero(
    resultKey: Any,
    score: Int,
    baselineScore: Int?,
) {
    val clamped = score.coerceIn(0, 100)
    val scoreAnim = remember(resultKey) { Animatable(0f) }
    val scoreScale = remember(resultKey) { Animatable(1f) }
    val deltaScale = remember(resultKey) { Animatable(0f) }
    val confettiProgress = remember(resultKey) { Animatable(0f) }

    LaunchedEffect(resultKey) {
        launch {
            confettiProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            )
        }
        launch {
            scoreAnim.animateTo(
                targetValue = clamped.toFloat(),
                animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
            )
            scoreScale.animateTo(1.08f, tween(durationMillis = 100, easing = FastOutSlowInEasing))
            scoreScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.6f,
                    stiffness = 420f,
                ),
            )
        }
        launch {
            delay(460)
            deltaScale.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            )
        }
    }

    val delta = baselineScore?.let { clamped - it }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(236.dp),
        contentAlignment = Alignment.Center,
    ) {
        ConfettiCanvas(
            progress = confettiProgress.value,
            modifier = Modifier.fillMaxSize(),
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = scoreAnim.value.roundToInt().toString(),
                    style = Type.nightDisplay.copy(
                        fontSize = 116.sp,
                        lineHeight = 120.sp,
                        letterSpacing = (-4).sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Palette.pink,
                    ),
                    modifier = Modifier.graphicsLayer {
                        scaleX = scoreScale.value
                        scaleY = scoreScale.value
                    },
                )
                if (delta != null) {
                    val pillModifier = Modifier
                        .padding(start = 6.dp, top = 18.dp)
                        .graphicsLayer {
                            scaleX = deltaScale.value
                            scaleY = deltaScale.value
                            alpha = deltaScale.value.coerceIn(0f, 1f)
                        }
                    when {
                        delta > 0 -> NightPill(
                            label = "+$delta",
                            height = 34.dp,
                            horizontalPadding = 12.dp,
                            fill = Palette.lime,
                            contentColor = Palette.bg,
                            icon = FluentIcons.Up,
                            iconTint = Palette.bg,
                            iconSize = 16.dp,
                            textStyle = Type.uiStrong.copy(
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            modifier = pillModifier,
                        )

                        delta < 0 -> NightPill(
                            label = "$delta",
                            height = 30.dp,
                            horizontalPadding = 12.dp,
                            fill = Palette.dangerTint,
                            contentColor = Palette.danger,
                            textStyle = Type.uiStrong.copy(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                            modifier = pillModifier,
                        )

                        else -> NightPill(
                            label = "持平",
                            height = 30.dp,
                            horizontalPadding = 12.dp,
                            fill = Palette.s2,
                            contentColor = Palette.text2,
                            textStyle = Type.nightLabel.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            modifier = pillModifier,
                        )
                    }
                }
            }
            Text(
                text = "发音",
                style = Type.uiStrong.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Palette.text3,
                ),
            )
        }
    }
}

@Composable
private fun ConfettiCanvas(
    progress: Float,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        if (progress <= 0f) return@Canvas
        val origin = Offset(size.width * 0.5f, size.height * 0.45f)
        val alpha = (progress * 1.4f).coerceIn(0f, 1f)
        val scale = 0.35f + 0.65f * progress

        ResultDots.forEach { dot ->
            val target = Offset(size.width * dot.nx, size.height * dot.ny)
            val center = Offset(
                x = origin.x + (target.x - origin.x) * progress,
                y = origin.y + (target.y - origin.y) * progress,
            )
            val radius = (dot.diameter.toPx() / 2f) * scale
            val glowRadius = radius * 2.4f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        dot.color.copy(alpha = 0.45f * alpha),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = glowRadius,
                ),
                radius = glowRadius,
                center = center,
            )
            drawCircle(
                color = dot.color.copy(alpha = alpha),
                radius = radius,
                center = center,
            )
        }

        ResultSquares.forEach { sq ->
            val target = Offset(size.width * sq.nx, size.height * sq.ny)
            val center = Offset(
                x = origin.x + (target.x - origin.x) * progress,
                y = origin.y + (target.y - origin.y) * progress,
            )
            val side = sq.size.toPx() * scale
            val corner = sq.radius.toPx() * scale
            val spin = sq.degrees * (0.4f + 0.6f * progress)
            rotate(degrees = spin, pivot = center) {
                drawRoundRect(
                    color = sq.color.copy(alpha = alpha),
                    topLeft = Offset(center.x - side / 2f, center.y - side / 2f),
                    size = Size(side, side),
                    cornerRadius = CornerRadius(corner, corner),
                )
            }
        }
    }
}

@Composable
private fun ShadowPhonemeTipCard(
    issue: PhonemeIssue,
    onSpeak: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Palette.s1,
        shape = RoundedCornerShape(20.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (issue.phonetic.isNotBlank()) {
                Text(
                    text = issue.phonetic,
                    style = Type.nightIpa.copy(fontSize = 18.sp, color = Palette.pink),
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
}

private fun buildProgressiveSentence(
    text: String,
    cumulative: FloatArray,
    estimatedMs: Long,
    elapsedMs: Long,
    shadowState: ShadowState,
): AnnotatedString {
    if (text.isEmpty()) return AnnotatedString("")
    if (shadowState !is ShadowState.Recording) {
        return buildAnnotatedString {
            withStyle(SpanStyle(color = Palette.text1)) { append(text) }
        }
    }
    val cursor = SpeechTiming.cursorFor(
        cumulative = cumulative,
        playedMs = elapsedMs,
        enqueuedMs = estimatedMs,
        audioStreaming = false,
    )
    return buildAnnotatedString {
        var idx = 0
        val len = text.length
        while (idx < len) {
            val isSpace = text[idx].isWhitespace()
            var end = idx + 1
            while (end < len && text[end].isWhitespace() == isSpace) {
                end++
            }
            val token = text.substring(idx, end)
            val color = when {
                isSpace -> if (cursor >= end) Palette.text1 else Palette.text4
                cursor >= end -> Palette.text1
                cursor >= idx -> Palette.lime
                else -> Palette.text4
            }
            withStyle(SpanStyle(color = color)) { append(token) }
            idx = end
        }
    }
}

private fun resampleLevels(levels: FloatArray, count: Int): List<Float> {
    if (count <= 0) return emptyList()
    if (levels.isEmpty()) return List(count) { 0.12f }
    val last = levels.lastIndex
    return List(count) { i ->
        val pos = if (count == 1) 0f else i.toFloat() * last / (count - 1)
        val lo = pos.toInt().coerceIn(0, last)
        val hi = (lo + 1).coerceAtMost(last)
        val frac = pos - lo
        val raw = levels[lo] * (1f - frac) + levels[hi] * frac
        (0.14f + raw.coerceIn(0f, 1f) * 0.86f).coerceIn(0.12f, 1f)
    }
}
