import CoreText
import SwiftUI
import UIKit

/// 单个字形排版令牌：绑定精确的 CoreText 变体字体、行高、字距与默认前景色。
public struct VocaFontStyle: @unchecked Sendable {
    public let font: Font
    public let uiFont: UIFont
    public let size: CGFloat
    public let lineHeight: CGFloat
    public let tracking: CGFloat
    public let color: Color

    public init(
        uiFont: UIFont,
        size: CGFloat,
        lineHeight: CGFloat,
        tracking: CGFloat = 0,
        color: Color = Palette.text1
    ) {
        self.uiFont = uiFont
        self.font = Font(uiFont)
        self.size = size
        self.lineHeight = lineHeight
        self.tracking = tracking
        self.color = color
    }

    public func withColor(_ newColor: Color) -> VocaFontStyle {
        VocaFontStyle(
            uiFont: uiFont,
            size: size,
            lineHeight: lineHeight,
            tracking: tracking,
            color: newColor
        )
    }

    public func copy(
        size: CGFloat? = nil,
        lineHeight: CGFloat? = nil,
        tracking: CGFloat? = nil,
        color: Color? = nil
    ) -> VocaFontStyle {
        let nextSize = size ?? self.size
        let nextFont = (nextSize == self.size) ? uiFont : uiFont.withSize(nextSize)
        return VocaFontStyle(
            uiFont: nextFont,
            size: nextSize,
            lineHeight: lineHeight ?? self.lineHeight,
            tracking: tracking ?? self.tracking,
            color: color ?? self.color
        )
    }
}

/// CoreText 变体字体与双语衬线级联工厂：
/// - Newsreader（opsz=60/24, wght）通过 kCTFontCascadeListAttribute 挂载 Noto Serif SC（wght 钳位 400–700），
///   中英混排标题在单次绘制中保持一致衬线气质而不回落到系统黑体。
/// - Inter（opsz=16 正文/UI/IPA；opsz=32 + tnum 等宽数字指标）。
/// - IBM Plex Mono（tnum 等宽计时、模型号与分值）。
public enum VocaFonts {
    private static let wghtAxis = Int(fourCC("wght"))
    private static let opszAxis = Int(fourCC("opsz"))

    private static let fontFiles = [
        "newsreader",
        "newsreader_italic",
        "noto_serif_sc",
        "inter",
        "ibm_plex_mono",
    ]

    private static let cacheLock = NSLock()
    private static var registered = false
    private static var cache: [String: UIFont] = [:]

    /// 幂等注册随包字体：App 正常运行由 Info.plist 的 UIAppFonts 注册，单测与预览环境走此兜底。
    public static func registerBundledFontsIfNeeded() {
        cacheLock.lock()
        if registered {
            cacheLock.unlock()
            return
        }
        registered = true
        cacheLock.unlock()

        let bundles = [Bundle.main, Bundle(for: BundleAnchor.self)]
        for name in fontFiles {
            for bundle in bundles {
                if let url = bundle.url(forResource: name, withExtension: "ttf")
                    ?? bundle.url(forResource: name, withExtension: "ttf", subdirectory: "Fonts") {
                    CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
                    break
                }
            }
        }
    }

    public static func bilingualSerif(
        size: CGFloat,
        weight: Int,
        italic: Bool = false,
        opsz: CGFloat = 24
    ) -> UIFont {
        let key = "serif_\(size)_\(weight)_\(italic ? 1 : 0)_\(opsz)"
        return cachedFont(key: key) {
            registerBundledFontsIfNeeded()
            let latinPS = italic ? "Newsreader16pt-Italic" : "Newsreader16pt-Regular"
            let cjkWeight = max(400, min(700, weight))

            let cjkDescriptor = CTFontDescriptorCreateWithAttributes([
                kCTFontNameAttribute: "NotoSerifSC-Regular",
                kCTFontVariationAttribute: [wghtAxis: Double(cjkWeight)],
            ] as CFDictionary)

            let latinAttributes: [CFString: Any] = [
                kCTFontNameAttribute: latinPS,
                kCTFontVariationAttribute: [
                    wghtAxis: Double(weight),
                    opszAxis: Double(opsz),
                ],
                kCTFontCascadeListAttribute: [cjkDescriptor],
            ]
            let descriptor = CTFontDescriptorCreateWithAttributes(latinAttributes as CFDictionary)
            let ctFont = CTFontCreateWithFontDescriptor(descriptor, size, nil)
            return ctFont as UIFont
        }
    }

    public static func inter(
        size: CGFloat,
        weight: Int = 400,
        opsz: CGFloat = 16,
        tabularNumbers: Bool = false
    ) -> UIFont {
        let key = "inter_\(size)_\(weight)_\(opsz)_\(tabularNumbers ? 1 : 0)"
        return cachedFont(key: key) {
            registerBundledFontsIfNeeded()
            var attributes: [CFString: Any] = [
                kCTFontNameAttribute: "Inter-Regular",
                kCTFontVariationAttribute: [
                    wghtAxis: Double(weight),
                    opszAxis: Double(opsz),
                ],
            ]
            if tabularNumbers {
                attributes[kCTFontFeatureSettingsAttribute] = tabularFeatureSettings()
            }
            let descriptor = CTFontDescriptorCreateWithAttributes(attributes as CFDictionary)
            let ctFont = CTFontCreateWithFontDescriptor(descriptor, size, nil)
            return ctFont as UIFont
        }
    }

