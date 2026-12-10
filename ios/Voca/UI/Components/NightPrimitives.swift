import SwiftUI

// MARK: - 氛围画布与夜光光晕

/// 夜光背景画布：深底 #0F0F14 叠左上角主氛围光晕与右下角青柠微光，所有夜光页面共用。
public struct NightAmbientCanvas<Content: View>: View {
    public let topGlowColor: Color
    public let topGlowAlpha: Double
    public let bottomGlowColor: Color
    public let bottomGlowAlpha: Double
    private let content: Content

    public init(
        topGlowColor: Color = Palette.violet,
        topGlowAlpha: Double = 0.28,
        bottomGlowColor: Color = Palette.lime,
        bottomGlowAlpha: Double = 0.11,
        @ViewBuilder content: () -> Content
    ) {
        self.topGlowColor = topGlowColor
        self.topGlowAlpha = topGlowAlpha
        self.bottomGlowColor = bottomGlowColor
        self.bottomGlowAlpha = bottomGlowAlpha
        self.content = content()
    }

    public var body: some View {
        ZStack {
            GeometryReader { geo in
                let minDim = min(geo.size.width, geo.size.height)
                ZStack {
                    Palette.bg
                    if topGlowAlpha > 0 {
                        let radius = minDim * 0.65
                        RadialGradient(
                            colors: [
                                topGlowColor.opacity(topGlowAlpha),
                                topGlowColor.opacity(topGlowAlpha * 0.35),
                                .clear,
                            ],
                            center: UnitPoint(x: 0.08, y: 0.02),
                            startRadius: 0,
                            endRadius: radius
                        )
                    }
                    if bottomGlowAlpha > 0 {
                        let radius = minDim * 0.58
                        RadialGradient(
                            colors: [
                                bottomGlowColor.opacity(bottomGlowAlpha),
                                bottomGlowColor.opacity(bottomGlowAlpha * 0.30),
                                .clear,
                            ],
                            center: UnitPoint(x: 0.92, y: 0.96),
                            startRadius: 0,
                            endRadius: radius
                        )
                    }
                }
            }
            .ignoresSafeArea()
            .allowsHitTesting(false)

            content
        }
    }
}

/// 柔和光晕修饰符：与夜光规范 Glow You / Glow Coach / Glow Sound 对齐，外扩绘制不裁剪。
public struct NightGlowModifier: ViewModifier {
    public let color: Color
    public let alpha: Double
    public let radius: CGFloat

    public func body(content: Content) -> some View {
        content.background {
            GeometryReader { geo in
                let glowRadius = max(geo.size.width, geo.size.height) * 0.55 + radius
                let diameter = glowRadius * 2
                RadialGradient(
                    colors: [
                        color.opacity(alpha),
                        color.opacity(alpha * 0.32),
                        .clear,
                    ],
                    center: .center,
                    startRadius: 0,
                    endRadius: glowRadius
                )
                .frame(width: diameter, height: diameter)
                .position(x: geo.size.width * 0.5, y: geo.size.height * 0.5)
            }
            .allowsHitTesting(false)
        }
    }
}

public extension View {
    func nightGlow(
        color: Color,
        alpha: Double = 0.42,
        radius: CGFloat = 28
    ) -> some View {
        modifier(NightGlowModifier(color: color, alpha: alpha, radius: radius))
    }
}

// MARK: - 按压反馈与主按钮

public enum NightButtonKind: Sendable {
    case primary
    case secondary
    case tint
    case coach
    case danger
}

public enum NightButtonSize: Sendable {
    case large
    case medium
}

/// 夜光按压样式：按压下沉 2pt、底色压暗 8%，不触发系统淡白或缩放。
private struct NightButtonPressStyle: ButtonStyle {
    let baseBackground: Color
    let cornerRadius: CGFloat
    let enabled: Bool
    let glowColor: Color?

    func makeBody(configuration: Configuration) -> some View {
        let pressed = configuration.isPressed && enabled
        let fill = pressed ? Palette.darken(baseBackground, amount: 0.08) : baseBackground
        configuration.label
            .background(
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(fill)
            )
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .modifier(OptionalGlowModifier(color: glowColor, alpha: 0.28, radius: 20))
            .offset(y: pressed ? 2 : 0)
            .opacity(enabled ? 1.0 : 0.42)
            .animation(.easeOut(duration: 0.09), value: pressed)
    }
}

private struct OptionalGlowModifier: ViewModifier {
    let color: Color?
    let alpha: Double
    let radius: CGFloat

    func body(content: Content) -> some View {
        if let color {
            content.nightGlow(color: color, alpha: alpha, radius: radius)
        } else {
            content
        }
    }
}

/// 轻量旋转指示环，用于按钮忙碌态，沿用夜光色而不引入系统默认加载器风格。
public struct NightSpinner: View {
    public let color: Color
    public let size: CGFloat
    @State private var spinning = false

    public init(color: Color = Palette.bg, size: CGFloat = 16) {
        self.color = color
        self.size = size
    }

