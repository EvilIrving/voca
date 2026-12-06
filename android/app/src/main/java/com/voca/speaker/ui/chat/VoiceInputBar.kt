package com.voca.speaker.ui.chat

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.compose.LottieClipSpec
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.animateLottieCompositionAsState
import com.airbnb.lottie.compose.rememberLottieComposition
import com.voca.speaker.R
import com.voca.speaker.ui.component.Pressable
import com.voca.speaker.ui.component.pressedTone
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.theme.InterFamily
import com.voca.speaker.ui.theme.Palette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tan
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 画板定稿的几何，单位都是 dp、坐标相对各自的父层。
 * 整块画布三百六乘一百二十，胶囊行从六十四起（底下留八），五档状态共用这一条基座：
 * 圆钮长到八十二、锁条浮上来，胶囊的宽高与位置一格都不动。
 * 画布只是渲染与悬浮件的范围，常态占位只算底下那一条 [RowHeight]，条上方的留白归会话列表。
 */
object InputBarSpec {
    val Height = 120.dp
    val SideInset = 7.dp
    val PillHeight = 48.dp
    val PillRadius = 24.dp
    val PillGap = 10.dp
    val ActionSize = 48.dp
    val BaseBottom = 8.dp

    /** 常态占位：胶囊行加上贴底的八。手势层与胶囊都长在这一条里，共五十六。 */
    val RowHeight = PillHeight + BaseBottom

    /** 胶囊行的顶边：一百二十减八再减四十八，悬浮件都以它为准往上让。 */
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

    /** 锁条底边浮在八十二圆钮顶上方这么高，不再贴着胶囊顶压着圆钮。 */
    val LockGap = 16.dp

    /** 锁条底边：圆钮圆心往下减半径就是它的顶，再往上让出 [LockGap]。 */
    val LockBottom = PillTop + PillHeight / 2 - RecordSize / 2 - LockGap

    /** 悬浮键底边离胶囊顶的距离。 */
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

    /** 三百六的屏上正好二百八十八。 */
    fun pillWidth(band: Dp): Dp = band - SideInset * 2 - PillGap - ActionSize

    /** 圆钮圆心落在右侧那颗四十八的中心，长大与收缩都从这一点算。 */
    fun circleCenter(band: Dp): Dp = band - SideInset - ActionSize / 2
}

/** 圆钮四十八与八十二之间用一百毫秒，其余进出收在一百八十毫秒。 */
private const val GrowMs = 100

/** 光晕半径在圆钮半径的一倍到一点六倍之间走，这六成由电平推。 */
private const val HaloGrowth = 0.6f
private const val SettleMs = 180

/** 锁定后隔这么久浮出暂停键，留出抬手的时间。 */
private const val PauseKeyDelayMs = 560L

/** 暂停键的淡入比其余进出长一点，与画板上的 250 毫秒一致。 */
private const val PauseKeyFadeMs = 250

/** 收音在别处失败时先宽限这么久再收回输入条：刚开录那一帧 recording 还没翻真。 */
private const val CaptureGraceMs = 250L

/** 垃圾桶那支 json 是五十二帧六十帧每秒，读不到合成时长时按它收尾。 */
private const val BinFallbackMs = 870L

/** 那支 json 前十四帧是灰桶，十四帧起才是红桶与往下吸的线；滑动到红桶之后就从红桶起播。 */
private val RedPhase = LottieClipSpec.Frame(min = 14, max = 52)

/** 未播的波形柱压到四成五。 */
private const val UnplayedAlpha = 0.45f

/** 提示在原地左右摆的幅度与单程时长，三个 dp 摆到六个 dp，五百毫秒走完一趟。 */
private const val WobbleSpan = 3.6f
private const val WobbleMs = 500

/** 提示从「滑动以取消」换到「松手取消」的交叉时长，换的时候一上一下挪十二。 */
private const val StageMs = 160
private const val StageDrop = 12f

/** 锁条跟着手指抬升的上限，抬到四十就不再跟，免得飞出条外。 */
private val MaxLockRise = 40.dp

/** 提示气泡走过两成就淡掉，源码里也是在 moveProgress 掉到零点八以下时收。 */
private const val TooltipFadeAt = 0.8f

private val PillShape = RoundedCornerShape(InputBarSpec.PillRadius)
private val ClockStyle = TextStyle(
    fontFamily = InterFamily,
    fontSize = 15.sp,
    lineHeight = 18.sp,
    fontWeight = FontWeight.SemiBold,
    color = Palette.ink,
)
/** 空胶囊上那一句就是画板上的占位：点一下进草稿，按住开录，两件事都写在这行字里。 */
private const val Placeholder = "点击输入或长按说点什么"
private const val VoiceOnlyPlaceholder = "按住说点什么"

private val PlaceholderStyle = TextStyle(
    fontFamily = InterFamily,
    fontSize = 15.sp,
    lineHeight = 20.sp,
    color = Palette.ink3,
)
private val DraftStyle = PlaceholderStyle.copy(color = Palette.ink)
private val SlideStyle = TextStyle(
    fontFamily = InterFamily,
    fontSize = 14.sp,
    lineHeight = 18.sp,
    color = Palette.ink3,
)
private val CancelStyle = SlideStyle.copy(fontWeight = FontWeight.SemiBold, color = Palette.clayDeep)
private val TooltipStyle = TextStyle(
    fontFamily = InterFamily,
    fontSize = 12.sp,
    lineHeight = 16.sp,
    color = Color.White,
)
private val DurationStyle = TextStyle(
    fontFamily = InterFamily,
    fontSize = 11.sp,
    lineHeight = 13.sp,
    fontWeight = FontWeight.SemiBold,
    color = Color.White.copy(alpha = 0.8f),
)

/** 垃圾桶动效播放期间冻结的那一帧：胶囊与圆钮停在作废当刻，播完才真去收这一轮。 */
private data class DiscardVisual(val phase: VoicePhase, val scale: Float, val left: Float, val token: Long)

