import AuthenticationServices
import SwiftUI

private enum OnboardingStep: Int {
    case welcome = 0
    case chooseService = 1
    case login = 2
    case verifyCode = 3
}

/// 首装引导流程（A1 欢迎 -> A2 选服务 -> A3 Apple / 邮箱登录 -> A4 6 位验证码）。
/// 非首装场景（从设置/我/订阅页点登录）直接从登录页起步，返回直接退出。
public struct OnboardingFlow: View {
    public let startAtLogin: Bool
    public let hostedBusy: Bool
    public let otpCooldownSec: Int
    public let isOnline: Bool
    public let signedIn: Bool
    public let onSignInWithApple: () -> Void
    public let onSendOtp: (String) async -> Bool
    public let onVerifyOtp: (_ email: String, _ code: String) async -> Bool
    public let onOpenDocument: (_ title: String, _ body: String) -> Void
    public let onChooseByok: () -> Void
    public let onComplete: () -> Void
    public let onNotice: ((String) -> Void)?

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var step: OnboardingStep
    @State private var outgoingStep: OnboardingStep? = nil
    @State private var transitionForward = true
    @State private var slideProgress: CGFloat = 1.0
    @State private var transitionEpoch: Int = 0
    @State private var containerWidth: CGFloat = 390
    @State private var loginReturnStep: OnboardingStep = .chooseService
    @State private var useHosted = true
    @State private var email = ""
    @State private var agreed = false

    public init(
        startAtLogin: Bool = false,
        hostedBusy: Bool,
        otpCooldownSec: Int,
        isOnline: Bool,
        signedIn: Bool,
        onSignInWithApple: @escaping () -> Void = {},
        onSendOtp: @escaping (String) async -> Bool,
        onVerifyOtp: @escaping (_ email: String, _ code: String) async -> Bool,
        onOpenDocument: @escaping (_ title: String, _ body: String) -> Void,
        onChooseByok: @escaping () -> Void,
        onComplete: @escaping () -> Void,
        onNotice: ((String) -> Void)? = nil
    ) {
        self.startAtLogin = startAtLogin
        self.hostedBusy = hostedBusy
        self.otpCooldownSec = otpCooldownSec
        self.isOnline = isOnline
        self.signedIn = signedIn
        self.onSignInWithApple = onSignInWithApple
        self.onSendOtp = onSendOtp
        self.onVerifyOtp = onVerifyOtp
        self.onOpenDocument = onOpenDocument
        self.onChooseByok = onChooseByok
        self.onComplete = onComplete
        self.onNotice = onNotice
        self._step = State(initialValue: startAtLogin ? .login : .welcome)
    }

    private func go(to next: OnboardingStep) {
        guard next != step else { return }
        let forward = next.rawValue >= step.rawValue
        transitionEpoch += 1
        let myEpoch = transitionEpoch

        if reduceMotion {
            outgoingStep = nil
            step = next
            slideProgress = 1.0
            return
        }

        // 先提交离场旧页与屏幕外新页的首帧位置，下一主线程周期启动临界阻尼水平视差滑行，彻底杜绝返回反向闪跳。
        outgoingStep = step
        step = next
        transitionForward = forward
        slideProgress = 0.0

        DispatchQueue.main.async {
            guard transitionEpoch == myEpoch else { return }
            let anim = VocaMotion.velocitySpring(durationSec: VocaMotion.navDurationSec, initialVelocity: 0)
            VocaMotion.withMotionCompletion(anim, reducedMotion: reduceMotion) {
                slideProgress = 1.0
            } completion: {
                guard transitionEpoch == myEpoch else { return }
                outgoingStep = nil
            }
        }
    }