    public var body: some View {
        Circle()
            .trim(from: 0.12, to: 0.84)
            .stroke(color, style: StrokeStyle(lineWidth: 2, lineCap: .round))
            .frame(width: size, height: size)
            .rotationEffect(.degrees(spinning ? 360 : 0))
            .onAppear {
                withAnimation(.linear(duration: 0.85).repeatForever(autoreverses: false)) {
                    spinning = true
                }
            }
    }
}

/// 夜光主按钮（对应组件集 Button）：大钮 56pt / 中钮 40pt，按压下沉 2pt 并压暗 8%。
public struct NightButton: View {
    public let label: String
    public let kind: NightButtonKind
    public let size: NightButtonSize
    public let icon: FluentIcon?
    public let enabled: Bool
    public let transparent: Bool
    public let busy: Bool
    public let fullWidth: Bool
    public let action: () -> Void

    public init(
        label: String,
        kind: NightButtonKind = .primary,
        size: NightButtonSize = .large,
        icon: FluentIcon? = nil,
        enabled: Bool = true,
        transparent: Bool = false,
        busy: Bool = false,
        fullWidth: Bool = false,
        action: @escaping () -> Void
    ) {
        self.label = label
        self.kind = kind
        self.size = size
        self.icon = icon
        self.enabled = enabled
        self.transparent = transparent
        self.busy = busy
        self.fullWidth = fullWidth
        self.action = action
    }

    private var height: CGFloat { size == .large ? 56 : 40 }
    private var horizontalPadding: CGFloat { size == .large ? 24 : 16 }
    private var iconSize: CGFloat { size == .large ? 20 : 16 }

    private var paletteTuple: (bg: Color, fg: Color, glow: Color?) {
        switch kind {
        case .primary: return (Palette.lime, Palette.bg, Palette.lime)
        case .secondary: return (Palette.s2, Palette.text1, nil)
        case .tint: return (Palette.limeTint, Palette.lime, nil)
        case .coach: return (Palette.lavender, Palette.bg, Palette.lavender)
        case .danger: return (Palette.dangerTint, Palette.danger, nil)
        }
    }

    public var body: some View {
        let colors = paletteTuple
        let actualBg = transparent ? Color.clear : colors.bg
        let effectiveEnabled = enabled && !busy
        let glow: Color? = (!transparent && effectiveEnabled && size == .large) ? colors.glow : nil
        let font = VocaFonts.inter(size: size == .large ? 17 : 14, weight: 700, opsz: 16)

        Button {
            guard effectiveEnabled else { return }
            action()
        } label: {
            HStack(spacing: 8) {
                if busy {
                    NightSpinner(color: colors.fg, size: iconSize)
                } else if let icon {
                    FluentIconView(icon, size: iconSize, tint: colors.fg)
                }
                Text(label)
                    .font(Font(font))
                    .foregroundStyle(colors.fg)
                    .lineLimit(1)
                    .truncationMode(.tail)
            }
            .padding(.horizontal, horizontalPadding)
            .frame(maxWidth: fullWidth ? .infinity : nil)
            .frame(height: height)
            .contentShape(Capsule())
        }
        .buttonStyle(
            NightButtonPressStyle(
                baseBackground: actualBg,
                cornerRadius: Radius.pill,
                enabled: effectiveEnabled,
                glowColor: glow
            )
        )
        .disabled(!effectiveEnabled)
    }
}

// MARK: - 圆形图标钮

public enum NightIconButtonKind: Sendable {
    case plain
    case surface
    case tint
    case solid
    case danger
}

private struct NightIconButtonPressStyle: ButtonStyle {
    let restingFill: Color
    let isTransparent: Bool
    let enabled: Bool

    func makeBody(configuration: Configuration) -> some View {
        let pressed = configuration.isPressed && enabled
        let fill: Color = {
            if !pressed { return restingFill }
            if isTransparent { return Palette.s2 }
            return Palette.darken(restingFill, amount: 0.08)
        }()
        configuration.label
            .background(Circle().fill(fill))
            .clipShape(Circle())
            .offset(y: pressed ? 2 : 0)
            .opacity(enabled ? 1.0 : 0.40)
            .animation(.easeOut(duration: 0.09), value: pressed)
    }
}

public struct NightIconButton: View {
    public let icon: FluentIcon
    public let accessibilityLabel: String
    public let kind: NightIconButtonKind
    public let size: CGFloat
    public let iconSize: CGFloat
    public let tintOverride: Color?
    public let fillOverride: Color?
    public let enabled: Bool
    public let action: () -> Void

    public init(
        icon: FluentIcon,
        accessibilityLabel: String,
        kind: NightIconButtonKind = .plain,
        size: CGFloat = 40,
        iconSize: CGFloat = 20,
        tintOverride: Color? = nil,
        fillOverride: Color? = nil,
        enabled: Bool = true,
        action: @escaping () -> Void
    ) {
        self.icon = icon
        self.accessibilityLabel = accessibilityLabel
        self.kind = kind
        self.size = size
        self.iconSize = iconSize
        self.tintOverride = tintOverride
        self.fillOverride = fillOverride
        self.enabled = enabled
        self.action = action
    }

