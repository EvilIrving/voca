import SwiftUI
import UIKit

/// 夜光色彩体系（对应 Figma 20 · 夜光 · 规范）。
/// 颜色按身份分工：青柠属于你，紫光属于陪练，粉色属于发音，薰衣草属于语法。
public enum Palette {
    // 表面层级
    public static let bg = Color(hex: 0x0F0F14)
    public static let s1 = Color(hex: 0x1D1C25)
    public static let s2 = Color(hex: 0x26252F)
    public static let s3 = Color(hex: 0x34323F)
    public static let line = Color(hex: 0x2E2C3A)

    // 文字层级
    public static let text1 = Color(hex: 0xF4F3F8)
    public static let text2 = Color(hex: 0xC5C3D0)
    public static let text3 = Color(hex: 0x8C8A99)
    public static let text4 = Color(hex: 0x5E5C6B)

    // 身份与语义色
    public static let lime = Color(hex: 0xC8FF2E)
    public static let violet = Color(hex: 0x7C5CFF)
    public static let pink = Color(hex: 0xFF6FB5)
    public static let lavender = Color(hex: 0xC9B8FF)
    public static let danger = Color(hex: 0xFF5A5F)
    public static let amber = Color(hex: 0xFFC94D)

    // 按压深档
    public static let limePressed = Color(hex: 0xB3E628)
    public static let dangerPressed = Color(hex: 0xD9464B)
    public static let lavenderPressed = Color(hex: 0xB39FF0)

    // 描边与半透明浅底
    public static let strokeSubtle = text1.opacity(0.06)
    public static let strokeSoft = text1.opacity(0.08)
    public static let strokeMuted = text1.opacity(0.12)
    public static let limeTint = lime.opacity(0.14)
    public static let limeTintSoft = lime.opacity(0.08)
    public static let limeTintPressed = limePressed.opacity(0.22)
    public static let violetTint = violet.opacity(0.18)
    public static let pinkTint = pink.opacity(0.14)
    public static let lavenderTint = lavender.opacity(0.14)
    public static let dangerTint = danger.opacity(0.14)
    public static let amberTint = amber.opacity(0.16)
    public static let scrim = Color.black.opacity(0.55)
    public static let dockFill = s1.opacity(0.92)

    /// 打卡热力五档：夜光青柠阶梯。
    public static let heat: [Color] = [
        text1.opacity(0.06),
        lime.opacity(0.25),
        lime.opacity(0.50),
        lime.opacity(0.75),
        lime,
    ]

