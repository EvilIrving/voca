package com.voca.speaker.ui.chat

import com.voca.designsystem.*
import com.voca.designsystem.icon.FluentIcons

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.hypot
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 画板定稿的几何常数，保留供既有单测与尺寸对齐校验使用。
 */
object InputBarSpec {
    val Height = 120.dp
    val SideInset = 7.dp
    val PillHeight = 48.dp
    val PillRadius = 24.dp
    val PillGap = 10.dp
    val ActionSize = 48.dp
    val BaseBottom = 8.dp

    val RowHeight = PillHeight + BaseBottom
    val PillTop = Height - BaseBottom - PillHeight

    val RecordSize = 82.dp
    val MicGlyph = 24.dp
    val RecordMicGlyph = 34.dp
    val SendGlyph = 22.dp

    val DotSize = 10.dp
    val TrashGlyph = 22.dp
    val TrashSlotTop = 13.dp

    val LockWidth = 36.dp
    val LockHeight = 56.dp
    val LockRadius = 18.dp
    val LockGap = 16.dp
    val LockBottom = PillTop + PillHeight / 2 - RecordSize / 2 - LockGap

    val FloatGap = 8.dp
    val TooltipWidth = 96.dp
    val TooltipHeight = 32.dp
    val TooltipGap = 10.dp

    val PauseSize = 40.dp
    val ResumeSize = 36.dp

    val LiveBarCount = 18
    val LiveBarStep = 6.dp
    val LiveBarWidth = 3.dp
    val LiveBarMin = 4.dp
    val LiveBarMax = 20.dp

    val TimelineWidth = 236.dp
    val TimelineHeight = 32.dp
    val TimelineRadius = 16.dp
    val PlaySize = 24.dp
    val PlayGlyph = 12.dp
    val PreviewBarCount = 32
    val PreviewBarWidth = 3.dp
    val PreviewBarMin = 3.dp
    val PreviewBarMax = 21.dp

    fun pillWidth(band: Dp): Dp = band - SideInset * 2 - PillGap - ActionSize
    fun circleCenter(band: Dp): Dp = band - SideInset - ActionSize / 2
}

/** 夜光语音坞与圆钮尺寸（对应 Figma 21 · 夜光 · 组件 Dock / Orb / SendRing）。 */
internal object VoiceDockSpec {
    val DockHeight = 98.dp
    val BarHeight = 68.dp
    val BarRadius = 34.dp
    val SidePadding = 16.dp
    val BottomPadding = 12.dp
    val OrbIdleSize = 76.dp
    val OrbHoldSize = 104.dp
    val SendRingSize = 92.dp
    val DockActionSize = 44.dp
    val RecMeterBars = 38
    val TimelineBars = 30
    val TotalBottomClearance = DockHeight + BottomPadding + 14.dp
}

/** 收音在别处失败时先宽限这么久再收回输入条：刚开录那一帧 recording 还没翻真。 */
private const val CaptureGraceMs = 250L

/**
 * 夜光语音输入系统（B1/B2 语音坞、B3 按住说、B4 免手持、B5 暂停试听、B6 转文字草稿、C3 打字）。
 * 手势层独立挂在未变换的居中圆钮命中区上，确保 Idle→Holding 视觉放大 104dp 时不中断同一段指针事件。
 */
