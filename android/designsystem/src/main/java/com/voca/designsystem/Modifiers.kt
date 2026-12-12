package com.voca.designsystem

import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 统一绘制纯色或渐变填充，组件不写皮肤分支。
 */
fun Modifier.fill(fill: Fill, shape: Shape = RectangleShape): Modifier = when (fill) {
    is Fill.Solid -> background(fill.color, shape)
    is Fill.Gradient -> background(
        brush = Brush.linearGradient(listOf(fill.start, fill.end)),
        shape = shape,
    )
}

/**
 * 统一层次修饰符：夜光为柔和径向发光，后续浅色皮肤可切换为带色投影。
 */
fun Modifier.elevate(
    color: Color,
    alpha: Float = 0.42f,
    radius: Dp = 28.dp,
): Modifier = drawBehind {
    val glowRadius = maxOf(size.width, size.height) * 0.55f + radius.toPx()
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                color.copy(alpha = alpha),
                color.copy(alpha = alpha * 0.32f),
                Color.Transparent,
            ),
            center = center,
            radius = glowRadius,
        ),
        radius = glowRadius,
        center = center,
    )
}

/**
 * 按压色从角色色与皮肤按压反馈规则推导，令牌里不存 pressed 字面量。
 */
fun Color.pressed(feedback: PressFeedback, fallbackSurface: Color): Color {
    if (alpha == 0f) return fallbackSurface
    val factor = 1f - feedback.dim
    return copy(
        red = (red * factor).coerceIn(0f, 1f),
        green = (green * factor).coerceIn(0f, 1f),
        blue = (blue * factor).coerceIn(0f, 1f),
        alpha = if (alpha < 0.5f) (alpha + feedback.dim).coerceAtMost(1f) else alpha,
    )
}
