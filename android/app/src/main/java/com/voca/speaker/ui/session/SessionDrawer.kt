package com.voca.speaker.ui.session

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.voca.speaker.data.SessionGroup
import com.voca.speaker.data.SessionRecord
import com.voca.speaker.data.groupedByDay
import com.voca.speaker.domain.PracticeMode
import com.voca.speaker.domain.VocabCard
import com.voca.speaker.ui.component.FloatingPanel
import com.voca.speaker.ui.component.FloatingShadowInset
import com.voca.speaker.ui.component.NightButton
import com.voca.speaker.ui.component.NightButtonKind
import com.voca.speaker.ui.component.NightButtonSize
import com.voca.speaker.ui.component.NightCheck
import com.voca.speaker.ui.component.NightField
import com.voca.speaker.ui.component.NightIconButton
import com.voca.speaker.ui.component.NightIconButtonKind
import com.voca.speaker.ui.component.NightPill
import com.voca.speaker.ui.component.NightSheetHeader
import com.voca.speaker.ui.component.NightStatChip
import com.voca.speaker.ui.component.Pressable
import com.voca.speaker.ui.component.VocaAnchorPositionProvider
import com.voca.speaker.ui.component.VocaTextField
import com.voca.speaker.ui.component.nightScoreColor
import com.voca.speaker.ui.component.practiceModeVisual
import com.voca.speaker.ui.icon.FluentIcons
import com.voca.speaker.ui.overlay.OverlayController
import com.voca.speaker.ui.overlay.VocaModal
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.Radius
import com.voca.speaker.ui.theme.Spacing
import com.voca.speaker.ui.theme.Type
import com.voca.speaker.ui.theme.VocaMotion
import com.voca.speaker.ui.theme.rememberPrefersReducedMotion
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 会话没写过名字时界面上那句占位。 */
private const val UntitledSession = "本次会话"

/** 菜单里那行字：十三号中等字重亮白，删除那行换危险色。 */
private val MenuLabel = Type.uiStrong.copy(fontSize = 13.sp, lineHeight = 19.sp, color = Palette.text1)
private val MenuLabelDanger = MenuLabel.copy(color = Palette.danger)

/** 语块特训在生词库尚空时提供的四条默认高频口语语块（对应夜光 C6 设计稿）。 */
private val DefaultDrillChunks: List<VocabCard> = listOf(
    VocabCard("seed-snowed-under", "snowed under", "", "忙得不可开交", "", "snowed under", 0),
    VocabCard("seed-get-a-chance-to", "get a chance to", "", "有机会做某事", "", "get a chance to", 0),
    VocabCard("seed-up-to-my-ears", "up to my ears", "", "深陷其中、忙不过来", "", "up to my ears", 0),
    VocabCard("seed-a-lot-to-do-with", "it has a lot to do with", "", "与……大有关系", "", "it has a lot to do with", 0),
)

/** 会话行菜单的三项去向与退场；退场走浮层外的点击与返回键。 */
private class SessionMenuActions(
    val onRename: () -> Unit,
    val onBatchSelect: () -> Unit,
    val onDelete: () -> Unit,
    val onDismiss: () -> Unit,
)

/**
 * 抽屉几何常数：右侧检索、新建会话、按天摊开的会话、底栏设置与连续天数。
 * 主卡片右推一个抽屉宽、等比缩到 0.94、圆角跟着进度长到 32，黑蒙层压到六成。
 */
object SessionDrawerSpec {
    val WidthRatio = 0.82f
    val MaxWidth = 320.dp
    val Peek = 48.dp

    val SearchButton = 36.dp
    val SearchIcon = 20.dp
    val SearchFieldHeight = 36.dp

    val NewRowHeight = 52.dp
    val NewGlyph = 24.dp

    val RowHeight = 44.dp
    val NightRowHeight = 56.dp

    /** 行尾那枚更多图标：十六的图形，只出现在正在看的那一行。 */
    val MoreGlyph = 16.dp

    /** 会话行菜单的宽度与行高。 */
    val MenuWidth = 232.dp
    val MenuRowHeight = 44.dp
    val MenuGlyph = 16.dp
    val MenuRuleWidth = 200.dp

