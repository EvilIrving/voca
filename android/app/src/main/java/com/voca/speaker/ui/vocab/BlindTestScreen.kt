package com.voca.speaker.ui.vocab

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voca.speaker.domain.BlindOutcome
import com.voca.speaker.domain.BlindTestItem
import com.voca.speaker.domain.BlindTestState
import com.voca.speaker.domain.ScaffoldStep
import com.voca.speaker.ui.component.NightAmbientCanvas
import com.voca.speaker.ui.component.NightButton
import com.voca.speaker.ui.component.NightButtonKind
import com.voca.speaker.ui.component.NightButtonSize
import com.voca.speaker.ui.component.NightField
import com.voca.speaker.ui.component.NightIconButton
import com.voca.speaker.ui.component.NightIconButtonKind
import com.voca.speaker.ui.component.NightPill
import com.voca.speaker.ui.component.NightTopBar
import com.voca.speaker.ui.component.NightTopBarKind
import com.voca.speaker.ui.component.NightWaveBars
import com.voca.speaker.ui.component.nightGlow
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type
import com.voca.speaker.ui.theme.VocaMotion

// 区分轻点启停与按住松手结束的时间边界：超过阈值视为按住说话，松手直接提交。
private const val HOLD_THRESHOLD_MS = 380L
private const val WAVE_BAR_COUNT = 24

@Composable
fun BlindTestScreen(
    state: BlindTestState,
    recording: Boolean,
    transcribing: Boolean,
    elapsedMs: Long,
    levels: FloatArray,
    levelFrame: Long,
    onDismiss: () -> Unit,
    onRevealScaffold: (ScaffoldStep) -> Unit,
    onStartVoice: () -> Boolean,
    onStopVoice: (cancelled: Boolean) -> Unit,
    onSubmitText: (String) -> Unit,
    onSkip: () -> Unit,
    onRestart: () -> Unit,
) {
    when {
        state.finished -> BlindTestResultScreen(
            items = state.items,
            onDismiss = onDismiss,
            onRestart = onRestart,
        )
        state.loading -> BlindTestLoadingView(onDismiss = onDismiss)
        state.items.isEmpty() -> BlindTestEmptyView(onDismiss = onDismiss)
        else -> BlindTestActiveView(
            state = state,
            recording = recording,
            transcribing = transcribing,
            elapsedMs = elapsedMs,
            levels = levels,
            levelFrame = levelFrame,
            onDismiss = onDismiss,
            onRevealScaffold = onRevealScaffold,
            onStartVoice = onStartVoice,
            onStopVoice = onStopVoice,
            onSubmitText = onSubmitText,
            onSkip = onSkip,
        )
    }
}

@Composable
private fun BlindTestLoadingView(onDismiss: () -> Unit) {
    NightAmbientCanvas(topGlowColor = Palette.pink, topGlowAlpha = 0.25f) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .navigationBarsPadding(),
        ) {
            NightTopBar(
                kind = NightTopBarKind.Close,
                title = "盲测",
                onLeadingClick = onDismiss,
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                StatusStrip(dotColor = Palette.pink, label = "正在准备场景…")
            }
        }
    }
}

