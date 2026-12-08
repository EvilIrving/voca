package com.voca.speaker.ui.theme

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val NightColors = darkColorScheme(
    primary = Palette.lime,
    onPrimary = Palette.bg,
    primaryContainer = Palette.limeTint,
    onPrimaryContainer = Palette.lime,
    secondary = Palette.violet,
    onSecondary = Palette.text1,
    secondaryContainer = Palette.lavenderTint,
    onSecondaryContainer = Palette.lavender,
    tertiary = Palette.pink,
    onTertiary = Palette.bg,
    background = Palette.bg,
    onBackground = Palette.text1,
    surface = Palette.s1,
    onSurface = Palette.text1,
    surfaceVariant = Palette.s2,
    onSurfaceVariant = Palette.text2,
    outline = Palette.s3,
    outlineVariant = Palette.line,
    error = Palette.danger,
    onError = Palette.bg,
)

/**
 * 全仓唯一那只涟漪替身：什么都不画。按压反馈由组件层按夜光规范统一压暗处理。
 */
private object NoIndication : IndicationNodeFactory {

    private class Node : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() = drawContent()
    }

    override fun create(interactionSource: InteractionSource): DelegatableNode = Node()

    override fun hashCode(): Int = javaClass.hashCode()

    override fun equals(other: Any?): Boolean = other === this
}

@Composable
fun VocaTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        val window = (view.context as? android.app.Activity)?.window
        if (window != null) {
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }
    CompositionLocalProvider(LocalIndication provides NoIndication) {
        MaterialTheme(
            colorScheme = NightColors,
            typography = VocaTypography,
            content = content,
        )
    }
}