    private var baseColors: (bg: Color, fg: Color, isClear: Bool) {
        switch kind {
        case .plain: return (.clear, Palette.text2, true)
        case .surface: return (Palette.s1, Palette.text2, false)
        case .tint: return (Palette.limeTint, Palette.lime, false)
        case .solid: return (Palette.lime, Palette.bg, false)
        case .danger: return (Palette.dangerTint, Palette.danger, false)
        }
    }

    public var body: some View {
        let base = baseColors
        let fill = fillOverride ?? base.bg
        let tint = tintOverride ?? base.fg
        let isClear = (fillOverride == nil) && base.isClear

        Button {
            guard enabled else { return }
            action()
        } label: {
            FluentIconView(icon, size: iconSize, tint: tint)
                .frame(width: size, height: size)
                .contentShape(Circle())
        }
        .buttonStyle(NightIconButtonPressStyle(restingFill: fill, isTransparent: isClear, enabled: enabled))
        .disabled(!enabled)
        .accessibilityLabel(accessibilityLabel)
    }
}

// MARK: - 夜光发光圆钮（严禁外圈装饰描边环）

/// 发光说话/发送圆钮：纯实心圆 + 柔和辉光，绝不绘制外圈同心描边环。
public struct NightOrb: View {
    public let icon: FluentIcon?
    public let size: CGFloat
    public let iconSize: CGFloat
    public let fill: Color
    public let iconTint: Color
    public let glowAlpha: Double
    public let glowRadius: CGFloat
    public let enabled: Bool
    public let showStopSquare: Bool
    public let stopSquareSize: CGFloat
    public let stopSquareRadius: CGFloat
    public let accessibilityLabel: String?
    public let onTap: (() -> Void)?

    public init(
        icon: FluentIcon? = FluentIcons.mic,
        size: CGFloat = 76,
        iconSize: CGFloat = 32,
        fill: Color = Palette.lime,
        iconTint: Color = Palette.bg,
        glowAlpha: Double = 0.55,
        glowRadius: CGFloat = 23,
        enabled: Bool = true,
        showStopSquare: Bool = false,
        stopSquareSize: CGFloat = 26,
        stopSquareRadius: CGFloat = 7,
        accessibilityLabel: String? = nil,
        onTap: (() -> Void)? = nil
    ) {
        self.icon = icon
        self.size = size
        self.iconSize = iconSize
        self.fill = fill
        self.iconTint = iconTint
        self.glowAlpha = glowAlpha
        self.glowRadius = glowRadius
        self.enabled = enabled
        self.showStopSquare = showStopSquare
        self.stopSquareSize = stopSquareSize
        self.stopSquareRadius = stopSquareRadius
        self.accessibilityLabel = accessibilityLabel
        self.onTap = onTap
    }

    @ViewBuilder
    private var orbVisual: some View {
        ZStack {
            Circle()
                .fill(fill)
            if showStopSquare {
                RoundedRectangle(cornerRadius: stopSquareRadius, style: .continuous)
                    .fill(iconTint)
                    .frame(width: stopSquareSize, height: stopSquareSize)
            } else if let icon {
                FluentIconView(icon, size: iconSize, tint: iconTint)
            }
        }
        .frame(width: size, height: size)
        .modifier(OptionalGlowModifier(color: enabled ? fill : nil, alpha: glowAlpha, radius: glowRadius))
        .opacity(enabled ? 1.0 : 0.38)
    }

    public var body: some View {
        if let onTap {
            Button {
                guard enabled else { return }
                onTap()
            } label: {
                orbVisual.contentShape(Circle())
            }
            .buttonStyle(NightOrbPressStyle(enabled: enabled))
            .disabled(!enabled)
            .accessibilityLabel(accessibilityLabel ?? "")
        } else {
            orbVisual
                .accessibilityLabel(accessibilityLabel ?? "")
        }
    }
}

private struct NightOrbPressStyle: ButtonStyle {
    let enabled: Bool

    func makeBody(configuration: Configuration) -> some View {
        let pressed = configuration.isPressed && enabled
        configuration.label
            .offset(y: pressed ? 2 : 0)
            .animation(.easeOut(duration: 0.09), value: pressed)
    }
}

// MARK: - 通用按压容器样式

public struct NightPressableStyle: ButtonStyle {
    public let resting: Color
    public let pressing: Color
    public let cornerRadius: CGFloat
    public let borderColor: Color?
    public let borderWidth: CGFloat
    public let enabled: Bool

    public init(
        resting: Color = .clear,
        pressing: Color? = nil,
        cornerRadius: CGFloat = 0,
        borderColor: Color? = nil,
        borderWidth: CGFloat = 1,
        enabled: Bool = true
    ) {
        self.resting = resting
        self.pressing = pressing ?? Palette.pressedTone(resting)
        self.cornerRadius = cornerRadius
        self.borderColor = borderColor
        self.borderWidth = borderWidth
        self.enabled = enabled
    }