@Composable
fun VoiceInputBar(
    elapsedMs: Long,
    levels: FloatArray,
    levelFrame: Long,
    recording: Boolean,
    acceptsText: Boolean = true,
    preview: VoicePreview? = null,
    vocabToday: Int = 0,
    voiceDraft: VoiceDraftState? = null,
    onVocabClick: () -> Unit = {},
    onTranscribeToDraft: () -> Unit = {},
    onUpdateVoiceDraft: (String) -> Unit = {},
    onSendVoiceDraft: () -> Unit = {},
    onDiscardVoiceDraft: () -> Unit = {},
    onPlayVoiceDraft: () -> Unit = {},
    onPressStart: () -> Boolean,
    onArmed: (Boolean) -> Unit,
    onPressEnd: (cancelled: Boolean) -> Unit,
    onHold: (Boolean) -> Unit = {},
    onPreviewToggle: () -> Unit = {},
    onSendText: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    var typing by rememberSaveable { mutableStateOf(false) }
    var typingRequest by remember { mutableIntStateOf(0) }
    var gesture by remember { mutableStateOf(VoiceGestureState()) }
    var outsideOrb by remember { mutableStateOf(false) }

    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    val startRecording = rememberUpdatedState(onPressStart)
    val armed = rememberUpdatedState(onArmed)
    val ended = rememberUpdatedState(onPressEnd)
    val holdChanged = rememberUpdatedState(onHold)
    val transcribeDraft = rememberUpdatedState(onTranscribeToDraft)
    val span = VoiceGesture.cancelSpan(LocalConfiguration.current.screenWidthDp.toFloat())

    val openTyping: () -> Unit = {
        if (acceptsText) {
            typing = true
            typingRequest += 1
        }
    }

    val closeTyping: () -> Unit = {
        typing = false
        focusManager.clearFocus()
        keyboard?.hide()
    }

    val dispatch: (VoiceInputEvent) -> Unit = { event ->
        val before = gesture
        val reduction = before.reduce(event)
        val after = reduction.state
        gesture = after
        if (after.phase == VoicePhase.Paused && before.phase != VoicePhase.Paused) holdChanged.value(true)
        if (before.phase == VoicePhase.Paused && after.phase == VoicePhase.Locked) holdChanged.value(false)
        reduction.effects.forEach { effect ->
            when (effect) {
                VoiceEffect.StartRecording -> {
                    typing = false
                    focusManager.clearFocus()
                    if (!startRecording.value()) {
                        outsideOrb = false
                        gesture = gesture.reduce(VoiceInputEvent.TurnEnded).state
                    }
                }

                is VoiceEffect.StageCancel -> armed.value(effect.staged)

                is VoiceEffect.Finish -> {
                    outsideOrb = false
                    ended.value(effect.cancelled)
                }

                VoiceEffect.TranscribeToDraft -> {
                    outsideOrb = false
                    transcribeDraft.value()
                }

                VoiceEffect.OpenDraft -> openTyping()
            }
        }
    }

    val startHandsFreeDirectly: () -> Unit = {
        typing = false
        focusManager.clearFocus()
        if (startRecording.value()) {
            outsideOrb = false
            gesture = VoiceGestureState(phase = VoicePhase.Locked)
        }
    }

    LaunchedEffect(acceptsText) {
        if (!acceptsText && typing) closeTyping()
    }

    // 锁定态满五分钟上限自动转入暂停试听，不擅自发出去，等用户决定发送、转文字或删除。
    val hitHandsFreeCap = gesture.phase == VoicePhase.Locked && elapsedMs >= VoiceGesture.MaxHandsFreeMs
    LaunchedEffect(hitHandsFreeCap) {
        if (hitHandsFreeCap) {
            dispatch(VoiceInputEvent.Pause)
        }
    }

    // 收音在别处结束（断线、权限失败、被系统抢占）时收回语音坞，避免计时停在半空。
    LaunchedEffect(recording, gesture.phase) {
        val open = gesture.phase
        if (open == VoicePhase.Idle || recording) return@LaunchedEffect
        delay(CaptureGraceMs)
        if (!recording && gesture.phase == open) {
            outsideOrb = false
            dispatch(VoiceInputEvent.TurnEnded)
        }
    }

    LaunchedEffect(typingRequest) {
        if (typingRequest == 0) return@LaunchedEffect
        withFrameNanos { }
        if (!typing) return@LaunchedEffect
        focus.requestFocus()
        keyboard?.show()
    }

    BackHandler(enabled = typing) { closeTyping() }
    BackHandler(enabled = voiceDraft != null) { onDiscardVoiceDraft() }
    BackHandler(enabled = gesture.phase == VoicePhase.Locked || gesture.phase == VoicePhase.Paused) {
        dispatch(VoiceInputEvent.Cancel)
    }

    val sendTypedDraft: () -> Unit = {
        val clean = draft.trim()
        if (clean.isNotEmpty()) {
            draft = ""
            closeTyping()
            onSendText(clean)
        }
    }

    val phase = gesture.phase
    val showOverlayScrim = voiceDraft != null || phase != VoicePhase.Idle
    val targetScrimAlpha = when {
        voiceDraft != null -> 0.50f
        phase == VoicePhase.Holding || phase == VoicePhase.Locked -> 0.80f
        phase == VoicePhase.Paused -> 0.60f
        else -> 0f
    }
    var carriedScrimAlpha by remember { mutableFloatStateOf(0.60f) }
    var carriedDraft by remember { mutableStateOf(voiceDraft) }
    var carriedPhase by remember { mutableStateOf(phase) }
    if (showOverlayScrim) {
        carriedScrimAlpha = targetScrimAlpha
        carriedDraft = voiceDraft
        carriedPhase = phase
    }
    val displayScrimAlpha = if (showOverlayScrim) targetScrimAlpha else carriedScrimAlpha
    val displayDraft = if (showOverlayScrim) voiceDraft else carriedDraft
    val displayPhase = if (showOverlayScrim) phase else carriedPhase

    // 仅在 Idle 与 Holding 阶段挂载未变换的圆钮手势区，保证 190ms 切换不断指针。
    val orbGestureMounted = voiceDraft == null && !typing &&
        (phase == VoicePhase.Idle || phase == VoicePhase.Holding)

    Box(modifier = modifier.fillMaxSize()) {
        // 1) 全舞台压暗遮罩与中置仪表层（仅录音/暂停/转文字草稿态存在，退场保留上帧内容避免闪空）
        AnimatedVisibility(
            visible = showOverlayScrim,
            enter = fadeIn(VocaMotion.toastProgressSpec),
            exit = fadeOut(VocaMotion.toastProgressSpec),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(VocaTheme.colors.canvas.copy(alpha = displayScrimAlpha))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                when {
                    displayDraft != null -> {
                        VoiceDraftCard(
                            draft = displayDraft,
                            onUpdate = onUpdateVoiceDraft,
                            onPlay = onPlayVoiceDraft,
                            onDiscard = onDiscardVoiceDraft,
                            onRerecord = {
                                onDiscardVoiceDraft()
                                startHandsFreeDirectly()
                            },
                            onSend = onSendVoiceDraft,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 12.dp),
                        )
                    }

                    displayPhase == VoicePhase.Holding || displayPhase == VoicePhase.Locked -> {
                        val meterBottom by animateDpAsState(
                            targetValue = if (displayPhase == VoicePhase.Holding) 216.dp else 184.dp,
                            animationSpec = tween(180),
                            label = "recMeterBottom",
                        )
                        RecMeter(
                            stateLabel = if (displayPhase == VoicePhase.Holding) "按住说" else "免手持",
                            elapsedMs = elapsedMs,
                            levels = levels,
                            levelFrame = levelFrame,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = meterBottom),
                        )
                    }

                    displayPhase == VoicePhase.Paused -> {
                        PausedTimeline(
                            preview = preview,
                            levels = levels,
                            levelFrame = levelFrame,
                            elapsedMs = elapsedMs,
                            onToggle = onPreviewToggle,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(
                                    start = 20.dp,
                                    end = 20.dp,
                                    bottom = VoiceDockSpec.DockHeight + VoiceDockSpec.BottomPadding + 18.dp,
                                ),
                        )
                    }

                    else -> Unit
                }
            }
        }

        // 2) 底部交互区：B3 按住说大圆钮 / C3 打字条 / B1-B2-B4-B5 夜光语音坞
        if (voiceDraft == null) {
            when {
                typing -> {
                    TypingComposeBar(
                        value = draft,
                        onValueChange = { draft = it },
                        onClose = closeTyping,
                        onSend = sendTypedDraft,
                        focus = focus,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                    )
                }

                phase == VoicePhase.Holding -> {
                    HoldRecordingFooter(
                        outsideOrb = outsideOrb,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }

                else -> {
                    VoiceDock(
                        phase = phase,
                        elapsedMs = elapsedMs,
                        acceptsText = acceptsText,
                        vocabToday = vocabToday,
                        onOpenTyping = openTyping,
                        onVocabClick = onVocabClick,
                        onCancel = { dispatch(VoiceInputEvent.Cancel) },
                        onToText = { dispatch(VoiceInputEvent.ToText) },
                        onSend = { dispatch(VoiceInputEvent.Send) },
                        onPause = { dispatch(VoiceInputEvent.Pause) },
                        onResume = { dispatch(VoiceInputEvent.Resume) },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(
                                start = VoiceDockSpec.SidePadding,
                                end = VoiceDockSpec.SidePadding,
                                bottom = VoiceDockSpec.BottomPadding,
                            ),
                    )
                }
            }
        }

        // 3) 独立手势层：严格挂在无缩放、无位移的祖先盒上，覆盖中心圆钮位置。
        if (orbGestureMounted) {
            val onOutsideChanged = rememberUpdatedState<(Boolean) -> Unit> { isOutside ->
                if (outsideOrb != isOutside) {
                    outsideOrb = isOutside
                    armed.value(isOutside)
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = VoiceDockSpec.BottomPadding + 16.dp)
                    .size(88.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = if (phase == VoicePhase.Holding) "松开发送，滑出取消" else "按住说话，点一下免手持"
                    }
                    .pointerInput(span) {
                        trackOrbGesture(
                            span = span,
                            dispatch = dispatch,
                            onOutsideChanged = { onOutsideChanged.value(it) },
                        )
                    },
            )
        }
    }
}