    /** 选择态的勾选框与批量条。 */
    val CheckBox = 18.dp
    val CheckBoxRadius = 5.dp
    val CheckGlyph = 12.dp
    val BatchButtonHeight = 32.dp

    val SettingsButton = 44.dp
    val SettingsIcon = 22.dp

    /** 底栏那条录音带不让位：从它上面起手的横滑不算拉开抽屉，免得与长按录音抢。 */
    val SwipeGuardBottom = 96.dp
    val HeaderHeight = 44.dp
    val HeaderGap = 12.dp
    val ListGap = 12.dp
    val DockPadding = 12.dp

    val VelocityThreshold = 250.dp
    val OpenMs = 300
    val CloseMs = 240

    const val ContentScale = 0.94f
    const val VeilAlpha = 0.6f

    val CardShadow = 20.dp

    /**
     * 卡片圆角只跟进度走：前半程零到二十六，后半程二十六到三十二。
     */
    fun cardRadius(progress: Float): Dp {
        val p = progress.coerceIn(0f, 1f)
        return if (p <= 0.5f) {
            Radius.drawerCardMid * (p / 0.5f)
        } else {
            Radius.drawerCardMid + (Radius.drawerCard - Radius.drawerCardMid) * ((p - 0.5f) / 0.5f)
        }
    }
}

/** 屏宽决定抽屉宽：比例与上下限一起收，窄屏也不会把抽屉撑满。 */
fun drawerWidth(screen: Dp): Dp = minOf(
    SessionDrawerSpec.MaxWidth,
    screen * SessionDrawerSpec.WidthRatio,
    screen - SessionDrawerSpec.Peek,
)

/**
 * 松手后落哪一档：速度先说话，速度不够就看走过没走过半程。
 * 门限速度由调用方按密度换算成像素每秒；进度两边共用，开与关是同一个判据。
 */
internal fun drawerTarget(
    progress: Float,
    velocityPx: Float,
    velocityPxThreshold: Float,
): Boolean = when {
    velocityPx > velocityPxThreshold -> true
    velocityPx < -velocityPxThreshold -> false
    else -> progress > 0.5f
}

/**
 * 抽屉进度只有一个来源：0 收起、1 展开。拖动直接写这个值，跟手；松手时将真实 fling 速度
 * 注入临界阻尼弹簧（[VocaMotion.drawerProgressSpec]），中途再次起手自动接管位置并清速，
 * 不跳变、不丢动量。进度在 graphicsLayer 阶段读取，逐帧不重组。
 */
@Stable
class DrawerState internal constructor(
    private val scope: CoroutineScope,
    private val reducedMotion: Boolean = false,
) {

    internal val fraction = mutableFloatStateOf(0f)

    val progress: State<Float> get() = fraction

    val current: Float get() = fraction.floatValue

    private var animation: Job? = null
    private var velocity: Float = 0f

    fun open(initialVelocity: Float = velocity) = animateTo(1f, initialVelocity)

    fun close(initialVelocity: Float = velocity) = animateTo(0f, initialVelocity)

    /** 拖动抢在动画前头：原地掐掉在跑的那一段，从当前进度接着走，不回跳也不多跑一帧。 */
    fun dragTo(progress: Float) {
        animation?.cancel()
        animation = null
        velocity = 0f
        fraction.floatValue = progress.coerceIn(0f, 1f)
    }

    private fun animateTo(target: Float, initialVelocity: Float) {
        animation?.cancel()
        val start = fraction.floatValue
        if (start == target && initialVelocity == 0f) {
            velocity = 0f
            return
        }
        if (reducedMotion) {
            fraction.floatValue = target
            velocity = 0f
            return
        }
        val clampedVelocity = initialVelocity.coerceIn(-6f, 6f)
        animation = scope.launch {
            try {
                animate(
                    initialValue = start,
                    targetValue = target,
                    initialVelocity = clampedVelocity,
                    animationSpec = VocaMotion.drawerProgressSpec,
                ) { value, currentVelocity ->
                    fraction.floatValue = value.coerceIn(0f, 1f)
                    velocity = currentVelocity
                }
            } finally {
                if (fraction.floatValue == target) velocity = 0f
            }
        }
    }
}