    public func makeBody(configuration: Configuration) -> some View {
        let held = configuration.isPressed && enabled
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        configuration.label
            .background(shape.fill(held ? pressing : resting))
            .overlay {
                if let borderColor {
                    shape.strokeBorder(borderColor, lineWidth: borderWidth)
                }
            }
            .clipShape(shape)
            .opacity(enabled ? 1.0 : 0.40)
    }
}

// MARK: - 胶囊、统计芯片与角标

public struct NightPill: View {
    public let label: String
    public let fill: Color
    public let contentColor: Color
    public let borderColor: Color?
    public let height: CGFloat
    public let horizontalPadding: CGFloat
    public let icon: FluentIcon?
    public let iconTint: Color?
    public let iconSize: CGFloat
    public let fontSize: CGFloat
    public let fontWeight: Int
    public let onTap: (() -> Void)?

    public init(
        label: String,
        fill: Color = Palette.s2,
        contentColor: Color = Palette.text1,
        borderColor: Color? = nil,
        height: CGFloat = 28,
        horizontalPadding: CGFloat = 12,
        icon: FluentIcon? = nil,
        iconTint: Color? = nil,
        iconSize: CGFloat = 14,
        fontSize: CGFloat = 12,
        fontWeight: Int = 500,
        onTap: (() -> Void)? = nil
    ) {
        self.label = label
        self.fill = fill
        self.contentColor = contentColor
        self.borderColor = borderColor
        self.height = height
        self.horizontalPadding = horizontalPadding
        self.icon = icon
        self.iconTint = iconTint
        self.iconSize = iconSize
        self.fontSize = fontSize
        self.fontWeight = fontWeight
        self.onTap = onTap
    }

    private var pillBody: some View {
        HStack(spacing: 6) {
            if let icon {
                FluentIconView(icon, size: iconSize, tint: iconTint ?? contentColor)
            }
            if !label.isEmpty {
                Text(label)
                    .font(Font(VocaFonts.inter(size: fontSize, weight: fontWeight, opsz: 16)))
                    .foregroundStyle(contentColor)
                    .lineLimit(1)
                    .truncationMode(.tail)
            }
        }
        .padding(.horizontal, horizontalPadding)
        .frame(height: height)
        .background(Capsule().fill(fill))
        .overlay {
            if let borderColor {
                Capsule().strokeBorder(borderColor, lineWidth: 1)
            }
        }
        .clipShape(Capsule())
    }

    public var body: some View {
        if let onTap {
            Button(action: onTap) {
                pillBody.contentShape(Capsule())
            }
            .buttonStyle(.plain)
        } else {
            pillBody
        }
    }
}

public struct NightStatChip: View {
    public let label: String
    public let icon: FluentIcon
    public let iconTint: Color
    public let onTap: (() -> Void)?

    public init(
        label: String,
        icon: FluentIcon,
        iconTint: Color,
        onTap: (() -> Void)? = nil
    ) {
        self.label = label
        self.icon = icon
        self.iconTint = iconTint
        self.onTap = onTap
    }

    public var body: some View {
        NightPill(
            label: label,
            fill: Palette.s1,
            contentColor: Palette.text1,
            borderColor: Palette.strokeSubtle,
            height: 32,
            horizontalPadding: 12,
            icon: icon,
            iconTint: iconTint,
            iconSize: 15,
            fontSize: 12.5,
            fontWeight: 600,
            onTap: onTap
        )
    }
}

public struct NightBadge: View {
    public let count: Int
    public let fill: Color

    public init(count: Int, fill: Color = Palette.pink) {
        self.count = count
        self.fill = fill
    }

    public var body: some View {
        if count > 0 {
            let text = count > 99 ? "99" : "\(count)"
            Text(text)
                .vocaStyle(VocaType.badge)
                .lineLimit(1)
                .padding(.horizontal, 5)
                .frame(minWidth: 18, minHeight: 18)
                .background(Capsule().fill(fill))
        }
    }
}

// MARK: - 分段切换、卡片与分割线

public struct NightSegmented: View {
    public let leftLabel: String
    public let rightLabel: String
    public let leftSelected: Bool
    public let onSelectLeft: () -> Void
    public let onSelectRight: () -> Void

    @Namespace private var pillNamespace

    public init(
        leftLabel: String,
        rightLabel: String,
        leftSelected: Bool,
        onSelectLeft: @escaping () -> Void,
        onSelectRight: @escaping () -> Void
    ) {
        self.leftLabel = leftLabel
        self.rightLabel = rightLabel
        self.leftSelected = leftSelected
        self.onSelectLeft = onSelectLeft
        self.onSelectRight = onSelectRight
    }

    public var body: some View {
        HStack(spacing: 4) {
            segmentTab(label: leftLabel, selected: leftSelected) {
                VocaMotion.withMotion(VocaMotion.popup) {
                    onSelectLeft()
                }
            }
            segmentTab(label: rightLabel, selected: !leftSelected) {
                VocaMotion.withMotion(VocaMotion.popup) {
                    onSelectRight()
                }
            }
        }
        .padding(4)
        .frame(maxWidth: .infinity)
        .frame(height: 44)
        .background(Capsule().fill(Palette.s1))
    }