/** B1/B2/B4/B5 三态语音坞（Idle / Free / Paused）。 */
@Composable
private fun VoiceDock(
    phase: VoicePhase,
    elapsedMs: Long,
    acceptsText: Boolean,
    vocabToday: Int,
    onOpenTyping: () -> Unit,
    onVocabClick: () -> Unit,
    onCancel: () -> Unit,
    onToText: () -> Unit,
    onSend: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 360.dp)
            .height(VoiceDockSpec.DockHeight),
        contentAlignment = Alignment.BottomCenter,
    ) {
        // 磨砂胶囊底条：68dp 高，34dp 全圆角，s1@92% + 6% 细描边。
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(VoiceDockSpec.BarHeight)
                .clip(VocaTheme.shapes.dock)
                .background(VocaTheme.colors.dockFill)
                .border(1.dp, VocaTheme.colors.strokeSubtle, VocaTheme.shapes.dock),
        ) {
            when (phase) {
                VoicePhase.Idle -> {
                    if (acceptsText) {
                        VocaIconButton(
                            icon = FluentIcons.Keyboard,
                            contentDescription = "打字输入",
                            size = VoiceDockSpec.DockActionSize,
                            iconSize = 22.dp,
                            tintOverride = VocaTheme.colors.text2,
                            onClick = onOpenTyping,
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .padding(start = 14.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 14.dp),
                    ) {
                        VocaIconButton(
                            icon = FluentIcons.Layer,
                            contentDescription = "语块与生词",
                            size = VoiceDockSpec.DockActionSize,
                            iconSize = 22.dp,
                            tintOverride = VocaTheme.colors.text2,
                            onClick = onVocabClick,
                        )
                        if (vocabToday > 0) {
                            VocaBadge(
                                count = vocabToday,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 2.dp, y = (-2).dp),
                            )
                        }
                    }
                }

                VoicePhase.Locked -> {
                    Row(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        VocaIconButton(
                            icon = FluentIcons.Dismiss,
                            contentDescription = "作废录音",
                            kind = VocaIconButtonKind.Danger,
                            size = VoiceDockSpec.DockActionSize,
                            iconSize = 22.dp,
                            onClick = onCancel,
                        )
                        VocaIconButton(
                            icon = FluentIcons.Edit,
                            contentDescription = "转文字",
                            size = VoiceDockSpec.DockActionSize,
                            iconSize = 20.dp,
                            fillOverride = VocaTheme.colors.grammarTint,
                            tintOverride = VocaTheme.colors.grammar,
                            onClick = onToText,
                        )
                    }
                    VocaIconButton(
                        icon = FluentIcons.Pause,
                        contentDescription = "暂停收音",
                        size = VoiceDockSpec.DockActionSize,
                        iconSize = 20.dp,
                        fillOverride = VocaTheme.colors.surfaceElevated,
                        tintOverride = VocaTheme.colors.text1,
                        onClick = onPause,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 14.dp),
                    )
                }

                VoicePhase.Paused -> {
                    Row(
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        VocaIconButton(
                            icon = FluentIcons.Delete,
                            contentDescription = "删除录音",
                            kind = VocaIconButtonKind.Danger,
                            size = VoiceDockSpec.DockActionSize,
                            iconSize = 20.dp,
                            onClick = onCancel,
                        )
                        VocaIconButton(
                            icon = FluentIcons.Edit,
                            contentDescription = "转文字",
                            size = VoiceDockSpec.DockActionSize,
                            iconSize = 20.dp,
                            fillOverride = VocaTheme.colors.grammarTint,
                            tintOverride = VocaTheme.colors.grammar,
                            onClick = onToText,
                        )
                    }
                    VocaIconButton(
                        icon = FluentIcons.Mic,
                        contentDescription = "继续收音",
                        size = VoiceDockSpec.DockActionSize,
                        iconSize = 20.dp,
                        fillOverride = VocaTheme.colors.you.copy(alpha = 0.16f),
                        tintOverride = VocaTheme.colors.you,
                        onClick = onResume,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 14.dp),
                    )
                }

                else -> Unit
            }
        }

        // 中心悬浮圆钮：Idle 76dp 麦克风；Locked 92dp 进度环包 76dp 发送钮；Paused 76dp 发送钮。
        when (phase) {
            VoicePhase.Idle -> {
                VoiceOrb(
                    icon = FluentIcons.Mic,
                    size = VoiceDockSpec.OrbIdleSize,
                    iconSize = 32.dp,
                    fill = VocaTheme.colors.you,
                    glowAlpha = 0.55f,
                    glowRadius = 23.dp,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }

            VoicePhase.Locked -> {
                SendRingOrb(
                    progress = VoiceGesture.handsFreeProgress(elapsedMs),
                    inWarning = VoiceGesture.inLastWarning(elapsedMs),
                    onClick = onSend,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = (-8).dp),
                )
            }

            VoicePhase.Paused -> {
                VoiceOrb(
                    icon = FluentIcons.Up,
                    size = VoiceDockSpec.OrbIdleSize,
                    iconSize = 32.dp,
                    fill = VocaTheme.colors.you,
                    glowAlpha = 0.55f,
                    glowRadius = 23.dp,
                    contentDescription = "发送录音",
                    onClick = onSend,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }

            else -> Unit
        }
    }
}