/**
 * 底部语音输入条。外面一只一百二十高的容器，里面三层：贴底的胶囊行在最下，
 * 双层 blob 光晕压在胶囊之上，圆钮又压在光晕之上，最上面是锁条、提示气泡与暂停恢复两枚悬浮键。
 * 三层都按固定坐标摆，任何状态都不让胶囊基座重排。
 */
@Composable
fun VoiceInputBar(
    elapsedMs: Long,
    levels: FloatArray,
    levelFrame: Long,
    recording: Boolean,
    acceptsText: Boolean = true,
    preview: VoicePreview? = null,
    onPressStart: () -> Boolean,
    onArmed: (Boolean) -> Unit,
    onPressEnd: (cancelled: Boolean) -> Unit,
    onHold: (Boolean) -> Unit = {},
    onPreviewToggle: () -> Unit = {},
    onSendText: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    // 草稿输入框只在真在打字时挂上去：它一旦在空态就存在，会把按下去的手势当成文字长按吃掉，
    // 底下那层手势永远接不到指针，按住说话就变成弹选中菜单。
    var editing by rememberSaveable { mutableStateOf(false) }
    var gesture by remember { mutableStateOf(VoiceGestureState()) }
    var discard by remember { mutableStateOf<DiscardVisual?>(null) }
    var discardToken by remember { mutableLongStateOf(0L) }
    // 弹键盘的请求次数。键盘被返回键收掉之后输入框还挂在树上、编辑态没有翻转，
    // 拿编辑态当触发器的话下一次点击只是重复设真，焦点与键盘都不会回来。
    var draftRequest by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    // 指针循环只起一次，中途重建会把按到一半的手势掐断。四个回调借 rememberUpdatedState
    // 拿最新一份，状态本身放在同一个 MutableState 里，老闭包读写的也是它。
    val startRecording = rememberUpdatedState(onPressStart)
    val armed = rememberUpdatedState(onArmed)
    val ended = rememberUpdatedState(onPressEnd)
    val holdChanged = rememberUpdatedState(onHold)

    // 可走距离取整个会话窗口的宽度，与源码里 sizeNotifierLayout 的实测宽度同一个口径。
    val span = VoiceGesture.cancelSpan(LocalConfiguration.current.screenWidthDp.toFloat())

    val requestDraft: () -> Unit = {
        editing = true
        draftRequest += 1
    }

    val dispatch: (VoiceInputEvent) -> Unit = { event ->
        // 上一段作废还在播垃圾桶：只有新的按压才算接管，抬手与移动不能把动效打断——
        // 取消那一按的抬手事件紧跟着 onClick 到，早先按「任何事件」收会当场把垃圾桶掐掉。
        if (event is VoiceInputEvent.Down && discard != null) {
            discard = null
            ended.value(true)
        }
        val before = gesture
        val reduction = before.reduce(event)
        val after = reduction.state
        gesture = after
        if (after.phase == VoicePhase.Paused && before.phase != VoicePhase.Paused) holdChanged.value(true)
        // 只有从暂停态切回锁定态才恢复采集；点发送或取消回到 Idle 时不重开麦克风。
        if (before.phase == VoicePhase.Paused && after.phase == VoicePhase.Locked) holdChanged.value(false)
        reduction.effects.forEach { effect ->
            when (effect) {
                VoiceEffect.StartRecording -> {
                    editing = false
                    focusManager.clearFocus()
                    // 线路没就绪时 vm 只弹一条提示，机器当场退回 Idle，界面不装作在收音。
                    if (!startRecording.value()) {
                        gesture = gesture.reduce(VoiceInputEvent.TurnEnded).state
                    }
                }

                is VoiceEffect.StageCancel -> armed.value(effect.staged)

                is VoiceEffect.Finish -> if (effect.cancelled) {
                    val paused = before.phase == VoicePhase.Paused
                    val progress = VoiceGesture.cancelProgress(before.shift.left, span)
                    discardToken += 1
                    discard = DiscardVisual(
                        phase = if (paused) VoicePhase.Paused else VoicePhase.Cancelling,
                        scale = if (paused) 1f else VoiceGesture.circleScale(progress),
                        left = if (paused) 0f else before.shift.left,
                        token = discardToken,
                    )
                } else {
                    ended.value(false)
                }

                VoiceEffect.OpenDraft -> if (acceptsText) requestDraft()
            }
        }
    }

    // 切到不支持打字的语音线路时收掉草稿编辑态，避免键盘悬在不支持文字的条上。
    LaunchedEffect(acceptsText) {
        if (!acceptsText && editing) {
            editing = false
            focusManager.clearFocus()
        }
    }

    // 锁定之后手指已经离开条，收音自己继续；这一轮要是在别处结束（断线、麦克风打不开），
    // 条得自己收回来，否则它会停在锁定态，计时冻在那儿。刚落手那一帧 recording 还没翻真，
    // 先宽限一小段再判，免得开始录的那一帧把这一轮自己掐掉。
    LaunchedEffect(recording, gesture.phase) {
        val open = gesture.phase
        if (open == VoicePhase.Idle || recording) return@LaunchedEffect
        delay(CaptureGraceMs)
        if (!recording && gesture.phase == open) dispatch(VoiceInputEvent.TurnEnded)
    }

    // 垃圾桶跑一遍再真正作废：这一段是丢掉还是发出去，要等杯子把录音条吞下去才算数。
    val binComposition by rememberLottieComposition(
        LottieCompositionSpec.RawRes(R.raw.chat_audio_record_delete),
    )
    LaunchedEffect(discard?.token) {
        if (discard == null) return@LaunchedEffect
        delay(binComposition?.duration?.toLong() ?: BinFallbackMs)
        discard = null
        ended.value(true)
    }

    // 输入条被拿走（切回看、断线重连）时作废还挂在半空：这一轮当场收掉，别留着采集在跑。
    val pendingDiscard = rememberUpdatedState(discard)
    DisposableEffect(Unit) {
        onDispose { if (pendingDiscard.value != null) ended.value(true) }
    }

    // 焦点要等输入框挂上去、摆好那一帧再要：同一帧里连键盘一起叫，部分机型只认后者不认前者。
    LaunchedEffect(draftRequest) {
        if (draftRequest == 0) return@LaunchedEffect
        withFrameNanos { }
        if (!editing) return@LaunchedEffect
        focus.requestFocus()
        keyboard?.show()
    }

    // 返回键先把键盘收掉，焦点未必跟着走：在草稿态里按返回就直接退回空态，
    // 否则进过一次草稿之后长按说话可能再也按不出来。
    BackHandler(enabled = editing) {
        editing = false
        focusManager.clearFocus()
    }

    val sendDraft: () -> Unit = {
        val text = draft.trim()
        if (text.isNotEmpty()) {
            draft = ""
            editing = false
            focusManager.clearFocus()
            onSendText(text)
        }
    }

    // 作废动效播放期间界面读冻结的那一帧，手势机器本身已经回到 Idle。
    val frozen = discard
    val phase = frozen?.phase ?: gesture.phase
    // 草稿空着或纯语音线路时仍要能按住录：空输入框没有可编辑的东西，挡住手势只会让人以为麦克风坏了。
    val gestureLive = gesture.phase != VoicePhase.Idle || !acceptsText || !editing || draft.isEmpty()
    val dragging = phase == VoicePhase.Holding || phase == VoicePhase.Cancelling

    // 圆钮左移每帧吃进目标的 0.3：图形始终落后手指一截，松手自己追上来。
    val leftShift by animateFloatAsState(
        targetValue = when {
            frozen != null -> frozen.left
            dragging -> gesture.shift.left
            else -> 0f
        },
        animationSpec = if (dragging) snap() else tween(SettleMs),
        label = "circleLeft",
    )
    val progress = VoiceGesture.cancelProgress(leftShift, span)
    val scale = if (dragging) frozen?.scale ?: VoiceGesture.circleScale(progress) else 1f
    val diameter by animateDpAsState(
        targetValue = if (dragging) InputBarSpec.RecordSize else InputBarSpec.ActionSize,
        animationSpec = tween(GrowMs),
        label = "circleDiameter",
    )

    val inFlight = phase == VoicePhase.Locked || phase == VoicePhase.Paused
    val draftReady = acceptsText && draft.isNotBlank()
    val plane = inFlight || draftReady

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(InputBarSpec.Height),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val band = maxWidth
            val centerX = InputBarSpec.circleCenter(band)
            val pillWidth = InputBarSpec.pillWidth(band)

            // 常态占位只有贴底这一条：手势与胶囊长在里面。条上方那段留白是给会话列表用的，
            // 指针在这里什么也没按到，列表照常滚得动。
            // 圆钮画在画布那1 层，与这一条并列：常态与按住时它没有 click，按下自然落回这一条的手势；
            // 只剩发送那一档带 click，那时按下去只发不录。
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(InputBarSpec.RowHeight)
                    .then(
                        if (gestureLive) {
                            Modifier.pointerInput(span) { trackVoiceGesture(span, dispatch) }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                // 中：胶囊基座。宽度只由可用宽度算出，五档状态共用同一条，永不被圆钮挤动。
                val pillFill = when {
                    phase == VoicePhase.Idle && !acceptsText && gesture.pressed -> Palette.hairSoft
                    phase == VoicePhase.Idle && !acceptsText -> Palette.tint
                    else -> Palette.card
                }
                Box(
                    modifier = Modifier
                        .offset(x = InputBarSpec.SideInset, y = 0.dp)
                        .size(pillWidth, InputBarSpec.PillHeight)
                        .clip(PillShape)
                        .background(pillFill)
                        .border(1.dp, Palette.hairSoft, PillShape),
                ) {
                    when (phase) {
                        VoicePhase.Idle -> if (acceptsText) {
                            DraftRow(
                                draft = draft,
                                editing = editing,
                                onChange = { draft = it },
                                onSend = sendDraft,
                                onTap = requestDraft,
                                focus = focus,
                            )
                        } else {
                            VoiceOnlyRow()
                        }

                        VoicePhase.Holding, VoicePhase.Cancelling -> RecordingRow(
                            progress = if (frozen != null) 0f else progress,
                            leftShift = leftShift,
                            pillWidth = pillWidth,
                            elapsedMs = elapsedMs,
                            binPlaying = frozen != null,
                            binComposition = binComposition,
                        )

                        VoicePhase.Locked -> LockedRow(
                            elapsedMs = elapsedMs,
                            levels = levels,
                            levelFrame = levelFrame,
                            onCancel = { dispatch(VoiceInputEvent.Cancel) },
                        )

                        VoicePhase.Paused -> PausedRow(
                            preview = preview,
                            levels = levels,
                            levelFrame = levelFrame,
                            elapsedMs = elapsedMs,
                            binPlaying = frozen != null,
                            binComposition = binComposition,
                            onDiscard = { dispatch(VoiceInputEvent.Cancel) },
                            onToggle = onPreviewToggle,
                        )
                    }
                }

                // 光晕压在胶囊之上：按住时那一圈呼吸要从输入框上面淌过去，不能被纸白胶囊切掉。
                // 半径封顶在圆钮半径的一点六倍，同一个圆心：圆钮半径十，光晕就到十六为止。
                Blobs(
                    visible = dragging && frozen == null,
                    progress = progress,
                    levels = levels,
                    levelFrame = levelFrame,
                    centerX = centerX,
                    buttonRadius = diameter / 2 * scale,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // 圆钮落在整块画布上，不跟胶囊那条排在一起：常态四十八落回胶囊行、与胶囊同心，
            // 录音期长到八十二，上半圈得溢出到胶囊上方去，而那条只有五十六，装不下。
            ActionCircle(
                diameter = diameter,
                scale = scale,
                fill = when {
                    dragging -> Palette.clay
                    plane -> Palette.ink
                    else -> Palette.clay
                },
                glyph = if (dragging || !plane) FluentIcons.Mic else FluentIcons.Send,
                glyphSize = when {
                    dragging -> InputBarSpec.RecordMicGlyph
                    plane -> InputBarSpec.SendGlyph
                    else -> InputBarSpec.MicGlyph
                },
                label = when {
                    dragging -> "松开结束"
                    plane -> "发送"
                    else -> "按住说话"
                },
                onClick = when {
                    inFlight -> ({ dispatch(VoiceInputEvent.Send) })
                    phase == VoicePhase.Idle && draftReady -> sendDraft
                    else -> null
                },
                modifier = Modifier.offset(
                    x = centerX - diameter / 2 - leftShift.dp,
                    y = InputBarSpec.PillTop + InputBarSpec.PillHeight / 2 - diameter / 2,
                ),
            )

            // 顶：悬浮层。锁条、提示气泡、暂停键、恢复键都按固定纵向偏移漂着，不参与布局。
            // 这几件浮在常态占位那条之上，宿主是整块一百二十的画布，所以照样点得到。
            // 手指一往左挪，锁条与提示就收掉：这时候往上滑本就不该再锁，画板上那一帧这块也是空的。
            val holding = phase == VoicePhase.Holding && gesture.raw.left <= 0f

            val lockProgress = VoiceGesture.lockProgress(gesture.raw.up)
            LockChip(
                visible = holding,
                progress = lockProgress,
                travel = gesture.raw.up.dp,
                modifier = Modifier.offset(
                    x = centerX - InputBarSpec.LockWidth / 2,
                    y = InputBarSpec.LockBottom - InputBarSpec.LockHeight,
                ),
            )

            Tooltip(
                visible = holding,
                dim = 1f - ((lockProgress - TooltipFadeAt) / (1f - TooltipFadeAt)).coerceIn(0f, 1f),
                modifier = Modifier.offset(
                    x = centerX - InputBarSpec.LockWidth / 2 - InputBarSpec.TooltipGap - InputBarSpec.TooltipWidth,
                    y = InputBarSpec.LockBottom - InputBarSpec.LockHeight / 2 - InputBarSpec.TooltipHeight / 2,
                ),
            )

            HoldKey(
                visible = phase == VoicePhase.Locked,
                delayMs = PauseKeyDelayMs,
                enterMs = PauseKeyFadeMs,
                size = InputBarSpec.PauseSize,
                glyph = FluentIcons.Pause,
                glyphSize = 18.dp,
                label = "暂停收音",
                onClick = { dispatch(VoiceInputEvent.Pause) },
                modifier = Modifier.offset(
                    x = centerX - InputBarSpec.PauseSize / 2,
                    y = InputBarSpec.PillTop - InputBarSpec.FloatGap - InputBarSpec.PauseSize,
                ),
            )

            HoldKey(
                visible = phase == VoicePhase.Paused,
                delayMs = 0L,
                size = InputBarSpec.ResumeSize,
                glyph = FluentIcons.Mic,
                glyphSize = 18.dp,
                label = "继续收音",
                onClick = { dispatch(VoiceInputEvent.Resume) },
                modifier = Modifier.offset(
                    x = centerX - InputBarSpec.ResumeSize / 2,
                    y = InputBarSpec.PillTop - InputBarSpec.FloatGap - InputBarSpec.ResumeSize,
                ),
            )
        }
    }
}

/**
 * 双层 blob 光晕。顶点数、相位与抖动照 BlobDrawable，半径改成跟着圆钮算：
 * 同一个圆心上，光晕半径在圆钮半径的一倍到一点六倍之间，静下来贴住圆钮，说话时往外涨六成，
 * 左滑整体按进度收回去。顶点各自在自己的比例上抖，最外那颗正好落在包络上，越不过一点六倍。
 */
@Suppress("UNUSED_EXPRESSION")
@Composable
private fun Blobs(
    visible: Boolean,
    progress: Float,
    levels: FloatArray,
    levelFrame: Long,
    centerX: Dp,
    buttonRadius: Dp,
    modifier: Modifier = Modifier,
) {
    // 内层抖得深一点、外层浅一点，两层错开就成了那圈晕；比例对着圆钮量，不写死尺寸。
    val tiny = remember { BlobRing(vertices = 11, minRatio = 0.839f) }
    val big = remember { BlobRing(vertices = 12, minRatio = 0.874f) }
    Canvas(modifier = modifier) {
        // 读一次帧计数，电平每换一帧就重绘一次；数组在采集侧原地复用，没有别的信号可用。
        levelFrame
        if (!visible) return@Canvas
        val reveal = (progress / VoiceGesture.LockableProgress).coerceIn(0f, 1f)
        if (reveal <= 0f) return@Canvas
        val amplitude = levels.maxOrNull()?.coerceIn(0f, 1f) ?: 0f
        // 圆心按画布底边量：底留八，再往上半个胶囊。放在底下那一条里也是同一个点。
        val center = Offset(
            centerX.toPx(),
            size.height - InputBarSpec.BaseBottom.toPx() - InputBarSpec.PillHeight.toPx() / 2f,
        )
        // 圆钮正在长大、左滑时在缩，包络按它每一帧的半径算，不取 82 那个终值。
        big.draw(this, center, levelFrame, amplitude, reveal, Palette.clay.copy(alpha = 0.18f), density, buttonRadius)
        tiny.draw(this, center, levelFrame, amplitude, reveal, Palette.clay.copy(alpha = 0.28f), density, buttonRadius)
    }
}

/**
 * 一团 blob 的顶点与相位。每个顶点各自独立地在两个比例、两个角度之间插值，
 * 相邻顶点用三次贝塞尔接起来，控制柄按两半径的均值算，轮廓因此一直闭合顺滑。
 * 比例量的是圆钮半径的倍数：一表示贴住圆钮，一点六是电平拉满时的外沿。
 */
private class BlobRing(
    private val vertices: Int,
    private val minRatio: Float,
) {
    private val ratio = FloatArray(vertices)
    private val angle = FloatArray(vertices)
    private val nextRatio = FloatArray(vertices)
    private val nextAngle = FloatArray(vertices)
    private val progress = FloatArray(vertices)
    private val speed = FloatArray(vertices)
    private val random = Random(vertices * 7919)
    private val path = Path()
    private val control = ((4.0 / 3.0) * tan(PI / (2 * vertices))).toFloat()
    private var smoothed = 0f
    private var lastFrame = Long.MIN_VALUE

    init {
        for (i in 0 until vertices) {
            seed(ratio, angle, i)
            seed(nextRatio, nextAngle, i)
        }
    }

    private fun seed(intoRatio: FloatArray, intoAngle: FloatArray, index: Int) {
        val wobble = 360f / vertices * 0.05f
        intoRatio[index] = minRatio + random.nextFloat() * (1f - minRatio)
        intoAngle[index] = 360f / vertices * index + (random.nextFloat() - 0.5f) * wobble
        speed[index] = 0.017f + 0.003f * random.nextFloat()
    }

    fun draw(
        scope: DrawScope,
        center: Offset,
        frame: Long,
        amplitude: Float,
        reveal: Float,
        color: Color,
        density: Float,
        buttonRadius: Dp,
    ) {
        // 电平每帧只吃进新值的 0.1，二十毫秒一帧的分贝被压成呼吸。
        smoothed = smoothed * 0.9f + amplitude * 0.1f
        if (frame != lastFrame) {
            lastFrame = frame
            for (i in 0 until vertices) {
                progress[i] += speed[i] * 0.8f + smoothed * speed[i] * 8.2f * 1.01f
                if (progress[i] >= 1f) {
                    progress[i] = 0f
                    ratio[i] = nextRatio[i]
                    angle[i] = nextAngle[i]
                    seed(nextRatio, nextAngle, i)
                }
            }
        }
        // 包络：圆钮半径乘一加六成电平，再乘进度。顶点比例本身不超过一，最外沿就封在一点六倍。
        val envelope = buttonRadius.value * (1f + HaloGrowth * smoothed) * reveal
        // 路径每帧复用同一条，五十一帧每秒不再给垃圾回收添活。
        path.reset()
        for (i in 0 until vertices) {
            val next = if (i + 1 < vertices) i + 1 else 0
            val r1 = lerp(ratio[i], nextRatio[i], progress[i]) * envelope * density
            val r2 = lerp(ratio[next], nextRatio[next], progress[next]) * envelope * density
            val a1 = lerp(angle[i], nextAngle[i], progress[i])
            val a2 = lerp(angle[next], nextAngle[next], progress[next])
            val handle = control * (minOf(r1, r2) + (maxOf(r1, r2) - minOf(r1, r2)) / 2f)
            val start = center + rotate(0f, -r1, a1)
            val startControl = center + rotate(handle, -r1, a1)
            val end = center + rotate(0f, -r2, a2)
            val endControl = center + rotate(-handle, -r2, a2)
            if (i == 0) path.moveTo(start.x, start.y)
            path.cubicTo(startControl.x, startControl.y, endControl.x, endControl.y, end.x, end.y)
        }
        scope.drawPath(path, color)
    }

    private fun lerp(from: Float, to: Float, at: Float): Float = from * (1f - at) + to * at

    private fun rotate(x: Float, y: Float, degrees: Float): Offset {
        val radians = degrees * PI / 180.0
        val c = cos(radians).toFloat()
        val s = sin(radians).toFloat()
        return Offset(x * c - y * s, x * s + y * c)
    }
}

/** 空态与文字态：左边一句提示或一个输入框。右端那颗圆钮不在这只胶囊里。 */
@Composable
private fun DraftRow(
    draft: String,
    editing: Boolean,
    onChange: (String) -> Unit,
    onSend: () -> Unit,
    onTap: () -> Unit,
    focus: FocusRequester,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 20.dp, end = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (editing) {
            @Suppress("DEPRECATION")
            BasicTextField(
                value = draft,
                onValueChange = onChange,
                singleLine = true,
                textStyle = DraftStyle,
                cursorBrush = SolidColor(Palette.clayDeep),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
                decorationBox = { field ->
                    // 输入框一挂上去，占位那句就得由它自己画：空草稿只留一条光秃秃的纸白胶囊，
                    // 看不出这一行是干什么的。
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (draft.isEmpty()) {
                            Text(text = Placeholder, style = PlaceholderStyle, maxLines = 1)
                        }
                        field()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    // 返回键只收键盘不收焦点，输入框还握着焦点时再点一下不会再要一次键盘，
                    // 于是光标在闪、键盘不来。这里只读不消费，点一下就把键盘请回来。
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            if (waitForUpOrCancellation(pass = PointerEventPass.Initial) != null) {
                                onTap()
                            }
                        }
                    },
            )
        } else {
            val text: @Composable () -> Unit = {
                Text(
                    text = draft.ifEmpty { Placeholder },
                    style = if (draft.isEmpty()) PlaceholderStyle else DraftStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 有草稿时圆钮是纸飞机，点它就是发出去；要改就得点这一行字，把输入框拉回来。
            // 这一行只负责点开输入框，按下不铺任何底色：底色一出现整条胶囊就在指下变色。
            Pressable(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.CenterStart,
                contentDescription = "编辑草稿",
                pressing = Color.Transparent,
                onClick = onTap,
            ) { text() }
        }
    }
}

/** 不支持文字输入的语音线路：整条胶囊收成按住说话的触控条，不再露出假装可点的输入框。 */
@Composable
private fun VoiceOnlyRow() {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = FluentIcons.Mic,
            contentDescription = null,
            tint = Palette.ink2,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = VoiceOnlyPlaceholder,
            style = PlaceholderStyle.copy(color = Palette.ink2, fontWeight = FontWeight.Medium),
            maxLines = 1,
        )
    }
}