    public static func mono(
        size: CGFloat,
        weight: Int = 400,
        tabularNumbers: Bool = true
    ) -> UIFont {
        let key = "mono_\(size)_\(weight)_\(tabularNumbers ? 1 : 0)"
        return cachedFont(key: key) {
            registerBundledFontsIfNeeded()
            var attributes: [CFString: Any] = [
                kCTFontNameAttribute: "IBMPlexMono-Regular",
            ]
            if tabularNumbers {
                attributes[kCTFontFeatureSettingsAttribute] = tabularFeatureSettings()
            }
            let descriptor = CTFontDescriptorCreateWithAttributes(attributes as CFDictionary)
            let ctFont = CTFontCreateWithFontDescriptor(descriptor, size, nil)
            return ctFont as UIFont
        }
    }

    private static func cachedFont(key: String, builder: () -> UIFont) -> UIFont {
        cacheLock.lock()
        if let existing = cache[key] {
            cacheLock.unlock()
            return existing
        }
        cacheLock.unlock()

        let built = builder()
        cacheLock.lock()
        cache[key] = built
        cacheLock.unlock()
        return built
    }

    private static func tabularFeatureSettings() -> [[CFString: Any]] {
        [
            [
                kCTFontFeatureTypeIdentifierKey: kNumberSpacingType,
                kCTFontFeatureSelectorIdentifierKey: kMonospacedNumbersSelector,
            ],
        ]
    }

    private static func fourCC(_ tag: String) -> UInt32 {
        var result: UInt32 = 0
        for byte in tag.utf8.prefix(4) {
            result = (result << 8) | UInt32(byte)
        }
        return result
    }

    private final class BundleAnchor {}
}

/// 夜光三层字体体系（与 Android Type.kt 及 Figma 20 · 夜光 · 规范一一对齐）：
/// 1. 展示与主标题：Newsreader + Noto Serif SC 级联；
/// 2. 正文、聊天记录、会话列表与完整 IPA 音标：Inter；
/// 3. 计时、模型编号与列表分值：IBM Plex Mono（等宽数字）。
public enum VocaType {
    public static let nightDisplay = VocaFontStyle(
        uiFont: VocaFonts.bilingualSerif(size: 64, weight: 700, opsz: 60),
        size: 64,
        lineHeight: 68,
        tracking: -1.6,
        color: Palette.text1
    )

    public static let nightTitle = VocaFontStyle(
        uiFont: VocaFonts.bilingualSerif(size: 32, weight: 700, opsz: 24),
        size: 32,
        lineHeight: 42,
        tracking: 0,
        color: Palette.text1
    )

    public static let nightHeading = VocaFontStyle(
        uiFont: VocaFonts.bilingualSerif(size: 22, weight: 600, opsz: 24),
        size: 22,
        lineHeight: 30,
        tracking: 0,
        color: Palette.text1
    )

    public static let display = VocaFontStyle(
        uiFont: VocaFonts.bilingualSerif(size: 20, weight: 600, opsz: 24),
        size: 20,
        lineHeight: 28,
        tracking: 0,
        color: Palette.text1
    )

    public static let hero = nightDisplay

    public static let heroTagline = VocaFontStyle(
        uiFont: VocaFonts.bilingualSerif(size: 22, weight: 400, italic: true, opsz: 24),
        size: 22,
        lineHeight: 30,
        tracking: 0,
        color: Palette.text2
    )

    public static let proseItalic = VocaFontStyle(
        uiFont: VocaFonts.bilingualSerif(size: 16, weight: 400, italic: true, opsz: 24),
        size: 16,
        lineHeight: 24,
        tracking: 0,
        color: Palette.text1
    )

