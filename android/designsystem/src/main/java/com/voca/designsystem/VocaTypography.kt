package com.voca.designsystem

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font as AndroidGraphicsFont
import android.graphics.fonts.FontFamily as AndroidGraphicsFontFamily
import android.graphics.fonts.FontVariationAxis
import android.os.Build
import androidx.annotation.FontRes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat

private fun inter(weight: Int, opsz: Float = 16f) = Font(
    resId = R.font.inter,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight),
        FontVariation.opticalSizing(opsz.sp),
    ),
)

private fun notoSerif(weight: Int) = Font(
    resId = R.font.noto_serif_sc,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight),
    ),
)

private object BilingualSerifLoader : AndroidFont.TypefaceLoader {
    override fun loadBlocking(context: Context, font: AndroidFont): Typeface {
        val spec = font as BilingualSerifFont
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return ResourcesCompat.getFont(context, spec.latinRes) ?: Typeface.SERIF
        }
        return runCatching { buildFallbackTypeface(context, spec) }
            .getOrElse { ResourcesCompat.getFont(context, spec.latinRes) ?: Typeface.SERIF }
    }

    override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface =
        loadBlocking(context, font)

    private fun buildFallbackTypeface(context: Context, spec: BilingualSerifFont): Typeface {
        val latinAxes = arrayOf(
            FontVariationAxis("wght", spec.weight.weight.toFloat()),
            FontVariationAxis("opsz", spec.opsz),
        )
        val cjkAxes = arrayOf(
            FontVariationAxis("wght", spec.weight.weight.toFloat()),
        )
        val slant = if (spec.style == FontStyle.Italic) {
            android.graphics.fonts.FontStyle.FONT_SLANT_ITALIC
        } else {
            android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT
        }
        val latinFont = AndroidGraphicsFont.Builder(context.resources, spec.latinRes)
            .setWeight(spec.weight.weight)
            .setSlant(slant)
            .setFontVariationSettings(latinAxes)
            .build()
        val cjkFont = AndroidGraphicsFont.Builder(context.resources, spec.cjkRes)
            .setWeight(spec.weight.weight)
            .setSlant(android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT)
            .setFontVariationSettings(cjkAxes)
            .build()
        return Typeface.CustomFallbackBuilder(AndroidGraphicsFontFamily.Builder(latinFont).build())
            .addCustomFallback(AndroidGraphicsFontFamily.Builder(cjkFont).build())
            .build()
    }
}

private class BilingualSerifFont(
    @param:FontRes val latinRes: Int,
    @param:FontRes val cjkRes: Int,
    override val weight: FontWeight,
    override val style: FontStyle,
    val opsz: Float,
) : AndroidFont(
    loadingStrategy = FontLoadingStrategy.Blocking,
    typefaceLoader = BilingualSerifLoader,
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight.weight),
        FontVariation.opticalSizing(opsz.sp),
    ),
) {
    override fun equals(other: Any?): Boolean = other is BilingualSerifFont &&
        latinRes == other.latinRes &&
        cjkRes == other.cjkRes &&
        weight == other.weight &&
        style == other.style &&
        opsz == other.opsz

    override fun hashCode(): Int {
        var result = latinRes
        result = 31 * result + cjkRes
        result = 31 * result + weight.hashCode()
        result = 31 * result + style.hashCode()
        result = 31 * result + opsz.hashCode()
        return result
    }
}

private fun displaySerif(weight: Int, italic: Boolean = false, opsz: Float = 24f) = BilingualSerifFont(
    latinRes = if (italic) R.font.newsreader_italic else R.font.newsreader,
    cjkRes = R.font.noto_serif_sc,
    weight = FontWeight(weight),
    style = if (italic) FontStyle.Italic else FontStyle.Normal,
    opsz = opsz,
)

val InterFamily = FontFamily(
    inter(400),
    inter(500),
    inter(600),
    inter(700),
    inter(800),
)

val InterMetricFamily = FontFamily(
    inter(600, opsz = 32f),
    inter(700, opsz = 32f),
    inter(800, opsz = 32f),
)

val DisplaySerifLargeFamily = FontFamily(
    displaySerif(400, opsz = 60f),
    displaySerif(500, opsz = 60f),
    displaySerif(600, opsz = 60f),
    displaySerif(700, opsz = 60f),
    displaySerif(800, opsz = 60f),
    displaySerif(400, italic = true, opsz = 60f),
    displaySerif(600, italic = true, opsz = 60f),
    displaySerif(700, italic = true, opsz = 60f),
)

val NewsreaderFamily = FontFamily(
    displaySerif(400, opsz = 24f),
    displaySerif(500, opsz = 24f),
    displaySerif(600, opsz = 24f),
    displaySerif(700, opsz = 24f),
    displaySerif(400, italic = true, opsz = 24f),
    displaySerif(500, italic = true, opsz = 24f),
    displaySerif(600, italic = true, opsz = 24f),
    displaySerif(700, italic = true, opsz = 24f),
)

val NotoSerifFamily = FontFamily(
    notoSerif(400),
    notoSerif(500),
    notoSerif(600),
    notoSerif(700),
)

val MonoFamily = FontFamily(
    Font(R.font.ibm_plex_mono, FontWeight.Normal),
    Font(R.font.ibm_plex_mono, FontWeight.Medium),
    Font(R.font.ibm_plex_mono, FontWeight.Bold),
)

/**
 * 皮肤无关的排版阶梯，文字颜色在 [roleTypeFor] 里按当前皮肤角色色绑定，加载时不读取全局常量。
 */
