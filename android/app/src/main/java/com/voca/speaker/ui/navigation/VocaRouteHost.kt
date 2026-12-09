package com.voca.speaker.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.voca.speaker.ui.theme.Palette
import com.voca.speaker.ui.theme.VocaMotion
import com.voca.speaker.ui.theme.rememberPrefersReducedMotion
import kotlin.math.max

/**
 * 路由的空间呈现方式，与顶栏返回/关闭语义一一对应：
 * - [Horizontal]：带「←」返回键的层级子页，右侧滑入、右侧滑出，下层父页向左 28% 视差避让并轻压暗；
 * - [Vertical]：带「×」关闭键或独立任务/庆祝态的全屏模态层，底部升起、向下收起，下层保持水平居中轻缩退。
 */
enum class RoutePresentation {
    Horizontal,
    Vertical,
}

fun VocaRoute.presentation(): RoutePresentation = when (this) {
    VocaRoute.Chat,
    VocaRoute.Profile,
    VocaRoute.Settings,
    VocaRoute.Topup,
    VocaRoute.Vocab,
    is VocaRoute.VocabDetail,
    is VocaRoute.ProviderDetail,
    is VocaRoute.TextEditor,
    -> RoutePresentation.Horizontal

    VocaRoute.BlindTest,
    VocaRoute.Onboarding,
    is VocaRoute.TopupSuccess,
    -> RoutePresentation.Vertical
}

@Immutable
internal data class RouteRenderEntry(
    val route: VocaRoute,
    val presentation: RoutePresentation = route.presentation(),
    val exiting: Boolean = false,
)

/**
 * 将路由后退栈（不含根对话页）与当前正在渲染的层列表做无闪烁对账：
 * - 新入栈路由追加在顶部；
 * - 仍在栈内的父页保持原位与状态不销毁；
 * - 单级弹出或跨级回退（如 popToRoot）时，直接移除被完全遮挡的中间层，
 *   仅保留原栈顶可见页进入 exiting 态播完单次退场，避免中间页连环闪烁；
 * - 退场途中再次压入同一路由时原地复用并翻转 exiting，由弹簧继承速度无折角掉头。
 */
internal fun reconcileRouteEntries(
    current: List<RouteRenderEntry>,
    targetOverlayRoutes: List<VocaRoute>,
): List<RouteRenderEntry> {
    val targetKeys = targetOverlayRoutes.map { it.key }.toSet()
    val previousActive = current.filterNot { it.exiting }
    val previousVisibleTop = previousActive.lastOrNull()
    val stillExiting = current.filter { it.exiting && it.route.key !in targetKeys }

    val result = mutableListOf<RouteRenderEntry>()
    for (route in targetOverlayRoutes) {
        result += RouteRenderEntry(
            route = route,
            presentation = route.presentation(),
            exiting = false,
        )
    }

    // 保留仍在收尾中的旧退场层（若已被新栈覆盖则无需继续露面）。
    for (entry in stillExiting) {
        if (result.none { it.route.key == entry.route.key }) {
            result += entry
        }
    }

    // 原先最顶层可见页若离开了目标栈，保留在顶部播完退场，不暴露被遮住的中间历史层。
    if (previousVisibleTop != null &&
        previousVisibleTop.route.key !in targetKeys &&
        result.none { it.route.key == previousVisibleTop.route.key }
    ) {
        result += previousVisibleTop.copy(exiting = true)
    }

    return result
}

/** 计算某个覆盖层在当前进度下对直接下层页面施加的几何与压暗影响。 */
@Immutable
internal data class BackdropInfluence(
    val horizontalProgress: Float = 0f,
    val verticalProgress: Float = 0f,
)

internal fun computeBackdropInfluence(
    coveringEntries: List<RouteRenderEntry>,
    progressOf: (String) -> Float,
): BackdropInfluence {
    var horizontal = 0f
    var vertical = 0f
    for (entry in coveringEntries) {
        val p = progressOf(entry.route.key).coerceIn(0f, 1f)
        when (entry.presentation) {
            RoutePresentation.Horizontal -> horizontal = max(horizontal, p)
            RoutePresentation.Vertical -> vertical = max(vertical, p)
        }
    }
    return BackdropInfluence(
        horizontalProgress = horizontal,
        verticalProgress = vertical,
    )
}

