import SwiftUI

private let ConsentRequiredNotice = "请先勾选用户协议与隐私政策"

/// 账号与托管额度动作集合。
public struct HostedActions {
    public let onSignInWithApple: () -> Void
    public let onSendOtp: (_ email: String) -> Void
    public let onVerifyOtp: (_ email: String, _ code: String) -> Void
    public let onToggleEnabled: (Bool) -> Void
    public let onSelectVoice: (String) -> Void
    public let onLogout: () -> Void
    public let onDeleteAccount: () -> Void

    public init(
        onSignInWithApple: @escaping () -> Void = {},
        onSendOtp: @escaping (_ email: String) -> Void = { _ in },
        onVerifyOtp: @escaping (_ email: String, _ code: String) -> Void = { _, _ in },
        onToggleEnabled: @escaping (Bool) -> Void = { _ in },
        onSelectVoice: @escaping (String) -> Void = { _ in },
        onLogout: @escaping () -> Void = {},
        onDeleteAccount: @escaping () -> Void = {}
    ) {
        self.onSignInWithApple = onSignInWithApple
        self.onSendOtp = onSendOtp
        self.onVerifyOtp = onVerifyOtp
        self.onToggleEnabled = onToggleEnabled
        self.onSelectVoice = onSelectVoice
        self.onLogout = onLogout
        self.onDeleteAccount = onDeleteAccount
    }
}

/// 设置页顶部账号卡（F4）：
/// - 未登录：单行「Voca 账号」+「登录 / 离线」，未接外部路由时原地展开 Apple 登录与邮箱验证码表单；
/// - 已登录：展示账号、青柠余额、「官方托管 / 自带密钥」两档切换，托管开启时就地展示音色胶囊。
public struct HostedCard: View {
    public let hosted: HostedSettings
    public let busy: Bool
    public let otpCooldownSec: Int
    public let isOnline: Bool
    public let actions: HostedActions
    public let overlay: OverlayController?
    public let onOpenLogin: (() -> Void)?
    public let onOpenTopup: (() -> Void)?
    public let onNotice: ((String) -> Void)?

    @State private var inlineSignInOpen = false
    @StateObject private var audition = VoiceAuditionPlayer()

    public init(
        hosted: HostedSettings,
        busy: Bool,
        otpCooldownSec: Int,
        isOnline: Bool,
        actions: HostedActions,
        overlay: OverlayController? = nil,
        onOpenLogin: (() -> Void)? = nil,
        onOpenTopup: (() -> Void)? = nil,
        onNotice: ((String) -> Void)? = nil
    ) {
        self.hosted = hosted
        self.busy = busy
        self.otpCooldownSec = otpCooldownSec
        self.isOnline = isOnline
        self.actions = actions
        self.overlay = overlay
        self.onOpenLogin = onOpenLogin
        self.onOpenTopup = onOpenTopup
        self.onNotice = onNotice
    }

