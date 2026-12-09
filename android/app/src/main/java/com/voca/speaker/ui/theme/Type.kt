package com.voca.speaker.ui.theme

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font as AndroidGraphicsFont
import android.graphics.fonts.FontFamily as AndroidGraphicsFontFamily
import android.graphics.fonts.FontStyle as AndroidGraphicsFontStyle
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.material3.Typography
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
import com.voca.speaker.R
import java.util.concurrent.ConcurrentHashMap

private fun inter(weight: Int, opsz: Float = 16f) = Font(
    resId = R.font.inter,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight),
        FontVariation.Setting("opsz", opsz),
    ),
)

private fun notoSerif(weight: Int) = Font(
    resId = R.font.noto_serif_sc,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

// Newsreader 只覆盖拉丁字母；通过 CustomFallbackBuilder 把思源宋体直接挂作中文回退，
// 中英混排标题在单次渲染里同时保持 Newsreader + Noto Serif SC 的衬线气质，不会回落到系统黑体。
private object BilingualSerifLoader : AndroidFont.TypefaceLoader {
    private val cache = ConcurrentHashMap<String, Typeface>()

    override fun loadBlocking(context: Context, font: AndroidFont): Typeface? {
        val serif = font as? BilingualSerifFont ?: return null
        val italic = serif.style == FontStyle.Italic
        val key = "${serif.weight.weight}_${if (italic) 1 else 0}_${serif.opticalSize}"
        return cache.getOrPut(key) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                buildBilingualSerif(context, serif.weight.weight, italic, serif.opticalSize)
            } else {
                val res = if (italic) R.font.newsreader_italic else R.font.newsreader
                ResourcesCompat.getFont(context, res) ?: Typeface.SERIF
            }
        }
    }

    override suspend fun awaitLoad(context: Context, font: AndroidFont): Typeface? =
        loadBlocking(context, font)

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun buildBilingualSerif(
        context: Context,
        weight: Int,
        italic: Boolean,
        opsz: Float,
    ): Typeface {
        val latinRes = if (italic) R.font.newsreader_italic else R.font.newsreader
        val latinSlant = if (italic) {
            AndroidGraphicsFontStyle.FONT_SLANT_ITALIC
        } else {
            AndroidGraphicsFontStyle.FONT_SLANT_UPRIGHT
        }
        val latinFont = AndroidGraphicsFont.Builder(context.resources, latinRes)
            .setWeight(weight)
            .setSlant(latinSlant)
            .setFontVariationSettings("'wght' $weight, 'opsz' $opsz")
            .build()
        val cjkWeight = weight.coerceIn(400, 700)
        val cjkFont = AndroidGraphicsFont.Builder(context.resources, R.font.noto_serif_sc)
            .setWeight(cjkWeight)
            .setSlant(AndroidGraphicsFontStyle.FONT_SLANT_UPRIGHT)
            .setFontVariationSettings("'wght' $cjkWeight")
            .build()
        return Typeface.CustomFallbackBuilder(AndroidGraphicsFontFamily.Builder(latinFont).build())
            .addCustomFallback(AndroidGraphicsFontFamily.Builder(cjkFont).build())
            .setStyle(AndroidGraphicsFontStyle(weight, latinSlant))
            .build()
    }
}

private class BilingualSerifFont(
    override val weight: FontWeight,
    override val style: FontStyle = FontStyle.Normal,
    val opticalSize: Float = 24f,
) : AndroidFont(
    loadingStrategy = FontLoadingStrategy.Blocking,
    typefaceLoader = BilingualSerifLoader,
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight.weight),
        FontVariation.Setting("opsz", opticalSize),
    ),
) {
    override fun equals(other: Any?): Boolean =
        other is BilingualSerifFont &&
            weight == other.weight &&
            style == other.style &&
            opticalSize == other.opticalSize

    override fun hashCode(): Int {
        var result = weight.hashCode()
        result = 31 * result + style.hashCode()
        result = 31 * result + opticalSize.hashCode()
        return result
    }
}

private fun displaySerif(weight: Int, italic: Boolean = false, opsz: Float = 24f) = BilingualSerifFont(
    weight = FontWeight(weight),
    style = if (italic) FontStyle.Italic else FontStyle.Normal,
    opticalSize = opsz,
)

/** 阅读与界面层：Inter 承接英文、数字与完整国际音标，汉字自动衔接系统思源黑体。 */
val InterFamily = FontFamily(
    inter(400),
    inter(500),
    inter(600),
    inter(700),
    inter(800),
)