@Composable
private fun BlindTestEmptyView(onDismiss: () -> Unit) {
    NightAmbientCanvas(topGlowColor = Palette.pink, topGlowAlpha = 0.25f) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .navigationBarsPadding(),
        ) {
            NightTopBar(
                kind = NightTopBarKind.Close,
                title = "盲测",
                onLeadingClick = onDismiss,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.screen),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
            ) {
                Text(
                    text = "还没有可盲测的语块",
                    style = Type.nightBody.copy(color = Palette.text3),
                )
                NightButton(
                    label = "返回",
                    kind = NightButtonKind.Secondary,
                    size = NightButtonSize.M,
                    onClick = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun BlindTestActiveView(
    state: BlindTestState,
    recording: Boolean,
    transcribing: Boolean,
    elapsedMs: Long,
    levels: FloatArray,
    levelFrame: Long,
    onDismiss: () -> Unit,
    onRevealScaffold: (ScaffoldStep) -> Unit,
    onStartVoice: () -> Boolean,
    onStopVoice: (cancelled: Boolean) -> Unit,
    onSubmitText: (String) -> Unit,
    onSkip: () -> Unit,
) {
    val safeIndex = state.currentIndex.coerceIn(0, state.items.lastIndex)
    val item = state.items[safeIndex]

    var textMode by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var previewStep by remember { mutableStateOf<ScaffoldStep?>(null) }

    LaunchedEffect(safeIndex, item.revealedStep) {
        previewStep = null
    }
    LaunchedEffect(safeIndex) {
        draft = ""
    }

    val activeHintStep = previewStep ?: item.revealedStep

    NightAmbientCanvas(
        topGlowColor = Palette.pink,
        topGlowAlpha = 0.25f,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            NightTopBar(
                kind = NightTopBarKind.Close,
                title = "盲测 ${safeIndex + 1} / ${state.items.size.coerceAtLeast(1)}",
                onLeadingClick = onDismiss,
            )

            Spacer(Modifier.height(6.dp))
            ProgressSegments(
                total = state.items.size,
                currentIndex = safeIndex,
                modifier = Modifier.padding(horizontal = 24.dp),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
            ) {
                Spacer(Modifier.height(24.dp))
                ScenarioCard(item = item)

                Spacer(Modifier.height(24.dp))
                Text(text = "提示", style = Type.sectionLabel)
                Spacer(Modifier.height(10.dp))
                ScaffoldRow(
                    revealedStep = item.revealedStep,
                    onReveal = { step ->
                        previewStep = null
                        onRevealScaffold(step)
                    },
                    onInspectUsed = { step -> previewStep = step },
                )

                var carriedHintStep by remember(item.card.id) { mutableStateOf(activeHintStep) }
                if (activeHintStep != null) carriedHintStep = activeHintStep
                AnimatedVisibility(
                    visible = activeHintStep != null,
                    enter = expandVertically(VocaMotion.popupSizeSpec) + fadeIn(VocaMotion.popupProgressSpec),
                    exit = shrinkVertically(VocaMotion.popupSizeSpec) + fadeOut(VocaMotion.popupProgressSpec),
                ) {
                    (activeHintStep ?: carriedHintStep)?.let { step ->
                        HintCard(
                            text = scaffoldHintText(item, step),
                            modifier = Modifier.padding(top = 14.dp),
                        )
                    }
                }

                Spacer(Modifier.height(20.dp))
            }

            if (recording) {
                LiveRecordingBar(
                    elapsedMs = elapsedMs,
                    levels = levels,
                    levelFrame = levelFrame,
                    onCancel = { onStopVoice(true) },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
            } else if (transcribing) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    StatusStrip(dotColor = Palette.lime, label = "正在转写…")
                }
            }

            if (textMode && !recording) {
                InlineTextAnswerBar(
                    draft = draft,
                    enabled = !transcribing,
                    onDraftChange = { draft = it },
                    onSwitchToVoice = { textMode = false },
                    onSubmit = {
                        val cleaned = draft.trim()
                        if (cleaned.isNotEmpty() && !transcribing) {
                            draft = ""
                            textMode = false
                            onSubmitText(cleaned)
                        }
                    },
                )
            } else {
                BlindVoiceDock(
                    recording = recording,
                    transcribing = transcribing,
                    onOpenKeyboard = { textMode = true },
                    onStartVoice = onStartVoice,
                    onStopVoice = onStopVoice,
                    onSkip = onSkip,
                )
            }
        }
    }
}

@Composable
private fun ProgressSegments(
    total: Int,
    currentIndex: Int,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(total.coerceAtLeast(1)) { index ->
            val lit = index <= currentIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (lit) Palette.pink else Palette.text1.copy(alpha = 0.10f)),
            )
        }
    }
}

@Composable
private fun ScenarioCard(item: BlindTestItem) {
    val shape = RoundedCornerShape(28.dp)
    val words = remember(item.card.word) {
        item.card.word.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    }
    val revealed = item.revealedStep == ScaffoldStep.Full

    Surface(
        color = Palette.s1,
        shape = shape,
        border = BorderStroke(1.5.dp, Palette.violet.copy(alpha = 0.50f)),
        modifier = Modifier
            .fillMaxWidth()
            .nightGlow(Palette.violet, alpha = 0.25f, radius = 28.dp),
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            NightPill(
                label = "场景",
                height = 26.dp,
                horizontalPadding = 12.dp,
                fill = Palette.violet.copy(alpha = 0.25f),
                contentColor = Palette.lavender,
                textStyle = Type.nightLabel.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            Text(
                text = item.scenario,
                style = Type.nightChat.copy(
                    fontSize = 18.sp,
                    lineHeight = 27.sp,
                    fontWeight = FontWeight.Medium,
                    color = Palette.text1,
                ),
            )
            if (words.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    words.forEach { word ->
                        if (revealed) {
                            Box(
                                modifier = Modifier
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Palette.pink.copy(alpha = 0.25f))
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = word,
                                    style = Type.nightLabel.copy(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Palette.text1,
                                    ),
                                )
                            }
                        } else {
                            val blockWidth = (word.length * 9 + 18).coerceIn(36, 88).dp
                            Box(
                                modifier = Modifier
                                    .size(width = blockWidth, height = 22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Palette.pink.copy(alpha = 0.25f)),
                            )
                        }
                    }
                }
            }
        }
    }
}