    public var body: some View {
        NightCard {
            if !hosted.signedIn {
                VStack(alignment: .leading, spacing: 0) {
                    HStack(spacing: 10) {
                        Text("Voca 账号")
                            .font(Font(VocaFonts.inter(size: 15, weight: 600, opsz: 16)))
                            .foregroundStyle(Palette.text1)
                            .lineLimit(1)
                            .frame(maxWidth: .infinity, alignment: .leading)

                        NightButton(
                            label: !isOnline ? "离线" : "登录",
                            kind: .primary,
                            size: .medium,
                            enabled: isOnline && !busy
                        ) {
                            if let onOpenLogin {
                                onOpenLogin()
                            } else {
                                VocaMotion.withMotion(VocaMotion.popup) {
                                    inlineSignInOpen.toggle()
                                }
                            }
                        }
                    }

                    if inlineSignInOpen && onOpenLogin == nil {
                        Spacer().frame(height: 14)
                        InlineHostedSignIn(
                            initialEmail: hosted.email,
                            busy: busy,
                            otpCooldownSec: otpCooldownSec,
                            isOnline: isOnline,
                            actions: actions,
                            overlay: overlay,
                            onNotice: onNotice
                        )
                    }
                }
            } else {
                VStack(alignment: .leading, spacing: 12) {
                    HStack(spacing: 10) {
                        let accountTitle = hosted.email.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            ? "Apple 账号"
                            : hosted.email
                        Text(accountTitle)
                            .font(Font(VocaFonts.inter(size: 15, weight: 600, opsz: 16)))
                            .foregroundStyle(Palette.text1)
                            .lineLimit(1)
                            .truncationMode(.tail)
                            .frame(maxWidth: .infinity, alignment: .leading)

                        if !isOnline {
                            Text("离线")
                                .vocaStyle(VocaType.nightLabel.withColor(Palette.danger))
                                .lineLimit(1)
                        }

                        let balanceText = Text(formatNightCredits(hosted.credits))
                            .font(Font(VocaFonts.inter(size: 15, weight: 700, opsz: 16)))
                            .foregroundStyle(Palette.lime)
                            .lineLimit(1)

                        if let onOpenTopup {
                            Button(action: onOpenTopup) {
                                balanceText
                            }
                            .buttonStyle(.plain)
                        } else {
                            balanceText
                        }
                    }

                    NightSegmented(
                        leftLabel: "官方托管",
                        rightLabel: "自带密钥",
                        leftSelected: hosted.enabled,
                        onSelectLeft: { if !busy && !hosted.enabled { actions.onToggleEnabled(true) } },
                        onSelectRight: { if !busy && hosted.enabled { actions.onToggleEnabled(false) } }
                    )

                    if hosted.enabled {
                        let activeKey = VoiceAuditionPlayer.keyOf(vendorKey: "doubao", voiceId: hosted.resolvedVoice)
                        let playingCurrent = audition.activeKey == activeKey
                        VStack(alignment: .leading, spacing: 8) {
                            HStack {
                                Text("音色")
                                    .vocaStyle(VocaType.sectionLabel)
                                Spacer()
                                Button {
                                    audition.toggle(
                                        vendorKey: "doubao",
                                        voiceId: hosted.resolvedVoice,
                                        onNotice: onNotice
                                    )
                                } label: {
                                    HStack(spacing: 4) {
                                        FluentIconView(
                                            playingCurrent ? FluentIcons.stop : FluentIcons.speaker,
                                            size: 14,
                                            tint: playingCurrent ? Palette.lime : Palette.text2
                                        )
                                        Text(playingCurrent ? "停止" : "试听")
                                            .font(Font(VocaFonts.inter(size: 12, weight: 600, opsz: 16)))
                                            .foregroundStyle(playingCurrent ? Palette.lime : Palette.text2)
                                    }
                                }
                                .buttonStyle(.plain)
                            }
                            FlowLayout(horizontalSpacing: 8, verticalSpacing: 8) {
                                ForEach(HostedVoiceCatalog.voices) { voice in
                                    let selected = (voice.id == hosted.resolvedVoice)
                                    NightPill(
                                        label: voice.name,
                                        fill: selected ? Palette.lime : Palette.s2,
                                        contentColor: selected ? Palette.bg : Palette.text2,
                                        borderColor: selected ? nil : Palette.strokeSoft,
                                        height: 34,
                                        horizontalPadding: 12,
                                        icon: selected ? FluentIcons.check : nil,
                                        iconSize: 14,
                                        fontSize: 13,
                                        fontWeight: 600
                                    ) {
                                        if !busy {
                                            if audition.activeKey != nil { audition.stop() }
                                            actions.onSelectVoice(voice.id)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        .onChange(of: hosted.signedIn) { _, isNowSignedIn in
            if isNowSignedIn { inlineSignInOpen = false }
        }
        .onDisappear { audition.stop() }
    }
}

private struct InlineHostedSignIn: View {
    let initialEmail: String
    let busy: Bool
    let otpCooldownSec: Int
    let isOnline: Bool
    let actions: HostedActions
    let overlay: OverlayController?
    let onNotice: ((String) -> Void)?

    @State private var email: String
    @State private var code = ""
    @State private var agreed = false

    init(
        initialEmail: String,
        busy: Bool,
        otpCooldownSec: Int,
        isOnline: Bool,
        actions: HostedActions,
        overlay: OverlayController?,
        onNotice: ((String) -> Void)?
    ) {
        self.initialEmail = initialEmail
        self.busy = busy
        self.otpCooldownSec = otpCooldownSec
        self.isOnline = isOnline
        self.actions = actions
        self.overlay = overlay
        self.onNotice = onNotice
        self._email = State(initialValue: initialEmail)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            NightAppleSignInButton(
                size: .medium,
                enabled: isOnline,
                busy: busy
            ) {
                if !agreed {
                    onNotice?(ConsentRequiredNotice)
                } else {
                    actions.onSignInWithApple()
                }
            }

            HStack(spacing: 10) {
                NightDivider()
                Text("或邮箱登录")
                    .vocaStyle(VocaType.nightLabel.withColor(Palette.text4))
                    .fixedSize()
                NightDivider()
            }

            NightField(
                text: $email,
                placeholder: "邮箱",
                leadingIcon: FluentIcons.mail,
                keyboardType: .emailAddress,
                textContentType: .emailAddress
            )

            NightField(
                text: Binding(
                    get: { code },
                    set: { code = String($0.filter(\.isNumber).prefix(6)) }
                ),
                placeholder: "验证码",
                leadingIcon: FluentIcons.key,
                monospace: true,
                keyboardType: .numberPad,
                textContentType: .oneTimeCode
            )

            HStack(spacing: 8) {
                NightCheck(checked: agreed) { agreed.toggle() }
                HStack(spacing: 0) {
                    Text("同意 ")
                        .vocaStyle(VocaType.nightBody.copy(size: 13, color: Palette.text3))
                        .onTapGesture { agreed.toggle() }
                    Button {
                        overlay?.show(
                            .document(
                                .init(
                                    title: LegalContent.userAgreementTitle,
                                    body: LegalContent.userAgreementBody
                                )
                            )
                        )
                    } label: {
                        Text(LegalContent.userAgreementTitle)
                            .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                            .foregroundStyle(Palette.lime)
                    }
                    .buttonStyle(.plain)

                    Text(" 与 ")
                        .vocaStyle(VocaType.nightBody.copy(size: 13, color: Palette.text3))

                    Button {
                        overlay?.show(
                            .document(
                                .init(
                                    title: LegalContent.privacyPolicyTitle,
                                    body: LegalContent.privacyPolicyBody
                                )
                            )
                        )
                    } label: {
                        Text(LegalContent.privacyPolicyTitle)
                            .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                            .foregroundStyle(Palette.lime)
                    }
                    .buttonStyle(.plain)
                }
            }

            HStack(spacing: 10) {
                NightButton(
                    label: otpCooldownSec > 0 ? "\(otpCooldownSec)s" : "发送验证码",
                    kind: .secondary,
                    size: .medium,
                    enabled: !busy && isOnline && otpCooldownSec <= 0,
                    fullWidth: true
                ) {
                    if !agreed {
                        onNotice?(ConsentRequiredNotice)
                    } else {
                        actions.onSendOtp(email.trimmingCharacters(in: .whitespacesAndNewlines))
                    }
                }
                NightButton(
                    label: "登录",
                    kind: .primary,
                    size: .medium,
                    enabled: !busy && isOnline,
                    fullWidth: true
                ) {
                    if !agreed {
                        onNotice?(ConsentRequiredNotice)
                    } else {
                        actions.onVerifyOtp(email.trimmingCharacters(in: .whitespacesAndNewlines), code)
                    }
                }
            }
        }
    }
}