/**
 * 录音态：左端一颗陶土圆点、计时、左向折角箭头与「滑动以取消」。
 * 手指往左一挪，圆点换成垃圾桶、计时右移，滑到四成五以下这三样一起转陶土深色。
 */
@Composable
private fun RecordingRow(
    progress: Float,
    leftShift: Float,
    pillWidth: Dp,
    elapsedMs: Long,
    binPlaying: Boolean,
    binComposition: LottieComposition?,
) {
    val staged = progress < VoiceGesture.ReleaseCancelBelow
    // 锁定态点「取消」与按住时滑出去一样，都落进垃圾桶：只要在播那支动效，左端就换成桶位。
    val sliding = progress < 1f || binPlaying
    val tone = if (staged) Palette.clayDeep else Palette.ink3
    Box(modifier = Modifier.fillMaxSize()) {
        if (sliding) {
            TrashSlot(
                left = 16.dp,
                tint = tone,
                playing = binPlaying,
                composition = binComposition,
                fromRed = staged,
                modifier = Modifier.offset(y = InputBarSpec.TrashSlotTop),
            )
            Text(
                text = formatBarClock(elapsedMs),
                style = ClockStyle.copy(color = if (staged) Palette.clayDeep else Palette.ink),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = 48.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = 16.dp)
                    .size(InputBarSpec.DotSize)
                    .background(Palette.clayDeep, CircleShape),
            )
            Text(
                text = formatBarClock(elapsedMs),
                style = ClockStyle,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = 36.dp),
            )
        }
        // 提示跟手指走：位移取「整条胶囊宽度的四分之一乘上走掉的比例，再叠三成圆钮位移」，
        // 与源码里 slideDelta 那条算式同一个口径；没动的时候原地轻轻摆，一眼看出这一行可以滑。
        val wobble by rememberInfiniteTransition(label = "slideWobble").animateFloat(
            initialValue = -WobbleSpan,
            targetValue = WobbleSpan,
            animationSpec = infiniteRepeatable(
                animation = tween(WobbleMs, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "slideWobbleOffset",
        )
        val drifting = !sliding && !staged
        val hintShift = -(pillWidth / 4) * (1f - progress) + leftShift.dp * 0.3f +
            if (drifting) wobble.dp else 0.dp
        val stage by animateFloatAsState(
            targetValue = if (staged) 1f else 0f,
            animationSpec = tween(StageMs),
            label = "slideStage",
        )
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = 156.dp + hintShift)
                .graphicsLayer { alpha = VoiceGesture.hintAlpha(progress) },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    FluentIcons.ChevRight,
                    contentDescription = null,
                    modifier = Modifier
                        .size(14.dp)
                        .rotate(180f)
                        .graphicsLayer { alpha = 1f - stage },
                    tint = tone,
                )
                Spacer(Modifier.width(4.dp))
                Box {
                    Text(
                        text = "滑动以取消",
                        style = SlideStyle.copy(color = tone),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.graphicsLayer {
                            alpha = 1f - stage
                            translationY = stage * StageDrop * density
                        },
                    )
                    if (stage > 0f) {
                        Text(
                            text = "松手取消",
                            style = SlideStyle.copy(color = Palette.clayDeep, fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            modifier = Modifier.graphicsLayer {
                                alpha = stage
                                translationY = -(1f - stage) * StageDrop * density
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 锁定态：可点的「取消」、陶土圆点、计时，右侧一溜实时电平柱。 */
@Composable
private fun LockedRow(
    elapsedMs: Long,
    levels: FloatArray,
    levelFrame: Long,
    onCancel: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Pressable(
            onClick = onCancel,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = 16.dp),
        ) {
            Text(
                text = "取消",
                style = CancelStyle,
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 6.dp),
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = 74.dp)
                .size(InputBarSpec.DotSize)
                .background(Palette.clayDeep, CircleShape),
        )
        Text(
            text = formatBarClock(elapsedMs),
            style = ClockStyle,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = 94.dp),
        )
        LiveBars(
            levels = levels,
            levelFrame = levelFrame,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = 162.dp)
                .width(InputBarSpec.LiveBarStep * (InputBarSpec.LiveBarCount - 1) + InputBarSpec.LiveBarWidth)
                .height(InputBarSpec.LiveBarMax),
        )
    }
}