@Composable
fun rememberDrawerState(): DrawerState {
    val scope = rememberCoroutineScope()
    val reducedMotion = rememberPrefersReducedMotion()
    return remember(scope, reducedMotion) { DrawerState(scope, reducedMotion) }
}

/**
 * 抽屉外壳：抽屉垫在底层，主卡片带着暗蒙层向右推，露出左边这一条。
 * 往右拉出来与往左推回去是同一段手势，卡片与抽屉上都算数；点卡片、按返回键也能收起。
 */
@Composable
fun DrawerScaffold(
    state: DrawerState,
    gesturesEnabled: Boolean = true,
    drawer: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val width = drawerWidth(maxWidth)
        val density = LocalDensity.current
        val widthPx = with(density) { width.toPx() }
        val velocityPx = with(density) { SessionDrawerSpec.VelocityThreshold.toPx() }
        val guardPx = with(density) { SessionDrawerSpec.SwipeGuardBottom.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val shadowPx = with(density) { SessionDrawerSpec.CardShadow.toPx() }
        val controls = remember(state, widthPx, velocityPx) {
            DrawerControls(state, widthPx, velocityPx)
        }
        // 遮罩只跟着抽屉一起生灭：收起状态下不留任何指针节点，主界面的顶栏、气泡与输入条照常响应。
        val shown = remember(state) { derivedStateOf { state.fraction.floatValue > 0f } }

        // 手势层挂在没被变换的这一层上，抽屉与卡片都是它的孩子：指针坐标因此就是屏幕坐标。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Palette.bg)
                .clipToBounds()
                .then(
                    if (gesturesEnabled) {
                        Modifier.pointerInput(controls, guardPx, heightPx) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                // 底栏那条带子归录音，从它上面起手不拉抽屉。
                                if (down.position.y > heightPx - guardPx) return@awaitEachGesture
                                var origin = 0f
                                var anchored = false
                                val (dragged, velocity) = trackHorizontal(
                                    down = down,
                                    canDragLeft = controls.state.current > 0.001f,
                                ) { dx ->
                                    if (!anchored) {
                                        origin = controls.state.current
                                        anchored = true
                                    }
                                    controls.dragTo(origin, dx)
                                }
                                if (dragged) controls.settle(velocity)
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(width)
                    .fillMaxHeight()
                    .graphicsLayer {
                        val p = state.fraction.floatValue
                        translationX = widthPx * (p - 1f)
                        val drawerScale = SessionDrawerSpec.ContentScale + (1f - SessionDrawerSpec.ContentScale) * p
                        scaleX = drawerScale
                        scaleY = drawerScale
                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                    },
            ) {
                drawer()
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = state.fraction.floatValue
                        translationX = widthPx * p
                        val scale = 1f - (1f - SessionDrawerSpec.ContentScale) * p
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0.5f, 0.5f)
                        shape = RoundedCornerShape(SessionDrawerSpec.cardRadius(p))
                        clip = p > 0.001f
                        shadowElevation = shadowPx * p
                        spotShadowColor = Palette.shade
                        ambientShadowColor = Palette.shade
                    }
                    .background(Palette.bg),
            ) {
                content()
                if (shown.value) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .drawBehind {
                                val alpha = SessionDrawerSpec.VeilAlpha * state.fraction.floatValue
                                if (alpha > 0f) drawRect(Color.Black.copy(alpha = alpha))
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { state.close() },
                    )
                }
            }
        }
    }
}

@Stable
private class DrawerControls(
    val state: DrawerState,
    private val widthPx: Float,
    private val velocityPx: Float,
) {
    fun dragTo(origin: Float, pixels: Float) {
        if (widthPx <= 0f) return
        state.dragTo(origin + pixels / widthPx)
    }

    fun settle(velocity: Float) {
        val open = drawerTarget(state.current, velocity, velocityPx)
        val normalizedVelocity = if (widthPx > 0f) velocity / widthPx else 0f
        if (open) state.open(normalizedVelocity) else state.close(normalizedVelocity)
    }
}