    public var body: some View {
        let p = max(0, min(1, slideProgress))
        let w = max(containerWidth, 320)

        ZStack {
            if let out = outgoingStep {
                let outOffsetX = transitionForward ? (-w * VocaMotion.horizontalParallaxRatio * p) : (w * p)
                let outScrim = transitionForward ? (Double(p) * VocaMotion.horizontalScrimAlpha) : 0.0
                stepView(for: out)
                    .id(out)
                    .overlay {
                        if outScrim > 0.002 {
                            Color.black.opacity(outScrim)
                                .ignoresSafeArea()
                                .allowsHitTesting(false)
                        }
                    }
                    .offset(x: outOffsetX)
                    .zIndex(transitionForward ? 0 : 1)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }

            let inOffsetX: CGFloat = {
                guard outgoingStep != nil else { return 0 }
                return transitionForward ? (w * (1 - p)) : (-w * VocaMotion.horizontalParallaxRatio * (1 - p))
            }()
            let inScrim: Double = {
                guard outgoingStep != nil, !transitionForward else { return 0 }
                return Double(1 - p) * VocaMotion.horizontalScrimAlpha
            }()

            stepView(for: step)
                .id(step)
                .overlay {
                    if inScrim > 0.002 {
                        Color.black.opacity(inScrim)
                            .ignoresSafeArea()
                            .allowsHitTesting(false)
                    }
                }
                .offset(x: inOffsetX)
                .zIndex(transitionForward ? 1 : 0)
        }
        .onGeometryChange(for: CGFloat.self) { proxy in
            proxy.size.width
        } action: { newWidth in
            if newWidth > 0 { containerWidth = newWidth }
        }
        .onChange(of: signedIn) { _, isNowSignedIn in
            if isNowSignedIn && (step == .login || step == .verifyCode) {
                onComplete()
            }
        }
    }

    @ViewBuilder
    private func stepView(for target: OnboardingStep) -> some View {
        switch target {
        case .welcome:
            WelcomeStep(
                onStart: { go(to: .chooseService) },
                onLogin: {
                    loginReturnStep = .welcome
                    go(to: .login)
                }
            )

        case .chooseService:
            ChooseServiceStep(
                useHosted: useHosted,
                onSelectHosted: { useHosted = $0 },
                onBack: { go(to: .welcome) },
                onContinue: {
                    if useHosted {
                        loginReturnStep = .chooseService
                        go(to: .login)
                    } else {
                        onChooseByok()
                    }
                }
            )

        case .login:
            LoginStep(
                email: $email,
                agreed: $agreed,
                busy: hostedBusy,
                isOnline: isOnline,
                onOpenAgreement: {
                    onOpenDocument(LegalContent.userAgreementTitle, LegalContent.userAgreementBody)
                },
                onOpenPrivacy: {
                    onOpenDocument(LegalContent.privacyPolicyTitle, LegalContent.privacyPolicyBody)
                },
                onBack: {
                    if startAtLogin {
                        onComplete()
                    } else {
                        go(to: loginReturnStep)
                    }
                },
                onSignInWithApple: onSignInWithApple,
                onSendEmail: { validEmail in
                    Task { @MainActor in
                        let sent = await onSendOtp(validEmail)
                        if sent || otpCooldownSec > 0 {
                            go(to: .verifyCode)
                        }
                    }
                },
                onNotice: onNotice
            )

        case .verifyCode:
            VerifyCodeStep(
                email: email.trimmingCharacters(in: .whitespacesAndNewlines),
                busy: hostedBusy,
                otpCooldownSec: otpCooldownSec,
                isOnline: isOnline,
                onBack: { go(to: .login) },
                onResend: {
                    let target = email.trimmingCharacters(in: .whitespacesAndNewlines)
                    Task { @MainActor in _ = await onSendOtp(target) }
                },
                onSubmitCode: { code in
                    await onVerifyOtp(email.trimmingCharacters(in: .whitespacesAndNewlines), code)
                }
            )
        }
    }
}

// MARK: - A1 欢迎页

private struct WelcomeStep: View {
    let onStart: () -> Void
    let onLogin: () -> Void

    private var heroHeadline: AttributedString {
        let baseFont = Font(VocaFonts.bilingualSerif(size: 44, weight: 700, opsz: 60))
        let italicFont = Font(VocaFonts.bilingualSerif(size: 44, weight: 700, italic: true, opsz: 60))
        var first = AttributedString("Talk.\nMess up.\n")
        first.font = baseFont
        first.foregroundColor = Palette.text1
        var second = AttributedString("Get better.")
        second.font = italicFont
        second.foregroundColor = Palette.lime
        first.append(second)
        return first
    }