/** 暂停态：左边垃圾桶，中间二百三十六乘三十二的深色时间轴。 */
@Composable
private fun PausedRow(
    preview: VoicePreview?,
    levels: FloatArray,
    levelFrame: Long,
    elapsedMs: Long,
    binPlaying: Boolean,
    binComposition: LottieComposition?,
    onDiscard: () -> Unit,
    onToggle: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        TrashSlot(
            left = 14.dp,
            tint = Palette.ink3,
            playing = binPlaying,
            composition = binComposition,
            onClick = onDiscard,
            modifier = Modifier.offset(y = InputBarSpec.TrashSlotTop),
        )
        Timeline(
            preview = preview,
            levels = levels,
            levelFrame = levelFrame,
            elapsedMs = elapsedMs,
            onToggle = onToggle,
            modifier = Modifier
                .offset(x = 44.dp, y = InputBarSpec.PillHeight / 2 - InputBarSpec.TimelineHeight / 2)
                .size(InputBarSpec.TimelineWidth, InputBarSpec.TimelineHeight),
        )
    }
}

/** 垃圾桶位：平时是矢量图元，作废时换成 Telegram 那支吞噬动效，播一次就弃。 */
@Composable
private fun TrashSlot(
    left: Dp,
    tint: Color,
    playing: Boolean,
    composition: LottieComposition?,
    modifier: Modifier = Modifier,
    fromRed: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    // 桶体在画布里只占七成宽与八成四高、正居中（100 见方的画布，实体落在 15～85 与 8～92）。
    // 所以画布摆多大，桶体就以画布中心为准长多大：铺成二十四、与二十二那颗图元同中心，
    // 图元换成动效时不跳，也不会被胶囊的下边缘切掉。
    val binSize = 24.dp
    Box(
        modifier = modifier
            .offset(x = left)
            .size(InputBarSpec.TrashGlyph),
    ) {
        if (playing && composition != null) {
            val frame by animateLottieCompositionAsState(
                composition = composition,
                iterations = 1,
                isPlaying = true,
                restartOnPlay = true,
                // 滑动那一刻桶已经是陶土深色了，从红桶那一段起播，别让它先灰一下再红。
                clipSpec = if (fromRed) RedPhase else null,
            )
            LottieAnimation(
                composition = composition,
                progress = { frame },
                modifier = Modifier
                    .offset(
                        x = (InputBarSpec.TrashGlyph - binSize) / 2,
                        y = (InputBarSpec.TrashGlyph - binSize) / 2,
                    )
                    .size(binSize),
            )
        } else {
            val glyph: @Composable () -> Unit = {
                Icon(
                    FluentIcons.Delete,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    tint = if (playing) Palette.clayDeep else tint,
                )
            }
            if (onClick != null) {
                Pressable(
                    modifier = Modifier.fillMaxSize(),
                    contentDescription = "丢掉这段录音",
                    onClick = onClick,
                ) { glyph() }
            } else {
                glyph()
            }
        }
    }
}