/**
 * 声明本区域归横向滚动控件独占（如空舞台玩法卡与统计芯片条）：
 * 仅在横向位移越过 touchSlop 且大于纵向位移时消费水平移动事件，
 * 保证轻点交给卡片、纵滑交给外层页面、横滑即使触及最左边界也不会漏给外层会话抽屉。
 */
fun Modifier.claimHorizontalDrag(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var claimed = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            if (!claimed) {
                val dx = abs(change.position.x - down.position.x)
                val dy = abs(change.position.y - down.position.y)
                if (dx > viewConfiguration.touchSlop || dy > viewConfiguration.touchSlop) {
                    if (dy > dx) return@awaitEachGesture
                    claimed = true
                }
            }
            if (claimed) {
                change.consume()
            }
        }
    }
}

private suspend fun AwaitPointerEventScope.trackHorizontal(
    down: PointerInputChange,
    canDragLeft: Boolean,
    onDrag: (Float) -> Unit,
): Pair<Boolean, Float> {
    if (down.isConsumed && !canDragLeft) return false to 0f
    val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
    var last = down.position.x
    var dragged = false
    var velocity = 0f
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id } ?: break
        val dx = change.position.x - last
        last = change.position.x
        if (!dragged) {
            // 子横向滚动控件已在 Main 阶段消费了本轮手势，抽屉立即退出手势竞争。
            if (change.isConsumed) return false to 0f
            val travelX = change.position.x - down.position.x
            val travelY = change.position.y - down.position.y
            if (abs(travelX) > viewConfiguration.touchSlop || abs(travelY) > viewConfiguration.touchSlop) {
                if (abs(travelY) > abs(travelX)) return false to 0f
                if (travelX < 0f && !canDragLeft) return false to 0f
                dragged = true
            }
        }
        if (dragged) {
            tracker.addPosition(change.uptimeMillis, change.position)
            if (dx != 0f) {
                onDrag(change.position.x - down.position.x)
                change.consume()
            }
        }
        if (!change.pressed) {
            velocity = tracker.calculateVelocity().x
            break
        }
    }
    return dragged to velocity
}

/**
 * C5 · 会话记录抽屉：#0F0F14 面板叠左上角紫光微晕、24sp 标题 + 搜索钮、
 * 全宽青柠「新会话」钮、按天分组的玩法色块行与均分读数、底栏设置与连续天数芯片。
 */