    var body: some View {
        NightAmbientCanvas(
            topGlowColor: Palette.violet,
            topGlowAlpha: 0.36,
            bottomGlowColor: Palette.lime,
            bottomGlowAlpha: 0.16
        ) {
            VStack(alignment: .leading, spacing: 0) {
                Text("Voca")
                    .vocaStyle(VocaType.nightDisplay.copy(size: 24, lineHeight: 28, tracking: -0.24))

                ZStack {
                    NightOrb(
                        icon: FluentIcons.mic,
                        size: 104,
                        iconSize: 40,
                        fill: Palette.lime,
                        glowAlpha: 0.65,
                        glowRadius: 34
                    )

                    StickerPill(
                        label: "I slept badly",
                        fill: Palette.lime,
                        contentColor: Palette.bg,
                        rotation: -8
                    )
                    .offset(x: -92, y: -96)

                    StickerPill(
                        label: "发音 92",
                        fill: Palette.pink,
                        contentColor: Palette.bg,
                        rotation: 10,
                        icon: FluentIcons.sparkle
                    )
                    .offset(x: 96, y: -104)

                    StickerPill(
                        label: "12 天",
                        fill: Palette.s2,
                        contentColor: Palette.text1,
                        rotation: 7,
                        icon: FluentIcons.fire,
                        iconTint: Palette.amber
                    )
                    .offset(x: -98, y: 98)

                    StickerPill(
                        label: "get a chance to",
                        fill: Palette.lavender,
                        contentColor: Palette.bg,
                        rotation: -6,
                        icon: FluentIcons.add
                    )
                    .offset(x: 68, y: 110)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)

                Text(heroHeadline)
                    .lineSpacing(4)
                    .tracking(-0.88)

                Spacer().frame(height: 24)

                VStack(spacing: 10) {
                    NightButton(
                        label: "开始说话",
                        kind: .primary,
                        size: .large,
                        fullWidth: true,
                        action: onStart
                    )
                    NightButton(
                        label: "登录",
                        kind: .secondary,
                        size: .large,
                        transparent: true,
                        fullWidth: true,
                        action: onLogin
                    )
                }
            }
            .padding(.horizontal, 24)
            .padding(.vertical, 18)
        }
    }
}

private struct StickerPill: View {
    let label: String
    let fill: Color
    let contentColor: Color
    let rotation: Double
    var icon: FluentIcon? = nil
    var iconTint: Color? = nil

    var body: some View {
        NightPill(
            label: label,
            fill: fill,
            contentColor: contentColor,
            height: 36,
            horizontalPadding: 14,
            icon: icon,
            iconTint: iconTint ?? contentColor,
            iconSize: 16,
            fontSize: 14,
            fontWeight: 600
        )
        .rotationEffect(.degrees(rotation))
    }
}

// MARK: - A2 选择服务

private struct ChooseServiceStep: View {
    let useHosted: Bool
    let onSelectHosted: (Bool) -> Void
    let onBack: () -> Void
    let onContinue: () -> Void

    var body: some View {
        NightAmbientCanvas {
            VStack(spacing: 0) {
                NightTopBar(kind: .back, onLeadingClick: onBack)

                ScrollView(showsIndicators: false) {
                    VStack(alignment: .leading, spacing: 0) {
                        Spacer().frame(height: 14)
                        Text("选择服务")
                            .vocaStyle(VocaType.nightTitle)
                        Spacer().frame(height: 24)

                        VStack(spacing: 14) {
                            ServiceOptionCard(
                                selected: useHosted,
                                icon: FluentIcons.cloud,
                                title: "官方托管",
                                tag: "送 200 Credits",
                                rows: [
                                    ("登录", "Apple / 邮箱"),
                                    ("计费", "1,000 Credits ≈ 90 分钟"),
                                    ("充值", "App Store 内购"),
                                ],
                                onTap: { onSelectHosted(true) }
                            )
                            ServiceOptionCard(
                                selected: !useHosted,
                                icon: FluentIcons.key,
                                title: "自带密钥",
                                tag: nil,
                                rows: [
                                    ("服务", "识别 · 对话 · 合成 · 评测"),
                                    ("密钥", "钥匙串加密"),
                                    ("中转", "无"),
                                ],
                                onTap: { onSelectHosted(false) }
                            )
                        }
                        Spacer().frame(height: 20)
                    }
                    .padding(.horizontal, 24)
                }

                NightButton(
                    label: "继续",
                    kind: .primary,
                    size: .large,
                    fullWidth: true,
                    action: onContinue
                )
                .padding(.horizontal, 24)
                .padding(.vertical, 16)
            }
        }
    }
}