/** B3 按住说底部舞台：滑出取消提示 + 104dp 发光圆钮。 */
@Composable
private fun HoldRecordingFooter(
    outsideOrb: Boolean,
    modifier: Modifier = Modifier,
) {
    val orbSize by animateDpAsState(
        targetValue = VoiceDockSpec.OrbHoldSize,
        animationSpec = tween(140),
        label = "holdOrbSize",
    )
    val orbColor by animateColorAsState(
        targetValue = if (outsideOrb) VocaTheme.colors.danger else VocaTheme.colors.you,
        animationSpec = tween(120),
        label = "holdOrbColor",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = VoiceDockSpec.BottomPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        VocaPill(
            label = if (outsideOrb) "松手取消" else "滑出取消",
            height = 30.dp,
            fill = if (outsideOrb) VocaTheme.colors.dangerTint else VocaTheme.colors.surfaceRaised,
            contentColor = if (outsideOrb) VocaTheme.colors.danger else VocaTheme.colors.text3,
            icon = FluentIcons.Dismiss,
            iconSize = 14.dp,
            textStyle = VocaTheme.type.label.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
        )
        Spacer(Modifier.height(14.dp))
        // 圆心与 Idle 76dp 圆钮及手势命中区严格重合（距底 72dp）。
        Box(
            modifier = Modifier.size(120.dp),
            contentAlignment = Alignment.Center,
        ) {
            VoiceOrb(
                icon = FluentIcons.Mic,
                size = orbSize,
                iconSize = 40.dp,
                fill = orbColor,
                glowAlpha = 0.70f,
                glowRadius = 34.dp,
            )
        }
    }
}

