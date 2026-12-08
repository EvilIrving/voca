package com.voca.speaker.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.voca.speaker.R

private fun outfit(weight: Int) = Font(
    resId = R.font.outfit,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val OutfitFamily = FontFamily(
    outfit(400),
    outfit(500),
    outfit(600),
    outfit(700),
    outfit(800),
)

// Android 端中文字符由系统无衬线字体（思源黑体 / Noto Sans CJK SC）无缝回退承接，避免把十余兆中文字体打进包体。
val InterFamily = OutfitFamily
val NewsreaderFamily = OutfitFamily
val NotoSerifFamily = FontFamily.SansSerif
val MonoFamily = FontFamily(
    Font(R.font.ibm_plex_mono, FontWeight.Normal),
    Font(R.font.ibm_plex_mono, FontWeight.Medium),
    Font(R.font.ibm_plex_mono, FontWeight.Bold),
)

/**
 * 夜光字体层级（对应 Figma 20 · 夜光 · 规范）。
 */
object Type {
    val nightDisplay = TextStyle(
        fontFamily = OutfitFamily,
        fontSize = 64.sp,
        lineHeight = 64.sp,
        letterSpacing = (-1.92).sp,
        fontWeight = FontWeight.ExtraBold,
        color = Palette.text1,
    )
    val nightTitle = TextStyle(
        fontFamily = OutfitFamily,
        fontSize = 32.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        color = Palette.text1,
    )
    val nightHeading = TextStyle(
        fontFamily = OutfitFamily,
        fontSize = 22.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        color = Palette.text1,
    )
    val nightChat = TextStyle(
        fontFamily = OutfitFamily,
        fontSize = 16.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Medium,
        color = Palette.text1,
    )
    val nightChatCn = TextStyle(
        fontFamily = OutfitFamily,
        fontSize = 15.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Medium,
        color = Palette.text1,
    )
    val nightBody = TextStyle(
        fontFamily = OutfitFamily,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        color = Palette.text2,
    )
    val nightLabel = TextStyle(
        fontFamily = OutfitFamily,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
        color = Palette.text3,
    )
    val nightTimer = TextStyle(
        fontFamily = MonoFamily,
        fontSize = 56.sp,
        lineHeight = 64.sp,
        fontWeight = FontWeight.Medium,
        color = Palette.text1,
    )
    val nightIpa = TextStyle(
        fontFamily = MonoFamily,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
        color = Palette.pink,
    )

    // 兼容常量，供既有子视图平滑复用，色彩全部对齐夜光。
    val display = nightHeading.copy(fontSize = 20.sp, lineHeight = 26.sp)
    val prose = nightChat
    val proseItalic = prose.copy(fontStyle = FontStyle.Italic)
    val hero = nightDisplay
    val heroTagline = nightHeading.copy(fontWeight = FontWeight.Medium, color = Palette.text2)
    val heroCn = nightBody.copy(color = Palette.text3)
    val promptProse = nightBody.copy(fontSize = 14.sp, lineHeight = 22.sp, color = Palette.text2)
    val ui = TextStyle(
        fontFamily = OutfitFamily,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        color = Palette.text2,
    )
    val uiStrong = ui.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Palette.text1)
    val title = ui.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Palette.text1)
    val caption = nightLabel.copy(fontWeight = FontWeight.Medium, color = Palette.text3)
    val mono = TextStyle(
        fontFamily = MonoFamily,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = Palette.text3,
    )
    val monoLarge = mono.copy(fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = Palette.text1)
    val monoBalance = mono.copy(fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = Palette.lime)
    val monoScore = mono.copy(fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, color = Palette.text1)

    val captionInk3 = caption.copy(color = Palette.text3)
    val captionInk4 = caption.copy(color = Palette.text4)
    val captionClay = caption.copy(color = Palette.lime)
    val captionDanger = caption.copy(color = Palette.danger)
    val uiInk = ui.copy(color = Palette.text1)
    val uiInk3 = ui.copy(color = Palette.text3)
    val uiInk4 = ui.copy(color = Palette.text4)
    val uiStrongClay = uiStrong.copy(color = Palette.lime)
    val uiStrongInk3 = uiStrong.copy(color = Palette.text3)
    val captionInk2 = caption.copy(color = Palette.text2)
    val uiStrongInk2 = uiStrong.copy(color = Palette.text2)
    val uiStrongDanger = uiStrong.copy(color = Palette.danger)
    val uiStrongOnDark = uiStrong.copy(color = Palette.bg)
    val clock = mono.copy(fontSize = 12.sp, lineHeight = 16.sp)
    val clockInk4 = clock.copy(color = Palette.text4)
    val clockClay = clock.copy(color = Palette.lime)
    val heatAxis = mono.copy(fontSize = 9.sp, lineHeight = 12.sp, color = Palette.text4)
    val translation = ui.copy(fontSize = 13.sp, lineHeight = 19.sp, color = Palette.text3)
    val translationTight = ui.copy(fontSize = 13.sp, lineHeight = 18.sp, color = Palette.text3)
    val badge = nightLabel.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, color = Palette.bg)
    val sectionLabel = nightLabel.copy(fontSize = 12.sp, color = Palette.text4)
}

val VocaTypography = Typography(
    displayMedium = Type.nightTitle,
    bodyLarge = Type.nightChat,
    bodyMedium = Type.nightBody,
    labelLarge = Type.uiStrong,
    labelSmall = Type.nightLabel,
)