private struct ServiceOptionCard: View {
    let selected: Bool
    let icon: FluentIcon
    let title: String
    let tag: String?
    let rows: [(String, String)]
    let onTap: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 28, style: .continuous)
        let fill = selected ? Palette.lime.opacity(0.08) : Palette.s1
        let borderColor = selected ? Palette.lime.opacity(0.90) : Palette.text1.opacity(0.07)
        let borderWidth: CGFloat = selected ? 1.5 : 1.0

        Button(action: onTap) {
            VStack(alignment: .leading, spacing: 16) {
                HStack(spacing: 12) {
                    ZStack {
                        Circle().fill(selected ? Palette.lime : Palette.s3)
                        FluentIconView(icon, size: 24, tint: selected ? Palette.bg : Palette.text2)
                    }
                    .frame(width: 48, height: 48)

                    Text(title)
                        .vocaStyle(VocaType.nightHeading.copy(size: 20))
                        .frame(maxWidth: .infinity, alignment: .leading)

                    NightCheck(checked: selected, onToggle: onTap)
                }

                if let tag {
                    NightPill(
                        label: tag,
                        fill: Palette.pink,
                        contentColor: Palette.bg,
                        height: 28,
                        icon: FluentIcons.gift,
                        iconSize: 14,
                        fontSize: 12,
                        fontWeight: 600
                    )
                }

                VStack(spacing: 10) {
                    ForEach(rows, id: \.0) { label, value in
                        HStack {
                            Text(label)
                                .vocaStyle(VocaType.nightBody.withColor(Palette.text3))
                            Spacer()
                            Text(value)
                                .font(Font(VocaFonts.inter(size: 14, weight: 600, opsz: 16)))
                                .foregroundStyle(Palette.text2)
                        }
                    }
                }
            }
            .padding(20)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(shape.fill(fill))
            .overlay(shape.strokeBorder(borderColor, lineWidth: borderWidth))
            .clipShape(shape)
            .modifier(SelectedLimeCardGlow(selected: selected))
            .contentShape(shape)
        }
        .buttonStyle(.plain)
    }
}

private struct SelectedLimeCardGlow: ViewModifier {
    let selected: Bool

    func body(content: Content) -> some View {
        if selected {
            content.nightGlow(color: Palette.lime, alpha: 0.16, radius: 20)
        } else {
            content
        }
    }
}

// MARK: - A3 登录页（通过 Apple 登录 + 邮箱验证码）

/// 原生「通过 Apple 登录」按钮：底层封装 Apple 官方 `ASAuthorizationAppleIDButton`（`.white` 胶囊），
/// 严格满足 App Store Guideline 4.8 商标与多语言规范，忙碌态叠旋转指示器。
public struct NightAppleSignInButton: View {
    public let size: NightButtonSize
    public let enabled: Bool
    public let busy: Bool
    public let action: () -> Void

    public init(
        size: NightButtonSize = .large,
        enabled: Bool = true,
        busy: Bool = false,
        action: @escaping () -> Void
    ) {
        self.size = size
        self.enabled = enabled
        self.busy = busy
        self.action = action
    }

    private var height: CGFloat { size == .large ? 56 : 44 }

    public var body: some View {
        let effectiveEnabled = enabled && !busy
        ZStack {
            OfficialAppleIDButtonRepresentable(
                cornerRadius: height * 0.5,
                enabled: effectiveEnabled,
                onTap: action
            )
            .opacity(busy ? 0.0 : (effectiveEnabled ? 1.0 : 0.42))

            if busy {
                Capsule()
                    .fill(Palette.text1)
                    .overlay {
                        NightSpinner(color: Palette.bg, size: size == .large ? 20 : 18)
                    }
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: height)
        .allowsHitTesting(effectiveEnabled)
    }
}

private struct OfficialAppleIDButtonRepresentable: UIViewRepresentable {
    let cornerRadius: CGFloat
    let enabled: Bool
    let onTap: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onTap: onTap)
    }

    func makeUIView(context: Context) -> ASAuthorizationAppleIDButton {
        let button = ASAuthorizationAppleIDButton(type: .signIn, style: .white)
        button.cornerRadius = cornerRadius
        button.addTarget(context.coordinator, action: #selector(Coordinator.handleTap), for: .touchUpInside)
        return button
    }

    func updateUIView(_ uiView: ASAuthorizationAppleIDButton, context: Context) {
        context.coordinator.onTap = onTap
        uiView.cornerRadius = cornerRadius
        uiView.isEnabled = enabled
    }

    final class Coordinator: NSObject {
        var onTap: () -> Void
        init(onTap: @escaping () -> Void) { self.onTap = onTap }
        @objc func handleTap() { onTap() }
    }
}

private struct LoginStep: View {
    @Binding var email: String
    @Binding var agreed: Bool
    let busy: Bool
    let isOnline: Bool
    let onOpenAgreement: () -> Void
    let onOpenPrivacy: () -> Void
    let onBack: () -> Void
    let onSignInWithApple: () -> Void
    let onSendEmail: (String) -> Void
    let onNotice: ((String) -> Void)?

