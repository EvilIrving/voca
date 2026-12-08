package com.voca.speaker.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * 夜光色彩体系（对应 Figma 20 · 夜光 · 规范）。
 * 颜色按身份分工：青柠属于你，紫光属于陪练，粉色属于发音，薰衣草属于语法。
 */
object Palette {
    val bg = Color(0xFF0F0F14)
    val s1 = Color(0xFF1D1C25)
    val s2 = Color(0xFF26252F)
    val s3 = Color(0xFF34323F)
    val line = Color(0xFF2E2C3A)

    val text1 = Color(0xFFF4F3F8)
    val text2 = Color(0xFFC5C3D0)
    val text3 = Color(0xFF8C8A99)
    val text4 = Color(0xFF5E5C6B)

    val lime = Color(0xFFC8FF2E)
    val violet = Color(0xFF7C5CFF)
    val pink = Color(0xFFFF6FB5)
    val lavender = Color(0xFFC9B8FF)
    val danger = Color(0xFFFF5A5F)
    val amber = Color(0xFFFFC94D)

    /** 描边与半透明浅底，严格对应夜光规范。 */
    val strokeSubtle = text1.copy(alpha = 0.06f)
    val strokeSoft = text1.copy(alpha = 0.08f)
    val strokeMuted = text1.copy(alpha = 0.12f)
    val limeTint = lime.copy(alpha = 0.14f)
    val limeTintSoft = lime.copy(alpha = 0.08f)
    val limePressed = Color(0xFFB3E628)
    val limeTintPressed = limePressed.copy(alpha = 0.22f)
    val violetTint = violet.copy(alpha = 0.18f)
    val pinkTint = pink.copy(alpha = 0.14f)
    val lavenderTint = lavender.copy(alpha = 0.14f)
    val dangerTint = danger.copy(alpha = 0.14f)
    val amberTint = amber.copy(alpha = 0.16f)
    val scrim = Color.Black.copy(alpha = 0.55f)
    val dockFill = s1.copy(alpha = 0.92f)

    /** 打卡热力五档：夜光青柠阶梯。 */
    val heat = listOf(
        text1.copy(alpha = 0.06f),
        lime.copy(alpha = 0.25f),
        lime.copy(alpha = 0.50f),
        lime.copy(alpha = 0.75f),
        lime,
    )

    // 兼容桥接属性，确保未切换完的子模块与既有单测平滑过渡至夜光色调。
    val paper = bg
    val card = s1
    val tint = s2
    val hair = line
    val hairStrong = s3
    val hairSoft = strokeSoft
    val ink = text1
    val ink2 = text2
    val ink3 = text3
    val ink4 = text4
    val clay = lime
    val clayDeep = limePressed
    val clayTint = limeTint
    val clayTintPressed = limeTintPressed
    val olive = lime
    val oliveTint = lavenderTint
    val shade = Color(0x80000000)
}

object Radius {
    val bubbleTail = 6.dp
    val chip = 14.dp
    val control = 18.dp
    val card = 24.dp
    val vocabCard = 24.dp
    val bubble = 22.dp
    val sheet = 32.dp
    val pill = 999.dp
    val drawerRow = 18.dp
    val drawerCard = 32.dp
    val drawerCardMid = 26.dp
}

object Spacing {
    val none = 0.dp
    val hairline = 2.dp
    val inline = 8.dp
    val iconText = 8.dp
    val cardInner = 12.dp
    val avatarGap = 10.dp
    val stack = 12.dp
    val block = 12.dp
    val bubble = 12.dp
    val edge = 20.dp
    val screen = 20.dp
    val drawer = 16.dp
    val sheet = 24.dp
}