/** 免手持发送圆钮（SendRing）：92dp 外圈 5 分钟进度环，最后 30 秒切换琥珀色。 */
@Composable
private fun SendRingOrb(
    progress: Float,
    inWarning: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val arcColor by animateColorAsState(
        targetValue = if (inWarning) VocaTheme.colors.warning else VocaTheme.colors.you,
        animationSpec = tween(220),
        label = "sendRingColor",
    )
    Box(
        modifier = modifier.size(VoiceDockSpec.SendRingSize),
        contentAlignment = Alignment.Center,
    ) {
        val trackColor = VocaTheme.colors.text1.copy(alpha = 0.10f)
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 3.dp.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(size.width - strokePx, size.height - strokePx)
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            val sweep = (progress.coerceIn(0f, 1f) * 360f).coerceAtLeast(2f)
            drawArc(
                color = arcColor,
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
        }
        VoiceOrb(
            icon = FluentIcons.Up,
            size = VoiceDockSpec.OrbIdleSize,
            iconSize = 32.dp,
            fill = VocaTheme.colors.you,
            glowAlpha = 0.55f,
            glowRadius = 23.dp,
            contentDescription = "发送录音",
            onClick = onClick,
        )
    }
}

/** 发光青柠圆钮：Idle / Hold / Send 共用同一基础视觉件。 */
@Composable
private fun VoiceOrb(
    icon: ImageVector,
    size: Dp,
    iconSize: Dp,
    fill: Color,
    glowAlpha: Float,
    glowRadius: Dp,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentDescription: String? = null,
    onClick: (() -> Unit)? = null,
) {
    Box(
        modifier = modifier
            .then(
                if (enabled) Modifier.elevate(fill, alpha = glowAlpha, radius = glowRadius)
                else Modifier,
            )
            .size(size)
            .clip(CircleShape)
            .background(fill)
            .alpha(if (enabled) 1f else 0.38f)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .then(
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = VocaTheme.colors.canvas,
            modifier = Modifier.size(iconSize),
        )
    }
}