    public static let nightMetric = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 64, weight: 700, opsz: 32, tabularNumbers: true),
        size: 64,
        lineHeight: 68,
        tracking: -1.28,
        color: Palette.text1
    )

    public static let nightChat = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 16, weight: 400, opsz: 16),
        size: 16,
        lineHeight: 25,
        tracking: 0.16,
        color: Palette.text1
    )

    public static let prose = nightChat

    public static let nightChatCn = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 15, weight: 400, opsz: 16),
        size: 15,
        lineHeight: 24,
        tracking: 0.2,
        color: Palette.text1
    )

    public static let sessionTitle = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 15, weight: 400, opsz: 16),
        size: 15,
        lineHeight: 22,
        tracking: 0,
        color: Palette.text1
    )

    public static let promptProse = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 14.5, weight: 400, opsz: 16),
        size: 14.5,
        lineHeight: 23,
        tracking: 0.2,
        color: Palette.text2
    )

    public static let nightBody = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 14, weight: 400, opsz: 16),
        size: 14,
        lineHeight: 22,
        tracking: 0,
        color: Palette.text2
    )

    public static let heroCn = nightBody.withColor(Palette.text3)

    public static let ui = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 14, weight: 400, opsz: 16),
        size: 14,
        lineHeight: 21,
        tracking: 0,
        color: Palette.text2
    )

    public static let uiStrong = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 15, weight: 600, opsz: 16),
        size: 15,
        lineHeight: 21,
        tracking: 0,
        color: Palette.text1
    )

    public static let title = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 16, weight: 700, opsz: 16),
        size: 16,
        lineHeight: 21,
        tracking: 0,
        color: Palette.text1
    )

    public static let nightIpa = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 15, weight: 500, opsz: 16),
        size: 15,
        lineHeight: 20,
        tracking: 0.3,
        color: Palette.pink
    )

    public static let translation = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 13.5, weight: 400, opsz: 16),
        size: 13.5,
        lineHeight: 21,
        tracking: 0.2,
        color: Palette.text3
    )

    public static let translationTight = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 13.5, weight: 400, opsz: 16),
        size: 13.5,
        lineHeight: 20,
        tracking: 0.2,
        color: Palette.text3
    )

    public static let nightLabel = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 12, weight: 500, opsz: 16),
        size: 12,
        lineHeight: 16,
        tracking: 0.12,
        color: Palette.text3
    )

    public static let caption = nightLabel

    public static let sectionLabel = nightLabel.withColor(Palette.text4)

    public static let badge = VocaFontStyle(
        uiFont: VocaFonts.inter(size: 11, weight: 700, opsz: 16),
        size: 11,
        lineHeight: 14,
        tracking: 0.12,
        color: Palette.bg
    )

    public static let nightTimer = VocaFontStyle(
        uiFont: VocaFonts.mono(size: 56, weight: 500, tabularNumbers: true),
        size: 56,
        lineHeight: 64,
        tracking: 0,
        color: Palette.text1
    )

    public static let monoLarge = VocaFontStyle(
        uiFont: VocaFonts.mono(size: 26, weight: 700, tabularNumbers: true),
        size: 26,
        lineHeight: 30,
        tracking: 0,
        color: Palette.text1
    )

    public static let monoBalance = VocaFontStyle(
        uiFont: VocaFonts.mono(size: 24, weight: 700, tabularNumbers: true),
        size: 24,
        lineHeight: 28,
        tracking: 0,
        color: Palette.lime
    )

    public static let monoScore = VocaFontStyle(
        uiFont: VocaFonts.mono(size: 15, weight: 500, tabularNumbers: true),
        size: 15,
        lineHeight: 20,
        tracking: 0,
        color: Palette.text1
    )

    public static let mono = VocaFontStyle(
        uiFont: VocaFonts.mono(size: 12, weight: 400, tabularNumbers: true),
        size: 12,
        lineHeight: 16,
        tracking: 0,
        color: Palette.text3
    )

    public static let heatAxis = VocaFontStyle(
        uiFont: VocaFonts.mono(size: 9, weight: 400, tabularNumbers: true),
        size: 9,
        lineHeight: 12,
        tracking: 0,
        color: Palette.text4
    )

    // 语义配色快捷令牌，与 Android Type.kt 对齐。
    public static let captionInk2 = caption.withColor(Palette.text2)
    public static let captionInk3 = caption.withColor(Palette.text3)
    public static let captionInk4 = caption.withColor(Palette.text4)
    public static let captionClay = caption.withColor(Palette.lime)
    public static let captionDanger = caption.withColor(Palette.danger)
    public static let uiInk = ui.withColor(Palette.text1)
    public static let uiInk3 = ui.withColor(Palette.text3)
    public static let uiInk4 = ui.withColor(Palette.text4)
    public static let uiStrongClay = uiStrong.withColor(Palette.lime)
    public static let uiStrongInk2 = uiStrong.withColor(Palette.text2)
    public static let uiStrongInk3 = uiStrong.withColor(Palette.text3)
    public static let uiStrongDanger = uiStrong.withColor(Palette.danger)
    public static let uiStrongOnDark = uiStrong.withColor(Palette.bg)
    public static let clock = mono
    public static let clockInk4 = mono.withColor(Palette.text4)
    public static let clockClay = mono.withColor(Palette.lime)
}

public struct VocaStyleModifier: ViewModifier {
    public let style: VocaFontStyle
    public let colorOverride: Color?

    public func body(content: Content) -> some View {
        let extraLeading = max(0, style.lineHeight - style.uiFont.lineHeight)
        return content
            .font(style.font)
            .lineSpacing(extraLeading)
            .tracking(style.tracking)
            .foregroundStyle(colorOverride ?? style.color)
    }
}

public extension View {
    func vocaStyle(_ style: VocaFontStyle, color: Color? = nil) -> some View {
        modifier(VocaStyleModifier(style: style, colorOverride: color))
    }
}