/**
 * 深色时间轴：左端陶土播放键，中段三十二根柱按预览波形画，已播部分陶土实底、未播压到四成五。
 * 没有预览数据时退回实时电平与已录时长，不留一段空白。
 */
@Composable
private fun Timeline(
    preview: VoicePreview?,
    levels: FloatArray,
    levelFrame: Long,
    elapsedMs: Long,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val previewBars = remember(preview?.waveform) {
        preview?.let { resample(waveAmplitudes(it.waveform), InputBarSpec.PreviewBarCount) }
    }
    val liveBars = remember(levelFrame) { resample(levels, InputBarSpec.PreviewBarCount) }
    val bars = previewBars ?: liveBars
    val played = preview?.progress?.coerceIn(0f, 1f) ?: 0f
    val duration = preview?.durationMs ?: elapsedMs
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(InputBarSpec.TimelineRadius))
            .background(Palette.ink),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val left = 36.dp.toPx()
            val right = 51.dp.toPx()
            val barWidth = InputBarSpec.PreviewBarWidth.toPx()
            val span = size.width - left - right - barWidth
            val gap = span / (bars.size - 1).coerceAtLeast(1)
            val minHeight = InputBarSpec.PreviewBarMin.toPx()
            val maxHeight = InputBarSpec.PreviewBarMax.toPx()
            val centerY = size.height / 2f
            bars.forEachIndexed { index, level ->
                val height = minHeight + (maxHeight - minHeight) * level.coerceIn(0f, 1f)
                val playedPart = index.toFloat() / (bars.size - 1).coerceAtLeast(1) <= played
                drawRoundRect(
                    color = if (playedPart) Palette.clay else Color.White.copy(alpha = UnplayedAlpha),
                    topLeft = Offset(left + index * gap, centerY - height / 2f),
                    size = Size(barWidth, height),
                    cornerRadius = CornerRadius(barWidth / 2f),
                )
            }
        }
        Pressable(
            modifier = Modifier
                .offset(x = 4.dp, y = 4.dp)
                .size(InputBarSpec.PlaySize),
            shape = CircleShape,
            resting = Palette.clay,
            pressing = pressedTone(Palette.clay),
            contentDescription = if (preview?.playing == true) "暂停试听" else "试听这段录音",
            onClick = onToggle,
        ) {
            Icon(
                if (preview?.playing == true) FluentIcons.Pause else FluentIcons.Play,
                contentDescription = null,
                modifier = Modifier.size(InputBarSpec.PlayGlyph),
                tint = Color.White,
            )
        }
        Text(
            text = formatDuration(duration),
            style = DurationStyle,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset(x = 194.dp),
        )
    }
}

