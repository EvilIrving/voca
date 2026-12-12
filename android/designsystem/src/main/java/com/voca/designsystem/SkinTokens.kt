package com.voca.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp

@JvmInline
value class SkinId(val wire: String)

/**
 * 业务层表达“属于谁”的语气令牌，皮肤把语气映射成具体角色色。
 */
enum class Tone {
    You,
    Coach,
    Accent,
    Pronunciation,
    Grammar,
    Warning,
    Danger,
}

@Immutable
sealed interface Fill {
    @Immutable
    data class Solid(val color: Color) : Fill

    @Immutable
    data class Gradient(val start: Color, val end: Color) : Fill
}

enum class ElevationKind {
    Glow,
    Shadow,
}

@Immutable
data class RoleColors(
    val canvas: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val surfaceElevated: Color,
    val line: Color,
    val text1: Color,
    val text2: Color,
    val text3: Color,
    val text4: Color,
    val you: Color,
    val youEnd: Color,
    val coach: Color,
    val coachEnd: Color,
    val coachAccent: Color,
    val accent: Color,
    val pronunciation: Color,
    val grammar: Color,
    val danger: Color,
    val warning: Color,
    val onYou: Color,
    val onCoach: Color,
    val onAccent: Color,
    val onDanger: Color,
    val youTint: Color,
    val youTintSoft: Color,
    val coachTint: Color,
    val pronunciationTint: Color,
    val grammarTint: Color,
    val dangerTint: Color,
    val warningTint: Color,
    val accentSoft: Color,
    val strokeSubtle: Color,
    val strokeSoft: Color,
    val strokeMuted: Color,
    val scrim: Color,
    val dockFill: Color,
    val ambient1: Color,
    val ambient2: Color,
    val ambient3: Color,
    val shadowYou: Color,
    val shadowCoach: Color,
    val shadowSound: Color,
    val shadowFloat: Color,
    val youFill: Fill,
    val coachFill: Fill,
    val heat: List<Color>,
) {
    fun toneColor(tone: Tone): Color = when (tone) {
        Tone.You -> you
        Tone.Coach -> coachAccent
        Tone.Accent -> accent
        Tone.Pronunciation -> pronunciation
        Tone.Grammar -> grammar
        Tone.Warning -> warning
        Tone.Danger -> danger
    }

    fun toneTint(tone: Tone): Color = when (tone) {
        Tone.You -> youTint
        Tone.Coach -> coachTint
        Tone.Accent -> accentSoft
        Tone.Pronunciation -> pronunciationTint
        Tone.Grammar -> grammarTint
        Tone.Warning -> warningTint
        Tone.Danger -> dangerTint
    }

    fun scoreColor(score: Int): Color = when {
        score >= 85 -> you
        score >= 70 -> warning
        else -> danger
    }
}

@Immutable
data class RoleShapes(
    val xsDp: Dp,
    val smDp: Dp,
    val mdDp: Dp,
    val chipDp: Dp,
    val correctionDp: Dp,
    val controlDp: Dp,
    val bubbleDp: Dp,
    val bubbleTailDp: Dp,
    val cardDp: Dp,
    val sheetDp: Dp,
    val dockDp: Dp,
    val pillDp: Dp,
) {
    val xs: RoundedCornerShape get() = RoundedCornerShape(xsDp)
    val sm: RoundedCornerShape get() = RoundedCornerShape(smDp)
    val md: RoundedCornerShape get() = RoundedCornerShape(mdDp)
    val chip: RoundedCornerShape get() = RoundedCornerShape(chipDp)
    val correction: RoundedCornerShape get() = RoundedCornerShape(correctionDp)
    val control: RoundedCornerShape get() = RoundedCornerShape(controlDp)
    val bubble: RoundedCornerShape get() = RoundedCornerShape(bubbleDp)
    val bubbleYou: RoundedCornerShape get() = RoundedCornerShape(
        topStart = bubbleDp,
        topEnd = bubbleDp,
        bottomStart = bubbleDp,
        bottomEnd = bubbleTailDp,
    )
    val bubbleCoach: RoundedCornerShape get() = RoundedCornerShape(
        topStart = bubbleDp,
        topEnd = bubbleDp,
        bottomStart = bubbleTailDp,
        bottomEnd = bubbleDp,
    )
    val card: RoundedCornerShape get() = RoundedCornerShape(cardDp)
    val sheet: RoundedCornerShape get() = RoundedCornerShape(sheetDp)
    val sheetTop: RoundedCornerShape get() = RoundedCornerShape(topStart = sheetDp, topEnd = sheetDp)
    val drawerEnd: RoundedCornerShape get() = RoundedCornerShape(topEnd = sheetDp, bottomEnd = sheetDp)
    val dock: RoundedCornerShape get() = RoundedCornerShape(dockDp)
    val pill: RoundedCornerShape get() = RoundedCornerShape(pillDp)
    fun dynamicCard(radius: Dp): RoundedCornerShape = RoundedCornerShape(radius)
}

@Immutable
data class RoleSpace(
    val edge: Dp,
    val stack: Dp,
    val inline: Dp,
)

@Immutable
data class RoleSize(
    val orb: Dp,
    val orbLive: Dp,
    val dock: Dp,
)

@Immutable
data class RoleEffects(
    val kind: ElevationKind,
    val glowBlur: Dp,
    val coachBlur: Dp,
    val floatBlur: Dp,
    val glowOffsetY: Dp,
    val coachOffsetY: Dp,
    val floatOffsetY: Dp,
)

@Immutable
data class PressFeedback(
    val dim: Float,
    val scale: Float,
    val sink: Dp,
)

@Immutable
data class RoleFonts(
    val display: String,
    val heading: String,
    val chat: String,
    val chatCn: String,
    val label: String,
    val mono: String,
)

@Immutable
data class SkinTokens(
    val id: SkinId,
    val displayName: String,
    val isLight: Boolean,
    val colors: RoleColors,
    val shapes: RoleShapes,
    val space: RoleSpace,
    val size: RoleSize,
    val effects: RoleEffects,
    val press: PressFeedback,
    val fonts: RoleFonts,
)