/** B3/B4 共用收音计（RecMeter）：红点 + 状态词 + 56sp 等宽计时 + 38 根青柠电平柱。 */
@Composable
private fun RecMeter(
    stateLabel: String,
    elapsedMs: Long,
    levels: FloatArray,
    levelFrame: Long,
    modifier: Modifier = Modifier,
) {
    val dotPulse by rememberInfiniteTransition(label = "recDot").animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(650, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "recDotAlpha",
    )
    val bars = remember(levelFrame) {
        resample(levels, VoiceDockSpec.RecMeterBars).toList()
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .elevate(VocaTheme.colors.danger, alpha = 0.8f * dotPulse, radius = 8.dp)
                    .clip(CircleShape)
                    .background(VocaTheme.colors.danger.copy(alpha = dotPulse)),
            )
            Text(
                text = stateLabel,
                style = VocaTheme.type.label.copy(fontSize = 13.sp, color = VocaTheme.colors.text2),
            )
        }
        Text(
            text = formatClockShort(elapsedMs),
            style = VocaTheme.type.timer,
            maxLines = 1,
        )
        VocaWaveBars(
            levels = bars,
            activeColor = VocaTheme.colors.you,
            inactiveColor = VocaTheme.colors.text4,
            progressRatio = 1f,
            barWidth = 4.dp,
            barGap = 4.dp,
            modifier = Modifier
                .widthIn(max = 312.dp)
                .fillMaxWidth()
                .height(64.dp),
        )
    }
}

/** B5 暂停试听时间轴胶囊：36dp 青柠播停键 + 30 根波形 + M:SS / M:SS 等宽读数。 */
@Composable
private fun PausedTimeline(
    preview: VoicePreview?,
    levels: FloatArray,
    levelFrame: Long,
    elapsedMs: Long,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val previewBars = remember(preview?.waveform) {
        preview?.let { resample(waveAmplitudes(it.waveform), VoiceDockSpec.TimelineBars).toList() }
    }
    val liveBars = remember(levelFrame) {
        resample(levels, VoiceDockSpec.TimelineBars).toList()
    }
    val bars = previewBars ?: liveBars
    val progress = preview?.progress?.coerceIn(0f, 1f) ?: 0f
    val totalMs = preview?.durationMs?.takeIf { it > 0L } ?: elapsedMs
    val playedMs = (totalMs * progress).toLong()

    Row(
        modifier = modifier
            .widthIn(max = 320.dp)
            .fillMaxWidth()
            .height(48.dp)
            .clip(VocaTheme.shapes.card)
            .background(VocaTheme.colors.surfaceRaised)
            .border(1.dp, VocaTheme.colors.strokeSoft, VocaTheme.shapes.card)
            .padding(start = 6.dp, end = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VocaIconButton(
            icon = if (preview?.playing == true) FluentIcons.Pause else FluentIcons.Play,
            contentDescription = if (preview?.playing == true) "暂停试听" else "试听录音",
            kind = VocaIconButtonKind.Solid,
            size = 36.dp,
            iconSize = 18.dp,
            onClick = onToggle,
        )
        VocaWaveBars(
            levels = bars,
            activeColor = VocaTheme.colors.you,
            inactiveColor = VocaTheme.colors.text4,
            progressRatio = progress,
            barWidth = 3.dp,
            barGap = 2.dp,
            modifier = Modifier
                .weight(1f)
                .height(26.dp),
        )
        Text(
            text = "${formatClockShort(playedMs)} / ${formatClockShort(totalMs)}",
            style = VocaTheme.type.mono.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = VocaTheme.colors.text2),
            maxLines = 1,
        )
    }
}