/**
 * 栈式路由宿主：
 * 根页面（Chat）始终挂载在底层保留全部对话与滚动状态；
 * 栈内各层按顺序叠放，每个覆盖层持有独立临界阻尼弹簧 [Animatable]，
 * 逐帧仅在 graphicsLayer 渲染阶段读写位移、缩放与压暗，不触发子页面重组。
 */
@Composable
fun VocaRouteHost(
    backStack: List<VocaRoute>,
    rootContent: @Composable () -> Unit,
    overlayContent: @Composable (VocaRoute) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reducedMotion = rememberPrefersReducedMotion()
    val stateHolder = rememberSaveableStateHolder()
    val targetOverlayRoutes = remember(backStack) {
        if (backStack.size > 1) backStack.subList(1, backStack.size) else emptyList()
    }

    var rendered by remember {
        mutableStateOf(
            targetOverlayRoutes.map { RouteRenderEntry(route = it) },
        )
    }
    val animatables = remember {
        mutableStateMapOf<String, Animatable<Float, AnimationVector1D>>().apply {
            // 初始恢复就在栈内的页面直接静止在终态，不重播入场动画。
            targetOverlayRoutes.forEach { put(it.key, Animatable(1f)) }
        }
    }
    var lastTarget by remember { mutableStateOf(targetOverlayRoutes) }

    if (targetOverlayRoutes != lastTarget) {
        lastTarget = targetOverlayRoutes
        rendered = reconcileRouteEntries(rendered, targetOverlayRoutes)
        for (entry in rendered) {
            if (entry.route.key !in animatables) {
                animatables[entry.route.key] = Animatable(if (reducedMotion) 1f else 0f)
            }
        }
    }

    // 驱动每一层的入栈/退场弹簧，并支持中途打断自动继承速度。
    for (entry in rendered) {
        val key = entry.route.key
        val anim = animatables[key] ?: continue
        val target = if (entry.exiting) 0f else 1f
        val spec = when (entry.presentation) {
            RoutePresentation.Horizontal -> VocaMotion.navProgressSpec
            RoutePresentation.Vertical -> VocaMotion.modalProgressSpec
        }
        LaunchedEffect(key, entry.exiting, reducedMotion) {
            if (reducedMotion) {
                anim.snapTo(target)
            } else if (anim.value != target || anim.isRunning) {
                anim.animateTo(targetValue = target, animationSpec = spec)
            }
            if (entry.exiting && rendered.any { it.route.key == key && it.exiting } && anim.value <= 0.001f) {
                rendered = rendered.filterNot { it.route.key == key && it.exiting }
                if (rendered.none { it.route.key == key }) {
                    animatables.remove(key)
                    stateHolder.removeState(key)
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 第 0 层：根页面（对话舞台与侧边抽屉），始终常驻，仅受直接覆盖在它上面的层影响。
        val rootCovering = remember(rendered) {
            if (rendered.isEmpty()) {
                emptyList()
            } else {
                val firstActive = rendered.indexOfFirst { !it.exiting }
                if (firstActive >= 0) rendered.subList(0, firstActive + 1) else rendered
            }
        }
        val rootFullyCovered by remember(rootCovering) {
            derivedStateOf {
                rootCovering.any { !it.exiting && (animatables[it.route.key]?.value ?: 0f) >= 0.999f }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (rootFullyCovered) Modifier.clearAndSetSemantics {} else Modifier)
                .routeBackdropMotion(rootCovering) { animatables[it]?.value ?: 0f },
        ) {
            rootContent()
        }

        // 第 1..N 层：栈内活跃页与正在退场的顶层页。
        rendered.forEachIndexed { index, entry ->
            val routeKey = entry.route.key
            val anim = animatables[routeKey] ?: return@forEachIndexed
            val above = remember(rendered, index) {
                if (index + 1 >= rendered.size) {
                    emptyList()
                } else {
                    val rest = rendered.subList(index + 1, rendered.size)
                    val firstActive = rest.indexOfFirst { !it.exiting }
                    if (firstActive >= 0) rest.subList(0, firstActive + 1) else rest
                }
            }
            val fullyCovered by remember(above) {
                derivedStateOf {
                    above.any { !it.exiting && (animatables[it.route.key]?.value ?: 0f) >= 0.999f }
                }
            }
            key(routeKey) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (entry.exiting || fullyCovered) Modifier.clearAndSetSemantics {} else Modifier)
                        .routeForegroundMotion(
                            presentation = entry.presentation,
                            progressProvider = { anim.value },
                        )
                        .routeBackdropMotion(above) { animatables[it]?.value ?: 0f }
                        .consumeAllPointerEvents(blockChildren = entry.exiting),
                ) {
                    stateHolder.SaveableStateProvider(routeKey) {
                        overlayContent(entry.route)
                    }
                }
            }
        }
    }
}