private enum class ScaffoldChipState { Used, Next, Locked }

@Composable
private fun ScaffoldRow(
    revealedStep: ScaffoldStep?,
    onReveal: (ScaffoldStep) -> Unit,
    onInspectUsed: (ScaffoldStep) -> Unit,
) {
    val revealedOrdinal = revealedStep?.ordinal ?: -1
    val entries = listOf(
        ScaffoldStep.Context to "情境",
        ScaffoldStep.FirstWord to "首词",
        ScaffoldStep.Full to "完整",
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        entries.forEach { (step, label) ->
            val chipState = when {
                step.ordinal <= revealedOrdinal -> ScaffoldChipState.Used
                step.ordinal == revealedOrdinal + 1 -> ScaffoldChipState.Next
                else -> ScaffoldChipState.Locked
            }
            ScaffoldChip(
                label = label,
                state = chipState,
                onClick = {
                    when (chipState) {
                        ScaffoldChipState.Next -> onReveal(step)
                        ScaffoldChipState.Used -> onInspectUsed(step)
                        ScaffoldChipState.Locked -> Unit
                    }
                },
            )
        }
    }
}

@Composable
private fun ScaffoldChip(
    label: String,
    state: ScaffoldChipState,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val fill = when (state) {
        ScaffoldChipState.Used -> Palette.lavender.copy(alpha = 0.16f)
        ScaffoldChipState.Next, ScaffoldChipState.Locked -> Palette.s2
    }
    val tint = when (state) {
        ScaffoldChipState.Used, ScaffoldChipState.Next -> Palette.lavender
        ScaffoldChipState.Locked -> Palette.text3
    }
    val icon = when (state) {
        ScaffoldChipState.Used -> FluentIcons.Check
        ScaffoldChipState.Next -> FluentIcons.Lightbulb
        ScaffoldChipState.Locked -> FluentIcons.Lock
    }
    val borderMod = if (state == ScaffoldChipState.Next) {
        Modifier.border(1.dp, Palette.lavender.copy(alpha = 0.60f), shape)
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .height(40.dp)
            .alpha(if (state == ScaffoldChipState.Locked) 0.40f else 1f)
            .clip(shape)
            .background(fill)
            .then(borderMod)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = state != ScaffoldChipState.Locked,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            style = Type.nightLabel.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = tint,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun HintCard(
    text: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Palette.lavender.copy(alpha = 0.10f))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = FluentIcons.Lightbulb,
            contentDescription = null,
            tint = Palette.lavender,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = text,
            style = Type.nightBody.copy(
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                color = Palette.lavender,
            ),
            modifier = Modifier.weight(1f),
        )
    }
}

private fun scaffoldHintText(item: BlindTestItem, step: ScaffoldStep): String = when (step) {
    ScaffoldStep.Context -> item.contextHint.ifBlank { item.card.meaning }
    ScaffoldStep.FirstWord -> {
        val first = item.card.word.trim().split(Regex("\\s+")).firstOrNull().orEmpty()
        "开头词：$first ..."
    }
    ScaffoldStep.Full -> "完整表达：${item.card.word}"
}

@Composable
private fun LiveRecordingBar(
    elapsedMs: Long,
    levels: FloatArray,
    levelFrame: Long,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val waveLevels = remember(levelFrame) {
        if (levels.isEmpty()) {
            List(WAVE_BAR_COUNT) { 0.14f }
        } else {
            val tail = levels.takeLast(WAVE_BAR_COUNT)
            if (tail.size < WAVE_BAR_COUNT) {
                List(WAVE_BAR_COUNT - tail.size) { 0.14f } + tail
            } else {
                tail
            }
        }
    }
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Palette.s2)
            .border(1.dp, Palette.strokeSoft, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .nightGlow(Palette.danger, alpha = 0.80f, radius = 6.dp)
                .clip(CircleShape)
                .background(Palette.danger),
        )
        Text(
            text = formatElapsed(elapsedMs),
            style = Type.mono.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Palette.text1,
            ),
        )
        NightWaveBars(
            levels = waveLevels,
            activeColor = Palette.lime,
            modifier = Modifier
                .weight(1f)
                .height(24.dp),
        )
        NightIconButton(
            icon = FluentIcons.Dismiss,
            contentDescription = "取消录音",
            size = 28.dp,
            iconSize = 14.dp,
            fillOverride = Palette.dangerTint,
            tintOverride = Palette.danger,
            onClick = onCancel,
        )
    }
}