@Composable
fun SessionDrawer(
    sessions: List<SessionRecord>,
    viewingId: String?,
    open: Boolean,
    onNewSession: () -> Unit,
    onPick: (String) -> Unit,
    onSettings: () -> Unit,
    onDelete: (String) -> Unit = {},
    onRename: (String, String) -> Unit = { _, _ -> },
    onDeleteMany: (List<String>) -> Unit = {},
    overlay: OverlayController? = null,
    streakDays: Int = 0,
    onOpenProfile: (() -> Unit)? = null,
) {
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var activeRecord by remember { mutableStateOf<SessionRecord?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    val focus = remember { FocusRequester() }

    BackHandler(enabled = selecting) {
        selecting = false
        selected = emptySet()
    }

    LaunchedEffect(open) {
        if (!open) {
            searching = false
            query = ""
            activeRecord = null
            selecting = false
            selected = emptySet()
        }
    }
    LaunchedEffect(searching) { if (searching) focus.requestFocus() }

    val model = remember(sessions, viewingId, query) { sessionDrawerModel(sessions, viewingId, query) }
    val panelShape = RoundedCornerShape(topEnd = 32.dp, bottomEnd = 32.dp)

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .clip(panelShape)
            .background(Palette.bg)
            .border(1.dp, Palette.strokeSubtle, panelShape)
            .drawBehind {
                val glowRadius = 240.dp.toPx()
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Palette.violet.copy(alpha = 0.30f),
                            Palette.violet.copy(alpha = 0.10f),
                            Color.Transparent,
                        ),
                        center = Offset(0f, 0f),
                        radius = glowRadius,
                    ),
                    radius = glowRadius,
                    center = Offset(0f, 0f),
                )
            }
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
            .padding(horizontal = Spacing.drawer, vertical = 12.dp),
    ) {
        if (selecting) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SessionDrawerSpec.HeaderHeight),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "选择会话",
                    style = Type.nightHeading.copy(fontSize = 22.sp),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "取消",
                    style = Type.uiStrong.copy(color = Palette.text2),
                    modifier = Modifier
                        .clip(RoundedCornerShape(Radius.chip))
                        .clickable {
                            selecting = false
                            selected = emptySet()
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
            }
        } else if (searching) {
            SearchField(
                query = query,
                focus = focus,
                onQueryChange = { query = it },
                onClose = {
                    searching = false
                    query = ""
                },
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SessionDrawerSpec.HeaderHeight),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "会话",
                    style = Type.nightHeading.copy(fontSize = 24.sp, lineHeight = 30.sp),
                    modifier = Modifier.weight(1f),
                )
                NightIconButton(
                    icon = FluentIcons.Search,
                    contentDescription = "搜索会话",
                    kind = NightIconButtonKind.Surface,
                    size = 40.dp,
                    iconSize = 20.dp,
                    onClick = { searching = true },
                )
            }
        }

        if (!selecting) {
            Spacer(Modifier.height(SessionDrawerSpec.HeaderGap))
            NightButton(
                label = "新会话",
                onClick = onNewSession,
                kind = NightButtonKind.Primary,
                size = NightButtonSize.M,
                icon = FluentIcons.Add,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(SessionDrawerSpec.ListGap))

        if (model.groups.isEmpty()) {
            Text(
                text = if (query.isBlank()) "还没有会话" else "没有匹配的会话",
                style = Type.nightLabel.copy(color = Palette.text4),
                modifier = Modifier.padding(start = 4.dp, top = 12.dp),
            )
            Spacer(Modifier.weight(1f))
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                model.groups.forEach { group ->
                    item(key = "group-${group.label}", contentType = "group") { GroupLabel(group) }
                    items(
                        items = group.sessions,
                        key = { it.id },
                        contentType = { "session" },
                    ) { record ->
                        SessionRow(
                            record = record,
                            current = model.isCurrent(record),
                            selecting = selecting,
                            checked = record.id in selected,
                            menu = if (activeRecord?.id == record.id) {
                                SessionMenuActions(
                                    onRename = {
                                        activeRecord = null
                                        overlay?.show(
                                            VocaModal.TextEditor(
                                                title = "重命名会话",
                                                initialText = record.name,
                                                placeholder = "输入会话名称",
                                                singleLine = true,
                                                confirmLabel = "保存",
                                                onConfirm = { newName -> onRename(record.id, newName.trim()) },
                                            ),
                                        )
                                    },
                                    onBatchSelect = {
                                        activeRecord = null
                                        selecting = true
                                        selected = setOf(record.id)
                                    },
                                    onDelete = {
                                        activeRecord = null
                                        onDelete(record.id)
                                    },
                                    onDismiss = { activeRecord = null },
                                )
                            } else {
                                null
                            },
                            onClick = {
                                if (selecting) {
                                    selected = if (record.id in selected) selected - record.id else selected + record.id
                                } else {
                                    onPick(record.id)
                                }
                            },
                            onLongClick = { if (!selecting) activeRecord = record },
                        )
                    }
                }
            }
        }

        if (selecting) {
            DrawerBatchBar(
                allSelected = model.groups.sumOf { it.sessions.size } > 0 &&
                    selected.size == model.groups.sumOf { it.sessions.size },
                count = selected.size,
                onSelectAll = {
                    val everything = model.groups.flatMap { group -> group.sessions.map { it.id } }.toSet()
                    selected = if (selected.size == everything.size) emptySet() else everything
                },
                onDelete = {
                    val ids = selected.toList()
                    selecting = false
                    selected = emptySet()
                    onDeleteMany(ids)
                },
            )
        } else {
            DrawerDock(
                streakDays = streakDays,
                onSettings = onSettings,
                onOpenProfile = onOpenProfile,
            )
        }
    }
}