/**
 * 底部半屏面板容器：将整屏暗幕与底部卡片彻底解耦，暗幕原地渐显、仅卡片随临界阻尼弹簧垂直滑入滑出，
 * 并在退场期间保留上一帧有效数据载荷，彻底消除暗幕整屏上滑与关闭瞬间的空屏闪烁。
 */
@Composable
fun <T> VocaBottomSheetOverlay(
    value: T?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    scrimAlpha: Float = VocaMotion.SheetScrimAlpha,
    sheetContent: @Composable BoxScope.(T) -> Unit,
) {
    val reducedMotion = rememberPrefersReducedMotion()
    var carried by remember { mutableStateOf<T?>(value) }
    SideEffect {
        if (value != null) carried = value
    }
    val visible = value != null
    val progress = remember { Animatable(if (visible && reducedMotion) 1f else 0f) }

    LaunchedEffect(visible, reducedMotion) {
        val target = if (visible) 1f else 0f
        if (reducedMotion) {
            progress.snapTo(target)
        } else if (progress.value != target || progress.isRunning) {
            progress.animateTo(targetValue = target, animationSpec = VocaMotion.modalProgressSpec)
        }
        if (!visible && progress.value <= 0.001f) {
            carried = null
        }
    }

    val active = value ?: carried
    val mounted = visible || progress.value > 0.001f || progress.isRunning
    if (!mounted || active == null) return

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        // 独立暗幕层：原地跟随进度淡入淡出，绝不随面板上下位移。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = progress.value.coerceIn(0f, 1f) * scrimAlpha }
                .background(Color.Black)
                .then(
                    if (visible) {
                        Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss,
                        )
                    } else {
                        Modifier
                    },
                ),
        )

        // 面板内容层：仅卡片自身随临界阻尼弹簧贴底升降。
        Box(
            modifier = Modifier
                .graphicsLayer {
                    val p = progress.value.coerceIn(0f, 1f)
                    translationY = (1f - p) * size.height
                }
                .consumeAllPointerEvents(blockChildren = !visible),
            contentAlignment = Alignment.BottomCenter,
        ) {
            sheetContent(active)
        }
    }
}

/**
 * 独立全屏模态覆盖层（如全屏跟读、首装引导）：
 * 保留退场载荷直至纵向弹簧归零，支持初始已在位（首装冷启动零闪入）与中途打断。
 */
@Composable
fun <T> VocaModalOverlay(
    value: T?,
    startSettled: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.(T) -> Unit,
) {
    val reducedMotion = rememberPrefersReducedMotion()
    var carried by remember { mutableStateOf<T?>(value) }
    SideEffect {
        if (value != null) carried = value
    }
    val visible = value != null
    val progress = remember {
        Animatable(if (visible && (startSettled || reducedMotion)) 1f else 0f)
    }

    LaunchedEffect(visible, reducedMotion) {
        val target = if (visible) 1f else 0f
        if (reducedMotion) {
            progress.snapTo(target)
        } else if (progress.value != target || progress.isRunning) {
            progress.animateTo(targetValue = target, animationSpec = VocaMotion.modalProgressSpec)
        }
        if (!visible && progress.value <= 0.001f) {
            carried = null
        }
    }

    val active = value ?: carried
    val mounted = visible || progress.value > 0.001f || progress.isRunning
    if (!mounted || active == null) return

    Box(
        modifier = modifier
            .fillMaxSize()
            .routeForegroundMotion(
                presentation = RoutePresentation.Vertical,
                progressProvider = { progress.value },
            )
            .consumeAllPointerEvents(blockChildren = !visible),
    ) {
        content(active)
    }
}