    @ViewBuilder
    private func segmentTab(label: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            ZStack {
                if selected {
                    Capsule()
                        .fill(Palette.lime)
                        .matchedGeometryEffect(id: "nightSegmentActive", in: pillNamespace)
                }
                Text(label)
                    .font(Font(VocaFonts.inter(size: 13, weight: 600, opsz: 16)))
                    .foregroundStyle(selected ? Palette.bg : Palette.text3)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
            .frame(height: 36)
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }
}

public struct NightCard<Content: View>: View {
    public let fill: Color
    public let borderColor: Color?
    public let radius: CGFloat
    public let padding: CGFloat
    private let content: Content

    public init(
        fill: Color = Palette.s1,
        borderColor: Color? = Palette.strokeSubtle,
        radius: CGFloat = Radius.card,
        padding: CGFloat = 16,
        @ViewBuilder content: () -> Content
    ) {
        self.fill = fill
        self.borderColor = borderColor
        self.radius = radius
        self.padding = padding
        self.content = content()
    }

    public var body: some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        VStack(alignment: .leading, spacing: 0) {
            content
        }
        .padding(padding)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(shape.fill(fill))
        .overlay {
            if let borderColor {
                shape.strokeBorder(borderColor, lineWidth: 1)
            }
        }
        .clipShape(shape)
    }
}

public struct NightDivider: View {
    public init() {}

    public var body: some View {
        Rectangle()
            .fill(Palette.text1.opacity(0.08))
            .frame(maxWidth: .infinity)
            .frame(height: 1)
    }
}

// MARK: - 输入框、勾选、开关与掌握度条

public struct NightField<Trailing: View>: View {
    @Binding public var text: String
    public let placeholder: String
    public let leadingIcon: FluentIcon?
    public let isError: Bool
    public let forcedFocus: Bool?
    public let singleLine: Bool
    public let minHeight: CGFloat
    public let monospace: Bool
    public let isSecure: Bool
    public let keyboardType: UIKeyboardType
    public let textContentType: UITextContentType?
    public let autocapitalization: TextInputAutocapitalization
    public let submitLabel: SubmitLabel
    public let enabled: Bool
    public let onSubmit: (() -> Void)?
    private let trailing: Trailing

    @FocusState private var fieldFocused: Bool
    @State private var secureRevealed = false

    public init(
        text: Binding<String>,
        placeholder: String,
        leadingIcon: FluentIcon? = nil,
        isError: Bool = false,
        focused: Bool? = nil,
        singleLine: Bool = true,
        minHeight: CGFloat = 56,
        monospace: Bool = false,
        isSecure: Bool = false,
        keyboardType: UIKeyboardType = .default,
        textContentType: UITextContentType? = nil,
        autocapitalization: TextInputAutocapitalization = .never,
        submitLabel: SubmitLabel = .done,
        enabled: Bool = true,
        onSubmit: (() -> Void)? = nil,
        @ViewBuilder trailing: () -> Trailing
    ) {
        self._text = text
        self.placeholder = placeholder
        self.leadingIcon = leadingIcon
        self.isError = isError
        self.forcedFocus = focused
        self.singleLine = singleLine
        self.minHeight = minHeight
        self.monospace = monospace
        self.isSecure = isSecure
        self.keyboardType = keyboardType
        self.textContentType = textContentType
        self.autocapitalization = autocapitalization
        self.submitLabel = submitLabel
        self.enabled = enabled
        self.onSubmit = onSubmit
        self.trailing = trailing()
    }

    private var activeFocused: Bool {
        forcedFocus ?? fieldFocused
    }