@Composable
private fun StatusStrip(
    dotColor: Color,
    label: String,
) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .height(36.dp)
            .clip(shape)
            .background(Palette.s2)
            .border(1.dp, Palette.strokeSoft, shape)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .nightGlow(dotColor, alpha = 0.85f, radius = 6.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = label,
            style = Type.nightBody.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Palette.text2,
            ),
        )
    }
}

@Composable
private fun InlineTextAnswerBar(
    draft: String,
    enabled: Boolean,
    onDraftChange: (String) -> Unit,
    onSwitchToVoice: () -> Unit,
    onSubmit: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NightIconButton(
            icon = FluentIcons.Mic,
            contentDescription = "语音输入",
            kind = NightIconButtonKind.Surface,
            size = 44.dp,
            iconSize = 20.dp,
            onClick = onSwitchToVoice,
        )
        NightField(
            value = draft,
            onValueChange = onDraftChange,
            placeholder = "输入地道表达…",
            focused = true,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSubmit() }),
            modifier = Modifier.weight(1f),
        )
        NightIconButton(
            icon = FluentIcons.Up,
            contentDescription = "提交回答",
            kind = NightIconButtonKind.Solid,
            size = 44.dp,
            iconSize = 20.dp,
            enabled = enabled && draft.isNotBlank(),
            onClick = onSubmit,
        )
    }
}