/** 实时电平柱：十八根，三宽六距，高度在四到二十之间跟电平走。 */
@Suppress("UNUSED_EXPRESSION")
@Composable
private fun LiveBars(levels: FloatArray, levelFrame: Long, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        // 电平每换一帧重画一次，数组由采集侧原地复用，没有别的信号可用。
        levelFrame
        val barWidth = InputBarSpec.LiveBarWidth.toPx()
        val step = InputBarSpec.LiveBarStep.toPx()
        val minHeight = InputBarSpec.LiveBarMin.toPx()
        val maxHeight = InputBarSpec.LiveBarMax.toPx()
        val centerY = size.height / 2f
        for (index in 0 until InputBarSpec.LiveBarCount) {
            val at = levels.size - InputBarSpec.LiveBarCount + index
            val level = if (at >= 0 && at < levels.size) levels[at].coerceIn(0f, 1f) else 0f
            val height = minHeight + (maxHeight - minHeight) * level
            drawRoundRect(
                color = Palette.clay.copy(alpha = 0.75f),
                topLeft = Offset(index * step, centerY - height / 2f),
                size = Size(barWidth, height),
                cornerRadius = CornerRadius(barWidth / 2f),
            )
        }
    }
}

/**
 * 圆钮：空态四十八的陶土麦克风，录音时长到八十二，有草稿或锁定时是墨色纸飞机。
 * 左滑时按进度缩到七成并跟手左移，缩放走图形层，直径动画不参与。
 */