    public var body: some View {
        let shape = RoundedRectangle(cornerRadius: Radius.control, style: .continuous)
        let borderColor: Color = {
            if isError { return Palette.danger.opacity(0.9) }
            if activeFocused { return Palette.lime.opacity(0.9) }
            return Palette.strokeSoft
        }()
        let borderWidth: CGFloat = (activeFocused || isError) ? 1.5 : 1.0
        let font = monospace
            ? Font(VocaFonts.mono(size: 15, weight: 400, tabularNumbers: true))
            : VocaType.nightChat.font

        HStack(alignment: singleLine ? .center : .top, spacing: 10) {
            if let leadingIcon {
                let tint: Color = isError ? Palette.danger : (activeFocused ? Palette.lime : Palette.text3)
                FluentIconView(leadingIcon, size: 20, tint: tint)
                    .padding(.top, singleLine ? 0 : 2)
            }

            ZStack(alignment: singleLine ? .leading : .topLeading) {
                if text.isEmpty {
                    Text(placeholder)
                        .font(font)
                        .foregroundStyle(Palette.text4)
                        .lineLimit(singleLine ? 1 : nil)
                        .allowsHitTesting(false)
                }

                if singleLine {
                    if isSecure && !secureRevealed {
                        SecureField("", text: $text)
                            .font(font)
                            .foregroundStyle(Palette.text1)
                            .tint(Palette.lime)
                            .textInputAutocapitalization(autocapitalization)
                            .autocorrectionDisabled(monospace || isSecure || keyboardType == .emailAddress)
                            .keyboardType(keyboardType)
                            .textContentType(textContentType)
                            .submitLabel(submitLabel)
                            .focused($fieldFocused)
                            .disabled(!enabled)
                            .onSubmit { onSubmit?() }
                    } else {
                        TextField("", text: $text)
                            .font(font)
                            .foregroundStyle(Palette.text1)
                            .tint(Palette.lime)
                            .textInputAutocapitalization(autocapitalization)
                            .autocorrectionDisabled(monospace || isSecure || keyboardType == .emailAddress)
                            .keyboardType(keyboardType)
                            .textContentType(textContentType)
                            .submitLabel(submitLabel)
                            .focused($fieldFocused)
                            .disabled(!enabled)
                            .onSubmit { onSubmit?() }
                    }
                } else {
                    TextField("", text: $text, axis: .vertical)
                        .font(font)
                        .foregroundStyle(Palette.text1)
                        .tint(Palette.lime)
                        .lineLimit(3...8)
                        .textInputAutocapitalization(autocapitalization)
                        .keyboardType(keyboardType)
                        .focused($fieldFocused)
                        .disabled(!enabled)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            if isSecure {
                NightIconButton(
                    icon: FluentIcons.eye,
                    accessibilityLabel: secureRevealed ? "隐藏密钥" : "显示密钥",
                    size: 32,
                    iconSize: 18,
                    tintOverride: secureRevealed ? Palette.lime : Palette.text3
                ) {
                    secureRevealed.toggle()
                }
            }

            trailing
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity)
        .frame(minHeight: minHeight)
        .background(shape.fill(Palette.s1))
        .overlay(shape.strokeBorder(borderColor, lineWidth: borderWidth))
        .clipShape(shape)
        .opacity(enabled ? 1.0 : 0.45)
    }
}

public extension NightField where Trailing == EmptyView {
    init(
        text: Binding<String>,
        placeholder: String,
        leadingIcon: FluentIcon? = nil,
        isError: Bool = false,
        focused: Bool? = nil,
        singleLine: Bool = true,
        minHeight: CGFloat = 56,
        monospace: Bool = false,
        isSecure: Bool = false,
        keyboardType: UIKeyboardType = .default,
        textContentType: UITextContentType? = nil,
        autocapitalization: TextInputAutocapitalization = .never,
        submitLabel: SubmitLabel = .done,
        enabled: Bool = true,
        onSubmit: (() -> Void)? = nil
    ) {
        self.init(
            text: text,
            placeholder: placeholder,
            leadingIcon: leadingIcon,
            isError: isError,
            focused: focused,
            singleLine: singleLine,
            minHeight: minHeight,
            monospace: monospace,
            isSecure: isSecure,
            keyboardType: keyboardType,
            textContentType: textContentType,
            autocapitalization: autocapitalization,
            submitLabel: submitLabel,
            enabled: enabled,
            onSubmit: onSubmit
        ) {
            EmptyView()
        }
    }
}

public struct NightCheck: View {
    public let checked: Bool
    public let onToggle: () -> Void

    public init(checked: Bool, onToggle: @escaping () -> Void) {
        self.checked = checked
        self.onToggle = onToggle
    }

    public var body: some View {
        Button(action: onToggle) {
            ZStack {
                if checked {
                    Circle().fill(Palette.lime)
                    FluentIconView(FluentIcons.check, size: 14, tint: Palette.bg)
                } else {
                    Circle().strokeBorder(Palette.text4, lineWidth: 2)
                }
            }
            .frame(width: 22, height: 22)
            .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(checked ? [.isButton, .isSelected] : .isButton)
    }
}

public struct NightSwitch: View {
    public let checked: Bool
    public let onCheckedChange: (Bool) -> Void

    public init(checked: Bool, onCheckedChange: @escaping (Bool) -> Void) {
        self.checked = checked
        self.onCheckedChange = onCheckedChange
    }

    public var body: some View {
        Button {
            Haptics.selection()
            withAnimation(.easeOut(duration: 0.16)) {
                onCheckedChange(!checked)
            }
        } label: {
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(checked ? Palette.lime : Palette.s3)
                Circle()
                    .fill(checked ? Palette.bg : Palette.text3)
                    .frame(width: 22, height: 22)
                    .offset(x: checked ? 23 : 3)
            }
            .frame(width: 48, height: 28)
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .animation(.easeOut(duration: 0.16), value: checked)
    }
}

/// 语块掌握度三格：待激活亮 1 格，提示后用出亮 2 格，主动用出 3 格全亮。
public struct NightMasteryBars: View {
    public let mastery: VocabMastery

    public init(mastery: VocabMastery) {
        self.mastery = mastery
    }

    private var litCount: Int {
        switch mastery {
        case .new: return 1
        case .prompted: return 2
        case .mastered: return 3
        }
    }

    public var body: some View {
        HStack(spacing: 3) {
            ForEach(0..<3, id: \.self) { index in
                RoundedRectangle(cornerRadius: 3, style: .continuous)
                    .fill(index < litCount ? Palette.lime : Palette.text1.opacity(0.12))
                    .frame(width: 14, height: 6)
            }
        }
    }
}

// MARK: - 面板顶栏与页面顶栏

public struct NightSheetHeader: View {
    public let title: String
    public let onClose: () -> Void

    public init(title: String, onClose: @escaping () -> Void) {
        self.title = title
        self.onClose = onClose
    }

    public var body: some View {
        VStack(spacing: 10) {
            Capsule()
                .fill(Palette.text4)
                .frame(width: 40, height: 4)
            HStack(spacing: 8) {
                Text(title)
                    .vocaStyle(VocaType.nightHeading)
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .frame(maxWidth: .infinity, alignment: .leading)
                NightIconButton(
                    icon: FluentIcons.dismiss,
                    accessibilityLabel: "关闭",
                    kind: .surface,
                    size: 36,
                    iconSize: 18,
                    action: onClose
                )
            }
        }
        .frame(maxWidth: .infinity)
    }
}

public enum NightTopBarKind: Sendable {
    case home
    case chat
    case back
    case close
}

public struct NightTopBar: View {
    public let kind: NightTopBarKind
    public let title: String
    public let subtitle: String
    public let onLeadingClick: () -> Void
    public let onTitleClick: (() -> Void)?
    public let trailingIcon: FluentIcon?
    public let trailingDescription: String
    public let onTrailingClick: (() -> Void)?

    public init(
        kind: NightTopBarKind,
        title: String = "",
        subtitle: String = "",
        onLeadingClick: @escaping () -> Void,
        onTitleClick: (() -> Void)? = nil,
        trailingIcon: FluentIcon? = nil,
        trailingDescription: String = "",
        onTrailingClick: (() -> Void)? = nil
    ) {
        self.kind = kind
        self.title = title
        self.subtitle = subtitle
        self.onLeadingClick = onLeadingClick
        self.onTitleClick = onTitleClick
        self.trailingIcon = trailingIcon
        self.trailingDescription = trailingDescription
        self.onTrailingClick = onTrailingClick
    }

    private var leadIcon: FluentIcon {
        switch kind {
        case .home, .chat: return FluentIcons.menu
        case .back: return FluentIcons.back
        case .close: return FluentIcons.dismiss
        }
    }

    private var leadLabel: String {
        switch kind {
        case .home, .chat: return "会话记录"
        case .back: return "返回"
        case .close: return "关闭"
        }
    }

    private var effectiveTrailingIcon: FluentIcon? {
        if let trailingIcon { return trailingIcon }
        switch kind {
        case .home: return FluentIcons.person
        case .chat: return FluentIcons.more
        case .back, .close: return nil
        }
    }

    private var effectiveTrailingLabel: String {
        if !trailingDescription.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return trailingDescription
        }
        switch kind {
        case .home: return "我"
        case .chat: return "更多"
        case .back, .close: return ""
        }
    }

    public var body: some View {
        HStack(spacing: 8) {
            NightIconButton(
                icon: leadIcon,
                accessibilityLabel: leadLabel,
                size: 40,
                iconSize: 22,
                tintOverride: Palette.text1,
                action: onLeadingClick
            )

            VStack(alignment: .leading, spacing: 0) {
                if !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    let style = (kind == .chat)
                        ? VocaType.nightHeading.copy(size: 18, lineHeight: 24)
                        : VocaType.nightHeading.copy(size: 20, lineHeight: 26)
                    Text(title)
                        .vocaStyle(style)
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
                if !subtitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    Text(subtitle)
                        .vocaStyle(VocaType.nightLabel.copy(size: 11, lineHeight: 14, color: Palette.text3))
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
            .onTapGesture {
                onTitleClick?()
            }

            if let icon = effectiveTrailingIcon, let onTrailingClick {
                NightIconButton(
                    icon: icon,
                    accessibilityLabel: effectiveTrailingLabel,
                    size: 40,
                    iconSize: 22,
                    tintOverride: Palette.text1,
                    action: onTrailingClick
                )
            }
        }
        .padding(.horizontal, 14)
        .frame(maxWidth: .infinity)
        .frame(height: 52)
    }
}

// MARK: - 波形柱（单 Canvas 绘制）

/// 波形条：单 Canvas 绘制居中竖向胶囊柱，支持实时电平或试听播放进度切分。
public struct NightWaveBars: View {
    public let levels: [Float]
    public let activeColor: Color
    public let inactiveColor: Color
    public let progressRatio: Double
    public let barWidth: CGFloat
    public let barGap: CGFloat

    public init(
        levels: [Float],
        activeColor: Color = Palette.lime,
        inactiveColor: Color = Palette.text4,
        progressRatio: Double = 1.0,
        barWidth: CGFloat = 3,
        barGap: CGFloat = 3
    ) {
        self.levels = levels
        self.activeColor = activeColor
        self.inactiveColor = inactiveColor
        self.progressRatio = progressRatio
        self.barWidth = barWidth
        self.barGap = barGap
    }

    public var body: some View {
        Canvas { context, size in
            guard !levels.isEmpty else { return }
            let count = levels.count
            let totalWidth = CGFloat(count) * barWidth + CGFloat(max(0, count - 1)) * barGap
            let startX = max(0, (size.width - totalWidth) * 0.5)
            let clampedProgress = max(0.0, min(1.0, progressRatio))
            let cutIndex = Int(Double(count) * clampedProgress)
            let minHeight: CGFloat = 3
            let corner = barWidth * 0.5

            for i in 0..<count {
                let amp = CGFloat(max(0.08, min(1.0, levels[i])))
                let barH = max(minHeight, amp * size.height)
                let x = startX + CGFloat(i) * (barWidth + barGap)
                let y = (size.height - barH) * 0.5
                let rect = CGRect(x: x, y: y, width: barWidth, height: barH)
                let path = Path(roundedRect: rect, cornerRadius: corner)
                context.fill(path, with: .color(i < cutIndex ? activeColor : inactiveColor))
            }
        }
    }
}

// MARK: - 玩法视觉映射与通用格式化工具

/// 六种练习模式的唯一视觉映射：空舞台玩法卡、会话抽屉与新会话面板共用。
public func practiceModeVisual(_ mode: PracticeMode) -> (icon: FluentIcon, accent: Color) {
    switch mode {
    case .free: return (FluentIcons.chats, Palette.lime)
    case .chunkDrill: return (FluentIcons.target, Palette.lavender)
    case .blindRecall: return (FluentIcons.flash, Palette.pink)
    case .diagnostic: return (FluentIcons.scan, Palette.amber)
    case .ielts: return (FluentIcons.ielts, Palette.lavender)
    case .scriptPause: return (FluentIcons.clip, Palette.pink)
    }
}

/// 格式化千分位整数额度。
public func formatNightCredits(_ credits: Int64) -> String {
    let clamped = max(0, credits)
    let formatter = NumberFormatter()
    formatter.locale = Locale(identifier: "en_US_POSIX")
    formatter.numberStyle = .decimal
    formatter.maximumFractionDigits = 0
    return formatter.string(from: NSNumber(value: clamped)) ?? "\(clamped)"
}

/// 格式化月日短标签（MM/dd）。
public func formatShortMonthDay(_ epochSec: Int64) -> String {
    guard epochSec > 0 else { return "" }
    let date = Date(timeIntervalSince1970: Double(epochSec))
    let cal = Calendar.current
    let month = cal.component(.month, from: date)
    let day = cal.component(.day, from: date)
    return String(format: "%02d/%02d", month, day)
}

/// 格式化全局记忆更新时间：当日写「今天 HH:mm」，昨日写「昨天 HH:mm」，更早写「M 月 d 日」，未写过返回「默认」。
public func formatMemoryTimestamp(
    updatedAtMs: Int64,
    nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)
) -> String {
    guard updatedAtMs > 0 else { return "默认" }
    let cal = Calendar.current
    let updatedDate = Date(timeIntervalSince1970: Double(updatedAtMs) / 1000.0)
    let nowDate = Date(timeIntervalSince1970: Double(nowMs) / 1000.0)

    let hour = cal.component(.hour, from: updatedDate)
    let minute = cal.component(.minute, from: updatedDate)
    let hhmm = String(format: "%02d:%02d", hour, minute)

    if cal.isDate(updatedDate, inSameDayAs: nowDate) {
        return "今天 \(hhmm)"
    }
    if let yesterday = cal.date(byAdding: .day, value: -1, to: nowDate),
       cal.isDate(updatedDate, inSameDayAs: yesterday) {
        return "昨天 \(hhmm)"
    }
    let month = cal.component(.month, from: updatedDate)
    let day = cal.component(.day, from: updatedDate)
    return "\(month) 月 \(day) 日"
}

/// 估算时长简写（分钟 / 小时）。
public func formatDurationBrief(minutes: Int64) -> String {
    if minutes >= 120 && minutes % 60 == 0 {
        return "\(minutes / 60) 小时"
    }
    if minutes >= 120 {
        return String(format: "%.1f 小时", locale: Locale(identifier: "en_US_POSIX"), Double(minutes) / 60.0)
    }
    return "\(minutes) 分钟"
}

/// 例句中将目标语块标为青柠高亮，不区分大小写。
public func nightHighlighted(
    text: String,
    highlight: String,
    baseColor: Color = Palette.text3,
    weight: Font.Weight = .medium
) -> AttributedString {
    var attr = AttributedString(text)
    attr.foregroundColor = baseColor
    let needle = highlight.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !needle.isEmpty,
          let range = attr.range(of: needle, options: [.caseInsensitive]) else {
        return attr
    }
    attr[range].foregroundColor = Palette.lime
    attr[range].font = Font(VocaFonts.inter(size: 14.5, weight: weight == .semibold ? 600 : 500, opsz: 16))
    return attr
}