@Composable
private fun BlindVoiceDock(
    recording: Boolean,
    transcribing: Boolean,
    onOpenKeyboard: () -> Unit,
    onStartVoice: () -> Boolean,
    onStopVoice: (cancelled: Boolean) -> Unit,
    onSkip: () -> Unit,
) {
    val currentRecording by rememberUpdatedState(recording)
    val currentTranscribing by rememberUpdatedState(transcribing)
    val currentStart by rememberUpdatedState(onStartVoice)
    val currentStop by rememberUpdatedState(onStopVoice)

    val orbSize by animateDpAsState(
        targetValue = if (recording) 84.dp else 76.dp,
        animationSpec = tween(140),
        label = "blindOrbSize",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .height(98.dp),
    ) {
        val barShape = RoundedCornerShape(34.dp)
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(68.dp)
                .clip(barShape)
                .background(Palette.dockFill)
                .border(1.dp, Palette.strokeSubtle, barShape)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            NightIconButton(
                icon = FluentIcons.Keyboard,
                contentDescription = "文字输入",
                size = 44.dp,
                iconSize = 22.dp,
                tintOverride = Palette.text2,
                enabled = !recording && !transcribing,
                onClick = onOpenKeyboard,
            )
            NightPill(
                label = "跳过",
                height = 36.dp,
                horizontalPadding = 14.dp,
                fill = Palette.s2,
                contentColor = Palette.text2,
                textStyle = Type.nightLabel.copy(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                onClick = if (!recording && !transcribing) onSkip else null,
                modifier = Modifier.alpha(if (!recording && !transcribing) 1f else 0.4f),
            )
        }

        // 手势层挂在固定尺寸、未做缩放变换的外层容器上，避免按住起录时圆钮缩放导致指针中断。
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .size(88.dp)
                .semantics {
                    contentDescription = if (recording) "停止录音并提交" else "按住或点击说话"
                    role = Role.Button
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        if (currentTranscribing) {
                            waitForUpOrCancellation()
                            return@awaitEachGesture
                        }
                        if (currentRecording) {
                            val up = waitForUpOrCancellation()
                            if (up != null) currentStop(false)
                            return@awaitEachGesture
                        }
                        val downMs = System.currentTimeMillis()
                        if (!currentStart()) return@awaitEachGesture
                        val up = waitForUpOrCancellation()
                        val heldMs = System.currentTimeMillis() - downMs
                        when {
                            up == null -> currentStop(true)
                            heldMs >= HOLD_THRESHOLD_MS -> currentStop(false)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(orbSize)
                    .nightGlow(
                        color = Palette.lime,
                        alpha = if (recording) 0.70f else 0.55f,
                        radius = if (recording) 28.dp else 23.dp,
                    )
                    .clip(CircleShape)
                    .background(Palette.lime)
                    .alpha(if (transcribing) 0.45f else 1f),
                contentAlignment = Alignment.Center,
            ) {
                if (recording) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Palette.bg),
                    )
                } else {
                    Icon(
                        imageVector = FluentIcons.Mic,
                        contentDescription = null,
                        tint = Palette.bg,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun BlindTestResultScreen(
    items: List<BlindTestItem>,
    onDismiss: () -> Unit,
    onRestart: () -> Unit,
) {
    val recalledCount = remember(items) {
        items.count { it.outcome == BlindOutcome.Active || it.outcome == BlindOutcome.Hinted }
    }

    NightAmbientCanvas(
        topGlowColor = Palette.lime,
        topGlowAlpha = 0.25f,
        bottomGlowColor = Palette.lime,
        bottomGlowAlpha = 0.20f,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .navigationBarsPadding(),
        ) {
            NightTopBar(
                kind = NightTopBarKind.Close,
                title = "盲测",
                onLeadingClick = onDismiss,
            )

            ResultHeroHeader(
                recalledCount = recalledCount,
                totalCount = items.size,
            )

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    start = Spacing.screen,
                    end = Spacing.screen,
                    top = 8.dp,
                    bottom = 12.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(
                    items = items,
                    key = { index, item -> "result-$index-${item.card.id}" },
                ) { _, item ->
                    ResultRow(item = item)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.screen, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                NightButton(
                    label = "再测一轮",
                    kind = NightButtonKind.Secondary,
                    size = NightButtonSize.L,
                    icon = FluentIcons.Retry,
                    onClick = onRestart,
                    modifier = Modifier.weight(1f),
                )
                NightButton(
                    label = "完成",
                    kind = NightButtonKind.Primary,
                    size = NightButtonSize.L,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ResultHeroHeader(
    recalledCount: Int,
    totalCount: Int,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(216.dp),
        contentAlignment = Alignment.Center,
    ) {
        ConfettiDot(
            size = 10.dp,
            color = Palette.lime,
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(x = 50.dp, y = 44.dp),
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = (-94).dp, y = 24.dp)
                .size(16.dp)
                .rotate(25f)
                .clip(RoundedCornerShape(4.dp))
                .background(Palette.pink),
        )
        ConfettiDot(
            size = 12.dp,
            color = Palette.pink,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(x = (-48).dp, y = 54.dp),
        )
        ConfettiDot(
            size = 8.dp,
            color = Palette.lavender,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .offset(x = 86.dp, y = (-26).dp),
        )
        ConfettiDot(
            size = 9.dp,
            color = Palette.amber,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = (-70).dp, y = (-34).dp),
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "$recalledCount/$totalCount",
                style = Type.nightMetric.copy(
                    fontSize = 96.sp,
                    lineHeight = 96.sp,
                    letterSpacing = (-3.84).sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Palette.lime,
                ),
            )
            Text(
                text = "叫得出来",
                style = Type.uiStrong.copy(
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Palette.text3,
                ),
            )
        }
    }
}

@Composable
private fun ConfettiDot(
    size: Dp,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(size)
            .nightGlow(color, alpha = 0.60f, radius = 8.dp)
            .clip(CircleShape)
            .background(color),
    )
}

@Composable
private fun ResultRow(item: BlindTestItem) {
    val (accent, statusLabel) = when (item.outcome) {
        BlindOutcome.Active -> Palette.lime to "主动用出"
        BlindOutcome.Hinted -> Palette.lavender to "提示后"
        BlindOutcome.Missed, BlindOutcome.Pending -> Palette.pink to "没用出"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Palette.s1)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .nightGlow(accent, alpha = 0.80f, radius = 8.dp)
                .clip(CircleShape)
                .background(accent),
        )
        Text(
            text = item.card.word,
            style = Type.nightChat.copy(
                fontSize = 16.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.SemiBold,
                color = Palette.text1,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        NightPill(
            label = statusLabel,
            height = 28.dp,
            horizontalPadding = 12.dp,
            fill = accent.copy(alpha = 0.16f),
            contentColor = accent,
            textStyle = Type.nightLabel.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            ),
        )
    }
}

private fun formatElapsed(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "$min:${sec.toString().padStart(2, '0')}"
}