@Composable
private fun ActionCircle(
    diameter: Dp,
    scale: Float,
    fill: Color,
    glyph: ImageVector,
    glyphSize: Dp,
    label: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val content: @Composable () -> Unit = {
        Icon(
            glyph,
            contentDescription = null,
            modifier = Modifier.size(glyphSize),
            tint = Color.White,
        )
    }
    val sized = modifier
        .size(diameter)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    if (onClick != null) {
        Pressable(
            modifier = sized,
            shape = CircleShape,
            resting = fill,
            pressing = pressedTone(fill),
            contentDescription = label,
            onClick = onClick,
        ) { content() }
    } else {
        Box(
            modifier = sized
                .clip(CircleShape)
                .background(fill)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

/** 悬浮键：纸白圆钮加细描边，只做透明度进出，延迟落地之后才可点。 */
@Composable
private fun HoldKey(
    visible: Boolean,
    delayMs: Long,
    size: Dp,
    glyph: ImageVector,
    glyphSize: Dp,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enterMs: Int = SettleMs,
) {
    // 入场是延迟淡入，内容却当帧就挂进树：点击要等延迟走完才开，
    // 否则锁定之后第二下会隔着看不见的键静默切进暂停。
    var live by remember { mutableStateOf(false) }
    LaunchedEffect(visible) {
        live = false
        if (!visible) return@LaunchedEffect
        if (delayMs > 0) delay(delayMs)
        live = true
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(enterMs, delayMillis = delayMs.toInt())),
        exit = fadeOut(tween(SettleMs)),
        modifier = modifier,
    ) {
        Pressable(
            modifier = Modifier.size(size),
            shape = CircleShape,
            resting = Palette.card,
            border = BorderStroke(1.dp, Palette.hair),
            enabled = live,
            contentDescription = label,
            onClick = onClick,
        ) {
            Icon(glyph, contentDescription = null, modifier = Modifier.size(glyphSize), tint = Palette.clay)
        }
    }
}

/**
 * 锁条：上边一枚折角箭头，下边一把陶土锁，底边浮在八十二圆钮顶上十六。
 * 上滑的过程全在这块上：锁条始终正放，跟着手指往上走，同时收窄一成六。
 */
@Composable
private fun LockChip(visible: Boolean, progress: Float, travel: Dp, modifier: Modifier = Modifier) {
    val lift = (travel * 0.45f).coerceAtMost(MaxLockRise)
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(SettleMs)),
        exit = fadeOut(tween(SettleMs)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .size(InputBarSpec.LockWidth, InputBarSpec.LockHeight)
                .graphicsLayer {
                    val shrink = 1f - 0.16f * progress
                    scaleX = shrink
                    scaleY = shrink
                    translationY = -lift.toPx()
                }
                .clip(RoundedCornerShape(InputBarSpec.LockRadius))
                .background(Palette.card)
                .border(1.dp, Palette.hair, RoundedCornerShape(InputBarSpec.LockRadius))
                .padding(top = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                FluentIcons.ChevUp,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = Palette.ink3,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Icon(
                FluentIcons.LockOpen,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = Palette.clay,
            )
        }
    }
}

/** 锁条左边的墨色气泡，纵向与锁条同中心，走过两成往上就淡掉。 */
@Composable
private fun Tooltip(visible: Boolean, dim: Float, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(SettleMs)),
        exit = fadeOut(tween(SettleMs)),
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .size(InputBarSpec.TooltipWidth, InputBarSpec.TooltipHeight)
                .graphicsLayer { alpha = dim }
                .clip(RoundedCornerShape(6.dp))
                .background(Palette.ink),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "上滑以锁定", style = TooltipStyle, maxLines = 1)
        }
    }
}