/** 抽屉里读完一份值：三段分组，正在看的那条标出来；检索先把名字过一遍再分组。 */
internal data class SessionDrawerModel(
    val groups: List<SessionGroup>,
    val currentId: String?,
) {
    fun isCurrent(record: SessionRecord): Boolean = record.id == currentId
}

internal fun sessionDrawerModel(
    sessions: List<SessionRecord>,
    viewingId: String?,
    query: String = "",
    now: Long = System.currentTimeMillis(),
): SessionDrawerModel {
    val keyword = query.trim()
    val matched = if (keyword.isEmpty()) {
        sessions
    } else {
        sessions.filter { it.name.contains(keyword, ignoreCase = true) }
    }
    return SessionDrawerModel(matched.groupedByDay(now), viewingId)
}

@Composable
private fun SearchField(
    query: String,
    focus: FocusRequester,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(SessionDrawerSpec.HeaderHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VocaTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = "搜索会话",
            singleLine = true,
            textStyle = Type.uiInk.copy(fontSize = 14.sp),
            focusRequester = focus,
            modifier = Modifier.weight(1f),
        )
        NightIconButton(
            icon = FluentIcons.Dismiss,
            contentDescription = "收起搜索",
            kind = NightIconButtonKind.Surface,
            size = 36.dp,
            iconSize = 18.dp,
            onClick = onClose,
        )
    }
}

@Composable
private fun GroupLabel(group: SessionGroup) {
    Text(
        text = group.label,
        style = Type.nightLabel.copy(fontSize = 12.sp, color = Palette.text4),
        modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 4.dp),
    )
}

@Composable
private fun SessionRow(
    record: SessionRecord,
    current: Boolean,
    selecting: Boolean,
    checked: Boolean,
    menu: SessionMenuActions?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val inset = FloatingShadowInset
    val gap = with(LocalDensity.current) { (4.dp - inset).roundToPx() }
    val (modeIcon, modeColor) = practiceModeVisual(record.mode)
    val avgScore = remember(record.pronunciationAvg, record.grammarAvg) {
        val p = record.pronunciationAvg
        val g = record.grammarAvg
        when {
            p != null && g != null -> ((p + g) / 2.0).roundToInt()
            p != null -> p
            g != null -> g
            else -> null
        }
    }
    val modeTag = record.mode.takeUnless { it == PracticeMode.Free }?.label

    Box {
        Pressable(
            modifier = Modifier
                .fillMaxWidth()
                .height(SessionDrawerSpec.NightRowHeight),
            shape = RoundedCornerShape(Radius.drawerRow),
            resting = if (current && !selecting) Palette.s2 else Color.Transparent,
            border = if (current && !selecting) BorderStroke(1.dp, Palette.lime.copy(alpha = 0.30f)) else null,
            onClick = onClick,
            onLongClick = onLongClick,
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selecting) {
                    NightCheck(checked = checked, onToggle = onClick)
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(modeColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = modeIcon,
                        contentDescription = null,
                        tint = modeColor,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = record.name.ifBlank { UntitledSession },
                        style = Type.sessionTitle.copy(
                            fontWeight = if (current) FontWeight.Medium else FontWeight.Normal,
                            color = Palette.text1,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (modeTag != null) {
                        Text(
                            text = modeTag,
                            style = Type.nightBody.copy(
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = Palette.text3,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (avgScore != null) {
                    Text(
                        text = avgScore.toString(),
                        style = Type.monoScore.copy(
                            color = nightScoreColor(avgScore),
                        ),
                        maxLines = 1,
                    )
                }
            }
        }

        if (menu != null) {
            Popup(
                popupPositionProvider = remember(gap) { VocaAnchorPositionProvider(gapPx = gap) },
                onDismissRequest = menu.onDismiss,
                properties = PopupProperties(focusable = true),
            ) {
                val reducedMotion = rememberPrefersReducedMotion()
                val reveal = remember { Animatable(if (reducedMotion) 1f else 0f) }
                LaunchedEffect(Unit) {
                    if (!reducedMotion) {
                        reveal.animateTo(1f, animationSpec = VocaMotion.popupProgressSpec)
                    }
                }
                Box(
                    Modifier
                        .padding(inset)
                        .graphicsLayer {
                            val p = reveal.value.coerceIn(0f, 1f)
                            val s = VocaMotion.PopupStartScale + (1f - VocaMotion.PopupStartScale) * p
                            scaleX = s
                            scaleY = s
                            alpha = p
                            transformOrigin = TransformOrigin(0.5f, 0f)
                        },
                ) {
                    FloatingPanel(
                        shape = RoundedCornerShape(Radius.card),
                        modifier = Modifier.width(SessionDrawerSpec.MenuWidth),
                    ) {
                        SessionMenu(menu)
                    }
                }
            }
        }
    }
}

/** 会话行菜单：夜光深浮层，三行图标配文字，删除前隔一条细线。 */
@Composable
private fun SessionMenu(menu: SessionMenuActions) {
    Column(
        modifier = Modifier.padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        SessionMenuRow("重命名", FluentIcons.Edit, Palette.text2, MenuLabel, menu.onRename)
        SessionMenuRow("批量选择", FluentIcons.Check, Palette.text2, MenuLabel, menu.onBatchSelect)
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .width(SessionDrawerSpec.MenuRuleWidth)
                .height(1.dp)
                .background(Palette.strokeSoft),
        )
        SessionMenuRow("删除", FluentIcons.Delete, Palette.danger, MenuLabelDanger, menu.onDelete)
    }
}

@Composable
private fun SessionMenuRow(
    label: String,
    glyph: ImageVector,
    iconTint: Color,
    style: TextStyle,
    onClick: () -> Unit,
) {
    Pressable(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.chip),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(SessionDrawerSpec.MenuRowHeight)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = glyph,
                contentDescription = null,
                modifier = Modifier.size(SessionDrawerSpec.MenuGlyph),
                tint = iconTint,
            )
            Spacer(Modifier.width(12.dp))
            Text(text = label, style = style)
        }
    }
}