    @State private var emailError = false
    @State private var consentError = false

    private func triggerAppleSignIn() {
        guard !busy, isOnline else { return }
        if !agreed {
            consentError = true
            Haptics.warning()
            onNotice?("请先勾选用户协议与隐私政策")
            return
        }
        consentError = false
        onSignInWithApple()
    }

    private func submitEmail() {
        let trimmed = email.trimmingCharacters(in: .whitespacesAndNewlines)
        let atIdx = trimmed.firstIndex(of: "@")
        let validEmail = atIdx != nil
            && atIdx != trimmed.startIndex
            && trimmed.index(after: atIdx!) < trimmed.endIndex
        emailError = !validEmail
        consentError = !agreed
        if !agreed {
            onNotice?("请先勾选用户协议与隐私政策")
        }
        if validEmail && agreed && !busy && isOnline {
            onSendEmail(trimmed)
        }
    }

    var body: some View {
        NightAmbientCanvas {
            VStack(spacing: 0) {
                NightTopBar(kind: .back, onLeadingClick: onBack)

                ScrollView(showsIndicators: false) {
                    VStack(alignment: .leading, spacing: 14) {
                        Spacer().frame(height: 10)
                        Text("登录")
                            .vocaStyle(VocaType.nightTitle)
                        Spacer().frame(height: 6)

                        NightAppleSignInButton(
                            size: .large,
                            enabled: isOnline,
                            busy: busy,
                            action: triggerAppleSignIn
                        )

                        HStack(spacing: 12) {
                            NightDivider()
                            Text("或邮箱登录")
                                .vocaStyle(VocaType.nightLabel.withColor(Palette.text4))
                                .fixedSize()
                            NightDivider()
                        }
                        .padding(.vertical, 4)

                        NightField(
                            text: Binding(
                                get: { email },
                                set: { next in
                                    email = next
                                    if emailError { emailError = false }
                                }
                            ),
                            placeholder: "邮箱",
                            leadingIcon: FluentIcons.mail,
                            isError: emailError,
                            keyboardType: .emailAddress,
                            textContentType: .emailAddress,
                            submitLabel: .done,
                            onSubmit: submitEmail
                        )

                        HStack(spacing: 10) {
                            NightCheck(checked: agreed) {
                                agreed.toggle()
                                consentError = false
                            }
                            HStack(spacing: 0) {
                                let baseColor = consentError ? Palette.danger : Palette.text3
                                Text("同意 ")
                                    .vocaStyle(VocaType.nightBody.copy(size: 13, color: baseColor))
                                    .onTapGesture {
                                        agreed.toggle()
                                        consentError = false
                                    }
                                Button(action: onOpenAgreement) {
                                    Text(LegalContent.userAgreementTitle)
                                        .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                                        .foregroundStyle(Palette.lime)
                                }
                                .buttonStyle(.plain)
                                Text(" 与 ")
                                    .vocaStyle(VocaType.nightBody.copy(size: 13, color: baseColor))
                                Button(action: onOpenPrivacy) {
                                    Text(LegalContent.privacyPolicyTitle)
                                        .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                                        .foregroundStyle(Palette.lime)
                                }
                                .buttonStyle(.plain)
                            }
                        }

                        NightButton(
                            label: !isOnline ? "离线" : (busy ? "发送中" : "发送验证码"),
                            kind: .primary,
                            size: .large,
                            enabled: !busy && isOnline,
                            busy: busy,
                            fullWidth: true,
                            action: submitEmail
                        )
                    }
                    .padding(.horizontal, 24)
                }
            }
        }
    }
}

// MARK: - A4 六位验证码页

private struct VerifyCodeStep: View {
    let email: String
    let busy: Bool
    let otpCooldownSec: Int
    let isOnline: Bool
    let onBack: () -> Void
    let onResend: () -> Void
    let onSubmitCode: (String) async -> Bool

    @State private var code = ""
    @State private var lastSubmitted: String?
    @FocusState private var otpFocused: Bool

    private func triggerSubmit(_ digits: String) {
        lastSubmitted = digits
        Task { @MainActor in
            let ok = await onSubmitCode(digits)
            if !ok {
                Haptics.error()
                code = ""
                lastSubmitted = nil
                otpFocused = true
            }
        }
    }