/** 大号数字指标层：Inter 32pt 视觉尺寸轴 + 等宽数字特性，计数动画不抖动。 */
val InterMetricFamily = FontFamily(
    inter(500, opsz = 32f),
    inter(600, opsz = 32f),
    inter(700, opsz = 32f),
    inter(800, opsz = 32f),
)

/** 艺术展示大字层（44–64sp）：Newsreader 60pt 视觉尺寸配思源宋体。 */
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

/** 标题衬线层（18–32sp）：Newsreader 24pt 视觉尺寸配思源宋体，深底笔画保持清晰。 */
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
 * 夜光三层字体体系（与 Figma 20 · 夜光 · 规范一一对齐）：
 * 1. 展示与主标题：Newsreader + 思源宋体；
 * 2. 正文、聊天记录与会话列表：Inter + 系统无衬线，深底 400 字重配合 1.55× 行高；
 * 3. 计时、模型编号与列表分值：IBM Plex Mono；音标因完整 IPA 字形覆盖统一使用 Inter。
 */
object Type {
    val nightDisplay = TextStyle(
        fontFamily = DisplaySerifLargeFamily,
        fontSize = 64.sp,
        lineHeight = 68.sp,
        letterSpacing = (-1.6).sp,
        fontWeight = FontWeight.Bold,
        color = Palette.text1,
    )
    val nightTitle = TextStyle(
        fontFamily = NewsreaderFamily,
        fontSize = 32.sp,
        lineHeight = 42.sp,
        fontWeight = FontWeight.Bold,
        color = Palette.text1,
    )
    val nightHeading = TextStyle(
        fontFamily = NewsreaderFamily,
        fontSize = 22.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.SemiBold,
        color = Palette.text1,
    )
    val nightMetric = TextStyle(
        fontFamily = InterMetricFamily,
        fontSize = 64.sp,
        lineHeight = 68.sp,
        letterSpacing = (-1.28).sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
        color = Palette.text1,
    )
    val nightChat = TextStyle(
        fontFamily = InterFamily,
        fontSize = 16.sp,
        lineHeight = 25.sp,
        letterSpacing = 0.16.sp,
        fontWeight = FontWeight.Normal,
        color = Palette.text1,
    )
    val nightChatCn = TextStyle(
        fontFamily = InterFamily,
        fontSize = 15.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.2.sp,
        fontWeight = FontWeight.Normal,
        color = Palette.text1,
    )
    val sessionTitle = TextStyle(
        fontFamily = InterFamily,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        color = Palette.text1,
    )
    val nightBody = TextStyle(
        fontFamily = InterFamily,
        fontSize = 14.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
        color = Palette.text2,
    )
    val nightLabel = TextStyle(
        fontFamily = InterFamily,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.12.sp,
        fontWeight = FontWeight.Medium,
        color = Palette.text3,
    )
    val nightTimer = TextStyle(
        fontFamily = MonoFamily,
        fontSize = 56.sp,
        lineHeight = 64.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
        color = Palette.text1,
    )
    val nightIpa = TextStyle(
        fontFamily = InterFamily,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.3.sp,
        fontWeight = FontWeight.Medium,
        color = Palette.pink,
    )

    // 兼容常量，供既有子视图平滑复用，色彩与字体族全部对齐夜光三层规范。
    val display = nightHeading.copy(fontSize = 20.sp, lineHeight = 28.sp)
    val prose = nightChat
    val proseItalic = TextStyle(
        fontFamily = NewsreaderFamily,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontStyle = FontStyle.Italic,
        fontWeight = FontWeight.Normal,
        color = Palette.text1,
    )
    val hero = nightDisplay
    val heroTagline = TextStyle(
        fontFamily = NewsreaderFamily,
        fontSize = 22.sp,
        lineHeight = 30.sp,
        fontStyle = FontStyle.Italic,
        fontWeight = FontWeight.Normal,
        color = Palette.text2,
    )
    val heroCn = nightBody.copy(color = Palette.text3)
    val promptProse = nightChatCn.copy(fontSize = 14.5.sp, lineHeight = 23.sp, color = Palette.text2)
    val ui = TextStyle(
        fontFamily = InterFamily,
        fontSize = 14.sp,
        lineHeight = 21.sp,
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
        fontFeatureSettings = "tnum",
        color = Palette.text3,
    )
    val monoLarge = mono.copy(fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, color = Palette.text1)
    val monoBalance = mono.copy(fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = Palette.lime)
    val monoScore = mono.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = Palette.text1)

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
    val translation = nightChatCn.copy(fontSize = 13.5.sp, lineHeight = 21.sp, color = Palette.text3)
    val translationTight = nightChatCn.copy(fontSize = 13.5.sp, lineHeight = 20.sp, color = Palette.text3)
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