@Immutable
data class RoleType(
    val display: TextStyle,
    val title: TextStyle,
    val heading: TextStyle,
    val subheading: TextStyle,
    val metric: TextStyle,
    val chat: TextStyle,
    val chatCn: TextStyle,
    val sessionTitle: TextStyle,
    val body: TextStyle,
    val label: TextStyle,
    val timer: TextStyle,
    val ipa: TextStyle,
    val proseItalic: TextStyle,
    val tagline: TextStyle,
    val promptProse: TextStyle,
    val ui: TextStyle,
    val uiStrong: TextStyle,
    val uiTitle: TextStyle,
    val caption: TextStyle,
    val mono: TextStyle,
    val monoLarge: TextStyle,
    val monoBalance: TextStyle,
    val monoScore: TextStyle,
    val clock: TextStyle,
    val heatAxis: TextStyle,
    val translation: TextStyle,
    val translationTight: TextStyle,
    val badge: TextStyle,
    val sectionLabel: TextStyle,
)

fun roleTypeFor(skin: SkinTokens): RoleType {
    val c = skin.colors
    val displayFamily = DisplaySerifLargeFamily
    val headingFamily = NewsreaderFamily
    val bodyFamily = InterFamily
    val monoFamily = MonoFamily

    val heading = TextStyle(
        fontFamily = headingFamily,
        fontSize = 22.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.SemiBold,
        color = c.text1,
    )
    val chat = TextStyle(
        fontFamily = bodyFamily,
        fontSize = 16.sp,
        lineHeight = 25.sp,
        letterSpacing = 0.16.sp,
        fontWeight = FontWeight.Normal,
        color = c.text1,
    )
    val chatCn = TextStyle(
        fontFamily = bodyFamily,
        fontSize = 15.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.2.sp,
        fontWeight = FontWeight.Normal,
        color = c.text1,
    )
    val body = TextStyle(
        fontFamily = bodyFamily,
        fontSize = 14.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        color = c.text2,
    )
    val label = TextStyle(
        fontFamily = bodyFamily,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.12.sp,
        fontWeight = FontWeight.Medium,
        color = c.text3,
    )
    val ui = TextStyle(
        fontFamily = bodyFamily,
        fontSize = 14.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
        color = c.text2,
    )
    val mono = TextStyle(
        fontFamily = monoFamily,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum",
        color = c.text3,
    )

    return RoleType(
        display = TextStyle(
            fontFamily = displayFamily,
            fontSize = 64.sp,
            lineHeight = 68.sp,
            letterSpacing = (-1.6).sp,
            fontWeight = FontWeight.Bold,
            color = c.text1,
        ),
        title = TextStyle(
            fontFamily = headingFamily,
            fontSize = 32.sp,
            lineHeight = 42.sp,
            fontWeight = FontWeight.Bold,
            color = c.text1,
        ),
        heading = heading,
        subheading = heading.copy(fontSize = 20.sp, lineHeight = 28.sp),
        metric = TextStyle(
            fontFamily = InterMetricFamily,
            fontSize = 64.sp,
            lineHeight = 68.sp,
            letterSpacing = (-1.28).sp,
            fontWeight = FontWeight.Bold,
            fontFeatureSettings = "tnum",
            color = c.text1,
        ),
        chat = chat,
        chatCn = chatCn,
        sessionTitle = TextStyle(
            fontFamily = bodyFamily,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Normal,
            color = c.text1,
        ),
        body = body,
        label = label,
        timer = TextStyle(
            fontFamily = monoFamily,
            fontSize = 56.sp,
            lineHeight = 64.sp,
            fontWeight = FontWeight.Medium,
            fontFeatureSettings = "tnum",
            color = c.text1,
        ),
        ipa = TextStyle(
            fontFamily = bodyFamily,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.3.sp,
            fontWeight = FontWeight.Medium,
            color = c.pronunciation,
        ),
        proseItalic = TextStyle(
            fontFamily = headingFamily,
            fontSize = 16.sp,
            lineHeight = 24.sp,
            fontStyle = FontStyle.Italic,
            fontWeight = FontWeight.Normal,
            color = c.text1,
        ),
        tagline = TextStyle(
            fontFamily = headingFamily,
            fontSize = 22.sp,
            lineHeight = 30.sp,
            fontStyle = FontStyle.Italic,
            fontWeight = FontWeight.Normal,
            color = c.text2,
        ),
        promptProse = chatCn.copy(fontSize = 14.5.sp, lineHeight = 23.sp, color = c.text2),
        ui = ui,
        uiStrong = ui.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = c.text1),
        uiTitle = ui.copy(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = c.text1),
        caption = label,
        mono = mono,
        monoLarge = mono.copy(fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = c.text1),
        monoBalance = mono.copy(fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = c.you),
        monoScore = mono.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = c.text1),
        clock = mono,
        heatAxis = mono.copy(fontSize = 9.sp, lineHeight = 12.sp, color = c.text4),
        translation = chatCn.copy(fontSize = 13.5.sp, lineHeight = 21.sp, color = c.text3),
        translationTight = chatCn.copy(fontSize = 13.5.sp, lineHeight = 20.sp, color = c.text3),
        badge = label.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Bold, color = c.onYou),
        sectionLabel = label.copy(color = c.text4),
    )
}

internal fun materialTypographyFor(type: RoleType): Typography = Typography(
    displayMedium = type.title,
    bodyLarge = type.chat,
    bodyMedium = type.body,
    labelLarge = type.uiStrong,
    labelSmall = type.label,
)