/** C3 打字输入条：青柠描边 surface-1 圆角条 + 输入框 + 青柠发送圆钮。 */
@Composable
private fun TypingComposeBar(
    value: String,
    onValueChange: (String) -> Unit,
    onClose: () -> Unit,
    onSend: () -> Unit,
    focus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(VocaTheme.shapes.card)
            .background(VocaTheme.colors.surface)
            .border(1.dp, VocaTheme.colors.you.copy(alpha = 0.5f), VocaTheme.shapes.card)
            .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VocaIconButton(
            icon = FluentIcons.Mic,
            contentDescription = "切回语音",
            size = 38.dp,
            iconSize = 20.dp,
            tintOverride = VocaTheme.colors.text3,
            onClick = onClose,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(
                    text = "输入想说的话…",
                    style = VocaTheme.type.chat.copy(color = VocaTheme.colors.text4),
                    maxLines = 1,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                maxLines = 4,
                textStyle = VocaTheme.type.chat.copy(color = VocaTheme.colors.text1),
                cursorBrush = SolidColor(VocaTheme.colors.you),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus),
            )
        }
        VoiceOrb(
            icon = FluentIcons.Up,
            size = 50.dp,
            iconSize = 22.dp,
            fill = VocaTheme.colors.you,
            glowAlpha = 0.40f,
            glowRadius = 18.dp,
            enabled = value.isNotBlank(),
            contentDescription = "发送",
            onClick = onSend,
        )
    }
}

/** B6 转文字草稿卡：唯一允许改字的入口，薰衣草描边与紫光辉光，改完仍由用户手动点发送。 */
@Composable
private fun VoiceDraftCard(
    draft: VoiceDraftState,
    onUpdate: (String) -> Unit,
    onPlay: () -> Unit,
    onDiscard: () -> Unit,
    onRerecord: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 360.dp)
            .elevate(VocaTheme.colors.coachAccent, alpha = 0.30f, radius = 28.dp),
        color = VocaTheme.colors.surface,
        shape = VocaTheme.shapes.card,
        border = BorderStroke(1.dp, VocaTheme.colors.grammar.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VocaPill(
                    label = "转文字",
                    height = 26.dp,
                    fill = VocaTheme.colors.grammar.copy(alpha = 0.16f),
                    contentColor = VocaTheme.colors.grammar,
                    icon = FluentIcons.Edit,
                    iconSize = 13.dp,
                    textStyle = VocaTheme.type.label.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                )
                Text(
                    text = formatClockShort(draft.durationMs),
                    style = VocaTheme.type.mono.copy(fontSize = 12.sp, color = VocaTheme.colors.text3),
                    modifier = Modifier.weight(1f),
                )
                VocaIconButton(
                    icon = FluentIcons.Play,
                    contentDescription = "试听录音",
                    size = 32.dp,
                    iconSize = 16.dp,
                    fillOverride = VocaTheme.colors.surfaceElevated,
                    tintOverride = VocaTheme.colors.text2,
                    enabled = draft.audioPath != null,
                    onClick = onPlay,
                )
            }

            if (draft.transcribing) {
                DraftTranscribingSkeleton()
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp),
                ) {
                    if (draft.text.isEmpty()) {
                        Text(
                            text = "轻触编辑转写文字…",
                            style = VocaTheme.type.chat.copy(fontSize = 17.sp, lineHeight = 26.sp, color = VocaTheme.colors.text4),
                        )
                    }
                    BasicTextField(
                        value = draft.text,
                        onValueChange = onUpdate,
                        textStyle = VocaTheme.type.chat.copy(
                            fontSize = 17.sp,
                            lineHeight = 26.sp,
                            color = VocaTheme.colors.text1,
                        ),
                        cursorBrush = SolidColor(VocaTheme.colors.you),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VocaIconButton(
                    icon = FluentIcons.Delete,
                    contentDescription = "丢弃草稿",
                    kind = VocaIconButtonKind.Danger,
                    size = 44.dp,
                    iconSize = 20.dp,
                    onClick = onDiscard,
                )
                VocaIconButton(
                    icon = FluentIcons.Mic,
                    contentDescription = "重新录音",
                    size = 44.dp,
                    iconSize = 20.dp,
                    fillOverride = VocaTheme.colors.surfaceElevated,
                    tintOverride = VocaTheme.colors.text2,
                    onClick = onRerecord,
                )
                Spacer(Modifier.weight(1f))
                VoiceOrb(
                    icon = FluentIcons.Up,
                    size = 56.dp,
                    iconSize = 24.dp,
                    fill = VocaTheme.colors.you,
                    glowAlpha = 0.48f,
                    glowRadius = 22.dp,
                    enabled = !draft.transcribing && draft.text.isNotBlank(),
                    contentDescription = "发送草稿",
                    onClick = onSend,
                )
            }
        }
    }
}