    // 氛围与高光渐变
    public static let limeGlowGradient = LinearGradient(
        colors: [lime, limePressed],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    public static let violetGlowGradient = LinearGradient(
        colors: [violet, lavender.opacity(0.85)],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    public static let pinkGlowGradient = LinearGradient(
        colors: [pink, violet.opacity(0.9)],
        startPoint: .topLeading,
        endPoint: .bottomTrailing
    )

    public static func ambientTopGlow(
        color: Color = violet,
        alpha: Double = 0.28,
        radius: CGFloat
    ) -> RadialGradient {
        RadialGradient(
            colors: [
                color.opacity(alpha),
                color.opacity(alpha * 0.35),
                .clear,
            ],
            center: UnitPoint(x: 0.08, y: 0.02),
            startRadius: 0,
            endRadius: radius
        )
    }

    public static func ambientBottomGlow(
        color: Color = lime,
        alpha: Double = 0.11,
        radius: CGFloat
    ) -> RadialGradient {
        RadialGradient(
            colors: [
                color.opacity(alpha),
                color.opacity(alpha * 0.30),
                .clear,
            ],
            center: UnitPoint(x: 0.92, y: 0.96),
            startRadius: 0,
            endRadius: radius
        )
    }

    // 兼容桥接属性，与 Android Palette 命名保持一一对应。
    public static let paper = bg
    public static let card = s1
    public static let tint = s2
    public static let hair = line
    public static let hairStrong = s3
    public static let hairSoft = strokeSoft
    public static let ink = text1
    public static let ink2 = text2
    public static let ink3 = text3
    public static let ink4 = text4
    public static let clay = lime
    public static let clayDeep = limePressed
    public static let clayTint = limeTint
    public static let clayTintPressed = limeTintPressed
    public static let olive = lime
    public static let oliveTint = lavenderTint
    public static let shade = Color.black.opacity(0.5)

    /// 分数三档色：≥85 青柠，70–84 琥珀，<70 红。
    public static func nightScoreColor(_ score: Int) -> Color {
        if score >= 85 { return lime }
        if score >= 70 { return amber }
        return danger
    }

    /// 均匀压暗颜色 RGB 通道，保留透明度；全透明色原样返回。
    public static func darken(_ color: Color, amount: Double) -> Color {
        let ui = UIColor(color)
        var r: CGFloat = 0
        var g: CGFloat = 0
        var b: CGFloat = 0
        var a: CGFloat = 0
        guard ui.getRed(&r, green: &g, blue: &b, alpha: &a), a > 0 else {
            return color
        }
        let scale = CGFloat(max(0.0, min(1.0, 1.0 - amount)))
        return Color(
            .sRGB,
            red: Double(r * scale),
            green: Double(g * scale),
            blue: Double(b * scale),
            opacity: Double(a)
        )
    }

    /// 全仓唯一一套按压底色推导：卡片与透明底转 s2，浅底加深一档，实底压暗。
    public static func pressedTone(_ resting: Color) -> Color {
        if colorsEqual(resting, lime) { return limePressed }
        if colorsEqual(resting, limeTint) { return limeTintPressed }
        if colorsEqual(resting, s2) { return line }
        if colorsEqual(resting, s3) { return line }
        if colorsEqual(resting, danger) { return dangerPressed }
        if colorsEqual(resting, lavender) { return lavenderPressed }
        return s2
    }

    private static func colorsEqual(_ lhs: Color, _ rhs: Color) -> Bool {
        var r1: CGFloat = 0, g1: CGFloat = 0, b1: CGFloat = 0, a1: CGFloat = 0
        var r2: CGFloat = 0, g2: CGFloat = 0, b2: CGFloat = 0, a2: CGFloat = 0
        guard UIColor(lhs).getRed(&r1, green: &g1, blue: &b1, alpha: &a1),
              UIColor(rhs).getRed(&r2, green: &g2, blue: &b2, alpha: &a2) else {
            return false
        }
        return abs(r1 - r2) < 0.002 &&
            abs(g1 - g2) < 0.002 &&
            abs(b1 - b2) < 0.002 &&
            abs(a1 - a2) < 0.002
    }
}

public extension Color {
    init(hex: UInt32, alpha: Double = 1.0) {
        let r = Double((hex >> 16) & 0xFF) / 255.0
        let g = Double((hex >> 8) & 0xFF) / 255.0
        let b = Double(hex & 0xFF) / 255.0
        self.init(.sRGB, red: r, green: g, blue: b, opacity: alpha)
    }
}

public enum Radius {
    public static let bubbleTail: CGFloat = 6
    public static let chip: CGFloat = 14
    public static let control: CGFloat = 18
    public static let card: CGFloat = 24
    public static let vocabCard: CGFloat = 24
    public static let bubble: CGFloat = 22
    public static let sheet: CGFloat = 32
    public static let pill: CGFloat = 999
    public static let drawerRow: CGFloat = 18
    public static let drawerCard: CGFloat = 32
    public static let drawerCardMid: CGFloat = 26
}

public enum Spacing {
    public static let none: CGFloat = 0
    public static let hairline: CGFloat = 2
    public static let inline: CGFloat = 8
    public static let iconText: CGFloat = 8
    public static let cardInner: CGFloat = 12
    public static let avatarGap: CGFloat = 10
    public static let stack: CGFloat = 12
    public static let block: CGFloat = 12
    public static let bubble: CGFloat = 12
    public static let edge: CGFloat = 20
    public static let screen: CGFloat = 20
    public static let drawer: CGFloat = 16
    public static let sheet: CGFloat = 24
}