/** 一次按压从头管到底：先等一百九十毫秒看是点击还是按住，按住之后就一路跟手。 */
private suspend fun PointerInputScope.trackVoiceGesture(
    span: Float,
    dispatch: (VoiceInputEvent) -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        dispatch(VoiceInputEvent.Down(down.uptimeMillis))
        // 双触抑制只在机器里判一次：这里再存一份时间戳会多造一次抬手事件，
        // 机器那边被抑制的按压本来就不认 Held 与 Up。
        val releasedEarly = withTimeoutOrNull(VoiceGesture.HoldMs) { waitForRelease() }
        if (releasedEarly != null) {
            dispatch(VoiceInputEvent.Up(0f, 0f))
            return@awaitEachGesture
        }
        dispatch(VoiceInputEvent.Held(SystemClock.uptimeMillis()))

        val tracker = VelocityTracker()
        var settled = false
        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                tracker.addPosition(change.uptimeMillis, change.position)
                val velocity = tracker.calculateVelocity()
                val left = max(0f, -(change.position.x - down.position.x) / density)
                val up = max(0f, -(change.position.y - down.position.y) / density)
                val leftSpeed = max(0f, -velocity.x / density)
                val upSpeed = max(0f, -velocity.y / density)
                dispatch(VoiceInputEvent.Move(left, up, leftSpeed, upSpeed, span))
                if (!change.pressed) {
                    dispatch(VoiceInputEvent.Up(leftSpeed, upSpeed, span))
                    settled = true
                    break
                }
                change.consume()
            }
        } finally {
            // 手势被系统掐断（来电、下拉通知栏、多指）时抬手事件不会回来，这里补一次收尾。
            if (!settled) dispatch(VoiceInputEvent.Up(0f, 0f))
        }
    }
}

private suspend fun AwaitPointerEventScope.waitForRelease() {
    while (true) {
        val event = awaitPointerEvent()
        if (event.changes.none { it.pressed }) return
    }
}

/** 录音时长读到秒，形如 0:28。 */
private fun formatDuration(ms: Long): String {
    val seconds = ms / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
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
