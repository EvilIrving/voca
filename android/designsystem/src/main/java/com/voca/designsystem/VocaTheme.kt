package com.voca.designsystem

import android.app.Activity
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

val LocalSkinTokens = staticCompositionLocalOf<SkinTokens> { SkinRegistry.default }
val LocalRoleType = staticCompositionLocalOf<RoleType> { roleTypeFor(SkinRegistry.default) }

object VocaTheme {
    val tokens: SkinTokens
        @Composable @ReadOnlyComposable get() = LocalSkinTokens.current

    val colors: RoleColors
        @Composable @ReadOnlyComposable get() = LocalSkinTokens.current.colors

    val shapes: RoleShapes
        @Composable @ReadOnlyComposable get() = LocalSkinTokens.current.shapes

    val space: RoleSpace
        @Composable @ReadOnlyComposable get() = LocalSkinTokens.current.space

    val size: RoleSize
        @Composable @ReadOnlyComposable get() = LocalSkinTokens.current.size

    val effects: RoleEffects
        @Composable @ReadOnlyComposable get() = LocalSkinTokens.current.effects

    val press: PressFeedback
        @Composable @ReadOnlyComposable get() = LocalSkinTokens.current.press

    val type: RoleType
        @Composable @ReadOnlyComposable get() = LocalRoleType.current
}

private class SilentIndication(private val feedback: PressFeedback) : IndicationNodeFactory {
    private class Node : androidx.compose.ui.Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() = drawContent()
    }

    override fun create(interactionSource: InteractionSource): DelegatableNode = Node()

    override fun hashCode(): Int = feedback.hashCode()

    override fun equals(other: Any?): Boolean =
        other is SilentIndication && other.feedback == feedback
}

private fun materialSchemeFor(skin: SkinTokens): ColorScheme {
    val c = skin.colors
    return if (skin.isLight) {
        lightColorScheme(
            primary = c.you,
            onPrimary = c.onYou,
            primaryContainer = c.youTint,
            onPrimaryContainer = c.you,
            secondary = c.coachAccent,
            onSecondary = c.onCoach,
            secondaryContainer = c.grammarTint,
            onSecondaryContainer = c.grammar,
            tertiary = c.pronunciation,
            onTertiary = c.onAccent,
            background = c.canvas,
            onBackground = c.text1,
            surface = c.surface,
            onSurface = c.text1,
            surfaceVariant = c.surfaceRaised,
            onSurfaceVariant = c.text2,
            outline = c.surfaceElevated,
            outlineVariant = c.line,
            error = c.danger,
            onError = c.onDanger,
        )
    } else {
        darkColorScheme(
            primary = c.you,
            onPrimary = c.onYou,
            primaryContainer = c.youTint,
            onPrimaryContainer = c.you,
            secondary = c.coachAccent,
            onSecondary = c.onCoach,
            secondaryContainer = c.grammarTint,
            onSecondaryContainer = c.grammar,
            tertiary = c.pronunciation,
            onTertiary = c.onAccent,
            background = c.canvas,
            onBackground = c.text1,
            surface = c.surface,
            onSurface = c.text1,
            surfaceVariant = c.surfaceRaised,
            onSurfaceVariant = c.text2,
            outline = c.surfaceElevated,
            outlineVariant = c.line,
            error = c.danger,
            onError = c.onDanger,
        )
    }
}

@Composable
fun VocaTheme(
    skin: SkinTokens = SkinRegistry.default,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        val window = (view.context as? Activity)?.window
        if (window != null) {
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = skin.isLight
                isAppearanceLightNavigationBars = skin.isLight
            }
        }
    }
    val roleType = remember(skin) { roleTypeFor(skin) }
    val colorScheme = remember(skin) { materialSchemeFor(skin) }
    val typography = remember(roleType) { materialTypographyFor(roleType) }
    val indication = remember(skin.press) { SilentIndication(skin.press) }

    CompositionLocalProvider(
        LocalSkinTokens provides skin,
        LocalRoleType provides roleType,
        LocalIndication provides indication,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content,
        )
    }
}