    var body: some View {
        NightAmbientCanvas {
            VStack(alignment: .leading, spacing: 0) {
                NightTopBar(kind: .back, onLeadingClick: onBack)

                VStack(alignment: .leading, spacing: 0) {
                    Spacer().frame(height: 10)
                    Text("输入验证码")
                        .vocaStyle(VocaType.nightTitle)
                    Spacer().frame(height: 8)
                    Text(email)
                        .font(Font(VocaFonts.inter(size: 15, weight: 500, opsz: 16)))
                        .foregroundStyle(Palette.text3)
                    Spacer().frame(height: 28)

                    ZStack {
                        // 透明输入框承接数字键盘与 iOS .oneTimeCode 自动填充，视觉展示交给下方 6 格。
                        TextField(
                            "",
                            text: Binding(
                                get: { code },
                                set: { raw in
                                    let digits = String(raw.filter(\.isNumber).prefix(6))
                                    code = digits
                                    if digits.count < 6 {
                                        lastSubmitted = nil
                                    } else if digits.count == 6 && !busy && isOnline && digits != lastSubmitted {
                                        triggerSubmit(digits)
                                    }
                                }
                            )
                        )
                        .keyboardType(.numberPad)
                        .textContentType(.oneTimeCode)
                        .focused($otpFocused)
                        .disabled(busy)
                        .opacity(0.01)
                        .frame(maxWidth: .infinity)
                        .frame(height: 58)

                        HStack(spacing: 10) {
                            let chars = Array(code)
                            ForEach(0..<6, id: \.self) { index in
                                let digit = index < chars.count ? String(chars[index]) : ""
                                let isCellFocused = (index == chars.count && chars.count < 6 && !busy)
                                CodeCell(digit: digit, focused: isCellFocused)
                            }
                        }
                        .contentShape(Rectangle())
                        .onTapGesture {
                            otpFocused = true
                        }
                    }

                    Spacer().frame(height: 24)

                    if otpCooldownSec > 0 {
                        HStack(spacing: 4) {
                            Text("重新发送")
                                .font(Font(VocaFonts.inter(size: 14, weight: 500, opsz: 16)))
                                .foregroundStyle(Palette.text3)
                            Text(formatOtpCooldown(otpCooldownSec))
                                .font(Font(VocaFonts.mono(size: 14, weight: 500, tabularNumbers: true)))
                                .foregroundStyle(Palette.text2)
                        }
                    } else {
                        Button {
                            guard isOnline && !busy else { return }
                            onResend()
                        } label: {
                            Text(!isOnline ? "离线" : "重新发送")
                                .font(Font(VocaFonts.inter(size: 14, weight: 600, opsz: 16)))
                                .foregroundStyle((isOnline && !busy) ? Palette.lime : Palette.text4)
                        }
                        .buttonStyle(.plain)
                        .disabled(!isOnline || busy)
                    }
                }
                .padding(.horizontal, 24)

                Spacer()
            }
        }
        .onAppear {
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 120_000_000)
                otpFocused = true
            }
        }
    }
}

private struct CodeCell: View {
    let digit: String
    let focused: Bool
    @State private var caretBright = true

    var body: some View {
        let filled = !digit.isEmpty
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        let bg = filled ? Palette.s2 : Palette.s1
        let borderColor = focused ? Palette.lime : Palette.strokeSoft
        let borderWidth: CGFloat = focused ? 1.5 : 1.0

        ZStack {
            shape.fill(bg)
            if filled {
                Text(digit)
                    .vocaStyle(VocaType.monoLarge)
            } else if focused {
                Capsule()
                    .fill(Palette.lime.opacity(caretBright ? 1.0 : 0.15))
                    .frame(width: 2, height: 24)
                    .onAppear {
                        withAnimation(.easeInOut(duration: 0.55).repeatForever(autoreverses: true)) {
                            caretBright = false
                        }
                    }
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: 58)
        .overlay(shape.strokeBorder(borderColor, lineWidth: borderWidth))
        .clipShape(shape)
        .modifier(CodeCellGlow(active: focused))
    }
}

private struct CodeCellGlow: ViewModifier {
    let active: Bool

    func body(content: Content) -> some View {
        if active {
            content.nightGlow(color: Palette.lime, alpha: 0.25, radius: 14)
        } else {
            content
        }
    }
}

private func formatOtpCooldown(_ seconds: Int) -> String {
    let clamped = max(0, seconds)
    return String(format: "%d:%02d", clamped / 60, clamped % 60)
}