/** 选择态的底栏：左边全选，右边删除按钮只在选中条数大于 0 时可点。 */
@Composable
private fun DrawerBatchBar(
    allSelected: Boolean,
    count: Int,
    onSelectAll: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(Radius.chip))
                .clickable(onClick = onSelectAll)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NightCheck(checked = allSelected, onToggle = onSelectAll)
            Text("全选", style = Type.uiStrong.copy(color = Palette.text1))
        }
        Spacer(Modifier.weight(1f))
        NightButton(
            label = "删除 $count 项",
            onClick = onDelete,
            kind = NightButtonKind.Danger,
            size = NightButtonSize.M,
            enabled = count > 0,
        )
    }
}

@Composable
private fun DrawerDock(
    streakDays: Int,
    onSettings: () -> Unit,
    onOpenProfile: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = SessionDrawerSpec.DockPadding, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NightStatChip(
            label = "$streakDays 天",
            icon = FluentIcons.Fire,
            iconTint = Palette.amber,
            onClick = onOpenProfile,
        )
        NightIconButton(
            icon = FluentIcons.Settings,
            contentDescription = "设置",
            kind = NightIconButtonKind.Surface,
            size = 40.dp,
            iconSize = 20.dp,
            onClick = onSettings,
        )
    }
}

/**
 * C6 · 新会话玩法面板：暗幕 + 32dp 圆角底部面板，提供六种口语训练模式选择。
 * 选中「语块特训」展开生词库语块多选胶囊（空库时补齐四条高频默认语块）；
 * 选中「台词半句」展开台词粘贴框；底部主按钮按玩法自动切换青柠（自由对练）或薰衣草（专项训练）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewSessionModeSheet(
    vocab: List<VocabCard>,
    onDismiss: () -> Unit,
    onStart: (PracticeMode, List<VocabCard>, String) -> Unit,
    initialMode: PracticeMode = PracticeMode.Free,
) {
    var selectedMode by remember(initialMode) { mutableStateOf(initialMode) }
    val candidateChunks = remember(vocab) {
        if (vocab.isNotEmpty()) {
            vocab.sortedWith(compareBy({ it.mastery.code }, { it.repeats })).take(8)
        } else {
            DefaultDrillChunks
        }
    }
    var selectedChunkIds by remember(candidateChunks) {
        mutableStateOf(candidateChunks.take(3).map { it.id }.toSet())
    }
    var scriptText by remember { mutableStateOf("") }

    BackHandler(onBack = onDismiss)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        color = Palette.s1,
        shape = RoundedCornerShape(topStart = Radius.sheet, topEnd = Radius.sheet),
    ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
            ) {
                NightSheetHeader(
                    title = "新会话",
                    onClose = onDismiss,
                )
                Spacer(Modifier.height(10.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val dueCount = remember(vocab) { vocab.count { it.repeats > 0 } }
                    PracticeMode.entries.forEach { mode ->
                        val active = mode == selectedMode
                        val (icon, accent) = practiceModeVisual(mode)
                        val meta = if (mode == PracticeMode.BlindRecall && dueCount > 0) {
                            "$dueCount 条"
                        } else {
                            mode.meta
                        }
                        ModeOptionRow(
                            name = mode.label,
                            meta = meta,
                            icon = icon,
                            accent = accent,
                            selected = active,
                            onClick = { selectedMode = mode },
                        )

                        if (active && mode == PracticeMode.ChunkDrill) {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                candidateChunks.forEach { card ->
                                    val picked = card.id in selectedChunkIds
                                    NightPill(
                                        label = card.word,
                                        height = 30.dp,
                                        fill = if (picked) Palette.lavender.copy(alpha = 0.18f) else Palette.s3,
                                        contentColor = if (picked) Palette.lavender else Palette.text3,
                                        icon = if (picked) FluentIcons.Check else FluentIcons.Add,
                                        iconSize = 13.dp,
                                        textStyle = Type.nightLabel.copy(
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        onClick = {
                                            selectedChunkIds = if (picked) {
                                                selectedChunkIds - card.id
                                            } else {
                                                selectedChunkIds + card.id
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        if (active && mode == PracticeMode.ScriptPause) {
                            NightField(
                                value = scriptText,
                                onValueChange = { scriptText = it },
                                placeholder = "贴入英文台词或播客片段…",
                                singleLine = false,
                                modifier = Modifier
                                    .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 6.dp)
                                    .heightIn(min = 76.dp),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                val ctaLabel = when (selectedMode) {
                    PracticeMode.Free -> "开始"
                    PracticeMode.ChunkDrill -> "开始 · 15 分钟"
                    PracticeMode.Diagnostic -> "开始 · 5 分钟"
                    PracticeMode.BlindRecall -> "开始盲测"
                    PracticeMode.Ielts -> "开始 · Part 1–3"
                    PracticeMode.ScriptPause -> "开始"
                }
                val ctaKind = if (selectedMode == PracticeMode.Free) {
                    NightButtonKind.Primary
                } else {
                    NightButtonKind.Coach
                }
                NightButton(
                    label = ctaLabel,
                    onClick = {
                        val chosenChunks = if (selectedMode == PracticeMode.ChunkDrill) {
                            candidateChunks.filter { it.id in selectedChunkIds }
                        } else {
                            emptyList()
                        }
                        onStart(selectedMode, chosenChunks, scriptText.trim())
                    },
                    kind = ctaKind,
                    size = NightButtonSize.L,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                )
            }
        }
}

@Composable
private fun ModeOptionRow(
    name: String,
    meta: String,
    icon: ImageVector,
    accent: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) Palette.s2 else Color.Transparent)
            .then(
                if (selected) Modifier.border(1.dp, accent.copy(alpha = 0.5f), shape)
                else Modifier,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = name,
            style = Type.uiStrong.copy(fontSize = 16.sp, color = Palette.text1),
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = meta,
            style = Type.nightLabel.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Palette.text3,
            ),
            maxLines = 1,
        )
    }
}