/**
 * 前景页入场/退场几何变换 + 深色页面左边缘柔影，全程仅在绘制与图层阶段运行。
 */
private fun Modifier.routeForegroundMotion(
    presentation: RoutePresentation,
    progressProvider: () -> Float,
): Modifier = this
    .graphicsLayer {
        val p = progressProvider().coerceIn(0f, 1f)
        when (presentation) {
            RoutePresentation.Horizontal -> {
                translationX = (1f - p) * size.width
            }

            RoutePresentation.Vertical -> {
                translationY = (1f - p) * size.height
            }
        }
    }
    .drawWithContent {
        drawContent()
        val p = progressProvider().coerceIn(0f, 1f)
        if (presentation == RoutePresentation.Horizontal && p > 0.002f && p < 0.998f) {
            val edgeAlpha = (1f - (p - 0.5f) * (p - 0.5f) * 4f).coerceIn(0f, 1f)
            val shadowWidth = 18.dp.toPx()
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color.Black.copy(alpha = 0.35f * edgeAlpha),
                    ),
                    startX = -shadowWidth,
                    endX = 0f,
                ),
                topLeft = Offset(-shadowWidth, 0f),
                size = Size(shadowWidth, size.height),
            )
            drawLine(
                color = Palette.text1.copy(alpha = 0.10f * edgeAlpha),
                start = Offset(0f, 0f),
                end = Offset(0f, size.height),
                strokeWidth = 1.dp.toPx(),
            )
        }
    }

/**
 * 底层父页视差与压暗：受水平覆盖层影响时向左平滑偏移 28% 并压暗；
 * 受纵向模态层影响时水平不动、轻微景深缩退至 0.96 并压暗。
 */
private fun Modifier.routeBackdropMotion(
    coveringEntries: List<RouteRenderEntry>,
    progressOf: (String) -> Float,
): Modifier {
    if (coveringEntries.isEmpty()) return this
    return this
        .graphicsLayer {
            val influence = computeBackdropInfluence(coveringEntries, progressOf)
            if (influence.horizontalProgress > 0f) {
                translationX = -influence.horizontalProgress * size.width * VocaMotion.HorizontalParallaxRatio
            }
            if (influence.verticalProgress > 0f) {
                val scale = 1f - influence.verticalProgress * (1f - VocaMotion.ModalBackdropScale)
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin.Center
            }
        }
        .drawWithContent {
            drawContent()
            val influence = computeBackdropInfluence(coveringEntries, progressOf)
            val scrim = max(
                influence.horizontalProgress * VocaMotion.HorizontalScrimAlpha,
                influence.verticalProgress * VocaMotion.ModalScrimAlpha,
            )
            if (scrim > 0.002f) {
                drawRect(color = Color.Black.copy(alpha = scrim))
            }
        }
}

/**
 * 阻断触摸穿透到底层兄弟页面：
 * - [blockChildren] 为 false（活跃页）：仅挂载命中测试边界（sharePointerInputWithSiblings=false），
 *   不消费任何事件，避免干扰子控件 clickable 与 verticalScroll 之间的手势协商；
 * - [blockChildren] 为 true（退场中）：在 Initial 阶段拦截所有触摸，防止退场中途误点旧页面按钮。
 */
private fun Modifier.consumeAllPointerEvents(blockChildren: Boolean): Modifier =
    pointerInput(blockChildren) {
        val pass = if (blockChildren) PointerEventPass.Initial else PointerEventPass.Final
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(pass)
                if (blockChildren) {
                    event.changes.forEach { it.consume() }
                }
            }
        }
    }
