package com.voca.speaker.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.exp

/**
 * 全应用物理动效参数与转换公式，严格对齐 `gesture-guide` 弹簧物理体系：
 *   ω = 2π / durationSec
 *   k = ω²
 *   ζ = max(1e-4, 1 - bounce)
 *
 * 所有交互式位移动画统一使用基于状态的弹簧，保证中途打断时继承瞬时速度且位置、速度连续；
 * 高频导航、抽屉、面板与菜单均采用临界阻尼（bounce = 0 -> ζ = 1.0），无多余回弹与视觉疲劳，
 * 仅低频庆祝时刻允许温和欠阻尼回弹。
 */
object VocaMotion {
    /** 水平层级路由入栈/出栈与引导步进：利落、临界阻尼（k ≈ 341.5, ζ = 1.0）。 */
    const val NavDurationSec = 0.34f

    /** 侧边抽屉松手收尾：与 fling 初速度衔接、临界阻尼（k ≈ 385.5, ζ = 1.0）。 */
    const val DrawerDurationSec = 0.32f

    /** 纵向全屏任务页与底部面板：略沉稳、临界阻尼（k ≈ 273.4, ζ = 1.0）。 */
    const val ModalDurationSec = 0.38f

    /** 居中确认/文档/反馈弹窗：紧凑利落、临界阻尼（k ≈ 503.6, ζ = 1.0）。 */
    const val DialogDurationSec = 0.28f

    /** 锚点菜单、下拉选择与行内提示展开：高频操作近似瞬时、临界阻尼（k ≈ 815.7, ζ = 1.0）。 */
    const val PopupDurationSec = 0.22f

    /** 顶部轻提示与底部阶段状态胶囊：快速收敛、可连续替换、临界阻尼（k ≈ 584.0, ζ = 1.0）。 */
    const val ToastDurationSec = 0.26f

    /** 低频庆祝时刻（支付成功、跟读提分）：温和弹性（k ≈ 195.0, ζ = 0.78）。 */
    const val CelebrationDurationSec = 0.45f
    const val CelebrationBounce = 0.22f

    /** 归一化进度 [0, 1] 的静止吸附阈值（1080px 屏约 0.54px，对应 gesture-guide minimumVisibleChange）。 */
    const val ProgressThreshold = 0.0005f

    /** 水平推入时底层父页的向左视差比例，保持空间连续而不反向飞走。 */
    const val HorizontalParallaxRatio = 0.28f

    /** 水平推入时底层父页的压暗上限，在深色界面上清晰区分两层页面边界。 */
    const val HorizontalScrimAlpha = 0.32f

    /** 纵向全屏任务覆盖时底层页面的轻微景深收缩与压暗。 */
    const val ModalBackdropScale = 0.96f
    const val ModalScrimAlpha = 0.42f

    /** 底部半屏面板（复盘、新会话玩法）的独立暗幕透明度上限。 */
    const val SheetScrimAlpha = 0.52f

    /** 居中弹窗入场起始缩放与微抬位移。 */
    const val DialogStartScale = 0.94f
    val DialogStartLift: Dp = 14.dp

    /** 锚点菜单/下拉列表展开起始缩放。 */
    const val PopupStartScale = 0.94f

    /** 由目标响应时长反推弹簧刚度 k = (2π / durationSec)²。 */
    fun stiffnessForDuration(durationSec: Float): Float {
        require(durationSec > 0f) { "durationSec must be positive" }
        val omega = (2.0 * PI / durationSec.toDouble()).toFloat()
        return omega * omega
    }

    /** 由弹性系数反推阻尼比 ζ = max(1e-4, 1 - bounce)。 */
    fun dampingRatioForBounce(bounce: Float): Float = (1f - bounce).coerceAtLeast(1e-4f)

    /** 临界阻尼零初速精确解析解（同 gesture-guide settleCrit）：1 - e^(-ωt)·(1 + ωt)。 */
    fun settleCrit(elapsedSec: Float, durationSec: Float): Float {
        if (elapsedSec <= 0f) return 0f
        val omega = (2.0 * PI / durationSec.toDouble()).toFloat()
        val u = omega * elapsedSec
        return (1.0 - exp(-u.toDouble()) * (1.0 + u.toDouble())).toFloat().coerceIn(0f, 1f)
    }

    fun floatSpring(
        durationSec: Float,
        bounce: Float = 0f,
        visibilityThreshold: Float = ProgressThreshold,
    ): SpringSpec<Float> = spring(
        dampingRatio = dampingRatioForBounce(bounce),
        stiffness = stiffnessForDuration(durationSec),
        visibilityThreshold = visibilityThreshold,
    )

    fun intOffsetSpring(
        durationSec: Float,
        bounce: Float = 0f,
    ): SpringSpec<IntOffset> = spring(
        dampingRatio = dampingRatioForBounce(bounce),
        stiffness = stiffnessForDuration(durationSec),
        visibilityThreshold = IntOffset(1, 1),
    )

    fun intSizeSpring(
        durationSec: Float,
        bounce: Float = 0f,
    ): SpringSpec<IntSize> = spring(
        dampingRatio = dampingRatioForBounce(bounce),
        stiffness = stiffnessForDuration(durationSec),
        visibilityThreshold = IntSize(1, 1),
    )

    fun dpSpring(
        durationSec: Float,
        bounce: Float = 0f,
    ): SpringSpec<Dp> = spring(
        dampingRatio = dampingRatioForBounce(bounce),
        stiffness = stiffnessForDuration(durationSec),
        visibilityThreshold = 0.5.dp,
    )

    val navProgressSpec: SpringSpec<Float> = floatSpring(NavDurationSec)
    val navOffsetSpec: SpringSpec<IntOffset> = intOffsetSpring(NavDurationSec)
    val drawerProgressSpec: SpringSpec<Float> = floatSpring(DrawerDurationSec)
    val modalProgressSpec: SpringSpec<Float> = floatSpring(ModalDurationSec)
    val dialogProgressSpec: SpringSpec<Float> = floatSpring(DialogDurationSec)
    val popupProgressSpec: SpringSpec<Float> = floatSpring(PopupDurationSec)
    val popupSizeSpec: SpringSpec<IntSize> = intSizeSpring(PopupDurationSec)
    val toastProgressSpec: SpringSpec<Float> = floatSpring(ToastDurationSec)
    val toastOffsetSpec: SpringSpec<IntOffset> = intOffsetSpring(ToastDurationSec)
    val celebrationScaleSpec: SpringSpec<Float> = floatSpring(
        durationSec = CelebrationDurationSec,
        bounce = CelebrationBounce,
        visibilityThreshold = 0.001f,
    )
}

/** 遵循系统「移除动画」无障碍设置：系统动画缩放为 0 时直接吸附到终态。 */
@Composable
fun rememberPrefersReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) { isReducedMotionEnabled(context) }
}

internal fun isReducedMotionEnabled(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) == 0f
}.getOrDefault(false)