@Composable
private fun DraftTranscribingSkeleton() {
    val pulse by rememberInfiniteTransition(label = "draftSkel").animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "draftSkelAlpha",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .height(14.dp)
                .clip(VocaTheme.shapes.sm)
                .background(VocaTheme.colors.grammar.copy(alpha = 0.24f * pulse)),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(0.76f)
                .height(14.dp)
                .clip(VocaTheme.shapes.sm)
                .background(VocaTheme.colors.grammar.copy(alpha = 0.18f * pulse)),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(0.48f)
                .height(14.dp)
                .clip(VocaTheme.shapes.sm)
                .background(VocaTheme.colors.grammar.copy(alpha = 0.14f * pulse)),
        )
    }
}

/**
 * 夜光中心圆钮手势：
 * - 抬手 < 190ms：进入免手持（VoicePhase.Locked）
 * - 按住 ≥ 190ms：进入按住说（VoicePhase.Holding），拖出圆钮半径（68dp）外松手作废，圆内松手发送。
 */
private suspend fun PointerInputScope.trackOrbGesture(
    span: Float,
    dispatch: (VoiceInputEvent) -> Unit,
    onOutsideChanged: (Boolean) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        onOutsideChanged(false)
        dispatch(VoiceInputEvent.Down(down.uptimeMillis))
        val releasedEarly = withTimeoutOrNull(VoiceGesture.HoldMs) { waitForRelease() }
        if (releasedEarly != null) {
            dispatch(
                VoiceInputEvent.Up(
                    leftSpeed = 0f,
                    upSpeed = 0f,
                    span = span,
                    tapStartsHandsFree = true,
                    outsideOrb = false,
                ),
            )
            return@awaitEachGesture
        }
        dispatch(VoiceInputEvent.Held(SystemClock.uptimeMillis()))

        var settled = false
        var outside = false
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                val distDp = hypot(
                    change.position.x - down.position.x,
                    change.position.y - down.position.y,
                ) / density
                outside = distDp >= VoiceGesture.OrbCancelDistance
                onOutsideChanged(outside)
                if (!change.pressed) {
                    dispatch(
                        VoiceInputEvent.Up(
                            leftSpeed = 0f,
                            upSpeed = 0f,
                            span = span,
                            tapStartsHandsFree = true,
                            outsideOrb = outside,
                        ),
                    )
                    settled = true
                    break
                }
                change.consume()
            }
        } finally {
            onOutsideChanged(false)
            // 系统打断手势（来电、通知栏）时按作废收尾，不把半截录音误发出去。
            if (!settled) {
                dispatch(
                    VoiceInputEvent.Up(
                        leftSpeed = 0f,
                        upSpeed = 0f,
                        span = span,
                        tapStartsHandsFree = false,
                        outsideOrb = true,
                    ),
                )
            }
        }
    }
}

private suspend fun AwaitPointerEventScope.waitForRelease() {
    while (true) {
        val event = awaitPointerEvent()
        if (event.changes.none { it.pressed }) return
    }
}

/**
 * 一百根柱挤在六十三字节里，每根五 bit、从高位往低位排。
 * 数组短了就当后面都是静音，不抛也不补零之外的东西。
 */
private fun waveAmplitudes(waveform: ByteArray): FloatArray {
    val count = 100
    val values = FloatArray(count)
    var bit = 0
    for (index in 0 until count) {
        var value = 0
        repeat(5) {
            val byteIndex = bit / 8
            if (byteIndex >= waveform.size) return values
            val byte = waveform[byteIndex].toInt() and 0xFF
            value = (value shl 1) or ((byte shr (7 - bit % 8)) and 1)
            bit++
        }
        values[index] = value / 31f
    }
    return values
}

/** 把任意根数的波形重采样成要画的那几根，端点对齐、中间线性插值。 */
private fun resample(values: FloatArray, count: Int): FloatArray {
    if (values.isEmpty()) return FloatArray(count)
    if (values.size == count) return values
    val out = FloatArray(count)
    val step = (values.size - 1).toFloat() / (count - 1).coerceAtLeast(1)
    for (index in 0 until count) {
        val at = index * step
        val low = at.toInt().coerceIn(0, values.lastIndex)
        val high = (low + 1).coerceAtMost(values.lastIndex)
        val weight = at - low
        out[index] = values[low] * (1f - weight) + values[high] * weight
    }
    return out
}
