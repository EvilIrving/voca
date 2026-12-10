import SwiftUI

private let HostedLockedNotice = "已启用托管服务，请先切回自带密钥"

/// F4 夜光设置页：顶部账号与模式卡、四组服务概览、陪练提示词与全局记忆、关于与账号退出/注销。
public struct SettingsScreen: View {
    public let settings: AppSettings
    public let providers: [ProviderLine]
    public let textProviders: [TextProvider]
    public let memory: String
    public let defaultPrompt: String
    public let defaultMemory: String
    public let hostedBusy: Bool
    public let hostedActions: HostedActions
    public let overlay: OverlayController?
    public let otpCooldownSec: Int
    public let isOnline: Bool
    public let memoryUpdatedAt: Int64
    public let probingGroup: ProviderGroup?
    public let onDismiss: () -> Void
    public let onUpdate: (@escaping (AppSettings) -> AppSettings) -> Void
    public let onUpdateMemory: (String) -> Void
    public let onLoadModels: (String) -> Void
    public let onOpenProviderDetail: ((ProviderGroup) -> Void)?
    public let onOpenEditor: ((NightEditorKind) -> Void)?
    public let onOpenLogin: (() -> Void)?
    public let onOpenTopup: (() -> Void)?
    public let onOpenFeedback: (() -> Void)?
    public let onUploadDiagLog: (() -> Void)?
    public let onCheckUpdate: (() -> Void)?
    public let onNotice: ((String) -> Void)?
    public let onProbeProvider: ((ProviderGroup) -> Void)?

    @State private var localProviderGroup: ProviderGroup?
    @State private var localEditorKind: NightEditorKind?

    public init(
        settings: AppSettings,
        providers: [ProviderLine],
        textProviders: [TextProvider] = TextProviderCatalog.all,
        memory: String = "",
        defaultPrompt: String = SeedContent.defaultPrompt,
        defaultMemory: String = SeedContent.defaultMemory,
        hostedBusy: Bool = false,
        hostedActions: HostedActions = HostedActions(),
        overlay: OverlayController? = nil,
        otpCooldownSec: Int = 0,
        isOnline: Bool = true,
        memoryUpdatedAt: Int64 = 0,
        probingGroup: ProviderGroup? = nil,
        onDismiss: @escaping () -> Void,
        onUpdate: @escaping (@escaping (AppSettings) -> AppSettings) -> Void = { _ in },
        onUpdateMemory: @escaping (String) -> Void = { _ in },
        onLoadModels: @escaping (String) -> Void = { _ in },
        onOpenProviderDetail: ((ProviderGroup) -> Void)? = nil,
        onOpenEditor: ((NightEditorKind) -> Void)? = nil,
        onOpenLogin: (() -> Void)? = nil,
        onOpenTopup: (() -> Void)? = nil,
        onOpenFeedback: (() -> Void)? = nil,
        onUploadDiagLog: (() -> Void)? = nil,
        onCheckUpdate: (() -> Void)? = nil,
        onNotice: ((String) -> Void)? = nil,
        onProbeProvider: ((ProviderGroup) -> Void)? = nil
    ) {
        self.settings = settings
        self.providers = providers
        self.textProviders = textProviders
        self.memory = memory
        self.defaultPrompt = defaultPrompt
        self.defaultMemory = defaultMemory
        self.hostedBusy = hostedBusy
        self.hostedActions = hostedActions
        self.overlay = overlay
        self.otpCooldownSec = otpCooldownSec
        self.isOnline = isOnline
        self.memoryUpdatedAt = memoryUpdatedAt
        self.probingGroup = probingGroup
        self.onDismiss = onDismiss
        self.onUpdate = onUpdate
        self.onUpdateMemory = onUpdateMemory
        self.onLoadModels = onLoadModels
        self.onOpenProviderDetail = onOpenProviderDetail
        self.onOpenEditor = onOpenEditor
        self.onOpenLogin = onOpenLogin
        self.onOpenTopup = onOpenTopup
        self.onOpenFeedback = onOpenFeedback
        self.onUploadDiagLog = onUploadDiagLog
        self.onCheckUpdate = onCheckUpdate
        self.onNotice = onNotice
        self.onProbeProvider = onProbeProvider
    }

    private var appVersionLabel: String {
        let short = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String
        let cleaned = short?.trimmingCharacters(in: .whitespacesAndNewlines)
        return "v\((cleaned?.isEmpty == false ? cleaned! : "1.0.0"))"
    }

    public var body: some View {
        let hostedActive = settings.hosted.ready
        let memoryTimestamp = formatMemoryTimestamp(updatedAtMs: memoryUpdatedAt)

        if onOpenProviderDetail == nil, let activeGroup = localProviderGroup {
            ProviderDetailScreen(
                group: activeGroup,
                settings: settings,
                textProviders: textProviders,
                probing: probingGroup == activeGroup,
                onDismiss: { localProviderGroup = nil },
                onUpdate: onUpdate,
                onLoadModels: onLoadModels,
                onProbe: { onProbeProvider?($0) },
                onNotice: { onNotice?($0) }
            )
        } else if onOpenEditor == nil, let activeEditor = localEditorKind {
            let isMemory = (activeEditor == .memory)
            NightTextEditorScreen(
                title: activeEditor.title,
                updatedAtLabel: isMemory ? memoryTimestamp : "",
                initialText: isMemory ? memory : settings.prompt,
                defaultText: isMemory ? defaultMemory : defaultPrompt,
                onDismiss: { localEditorKind = nil },
                onSave: { text in
                    if isMemory {
                        onUpdateMemory(text)
                    } else {
                        onUpdate { cur in
                            var copy = cur
                            copy.prompt = text
                            return copy
                        }
                    }
                    localEditorKind = nil
                }
            )
        } else {
            NightAmbientCanvas {
                VStack(spacing: 0) {
                    NightTopBar(kind: .back, title: "设置", onLeadingClick: onDismiss)

                    ScrollView(showsIndicators: false) {
                        VStack(alignment: .leading, spacing: 10) {
                            Spacer().frame(height: 2)

                            HostedCard(
                                hosted: settings.hosted,
                                busy: hostedBusy,
                                otpCooldownSec: otpCooldownSec,
                                isOnline: isOnline,
                                actions: hostedActions,
                                overlay: overlay,
                                onOpenLogin: onOpenLogin,
                                onOpenTopup: onOpenTopup,
                                onNotice: onNotice
                            )

                            Spacer().frame(height: 4)
                            SettingsSectionHeader(title: "服务", dimmed: hostedActive)
                            ProviderSummaryCard(
                                providers: providers,
                                hostedActive: hostedActive,
                                onHostedLocked: { onNotice?(HostedLockedNotice) },
                                onOpenGroup: { group in
                                    if let onOpenProviderDetail {
                                        onOpenProviderDetail(group)
                                    } else {
                                        localProviderGroup = group
                                    }
                                }
                            )

                            Spacer().frame(height: 4)
                            SettingsSectionHeader(title: "陪练")
                            NightCard(padding: 0) {
                                VStack(spacing: 0) {
                                    NightSettingRow(
                                        icon: FluentIcons.chats,
                                        label: "系统提示词",
                                        onTap: {
                                            if let onOpenEditor {
                                                onOpenEditor(.prompt)
                                            } else {
                                                localEditorKind = .prompt
                                            }
                                        }
                                    )
                                    NightSettingRow(
                                        icon: FluentIcons.brain,
                                        label: "全局记忆",
                                        value: memoryTimestamp,
                                        onTap: {
                                            if let onOpenEditor {
                                                onOpenEditor(.memory)
                                            } else {
                                                localEditorKind = .memory
                                            }
                                        }
                                    )
                                }
                                .padding(.vertical, 4)
                            }

                            Spacer().frame(height: 4)
                            SettingsSectionHeader(title: "关于")
                            NightCard(padding: 0) {
                                VStack(spacing: 0) {
                                    if let onOpenFeedback {
                                        NightSettingRow(
                                            icon: FluentIcons.edit,
                                            label: "意见反馈",
                                            onTap: onOpenFeedback
                                        )
                                    }
                                    if let onUploadDiagLog {
                                        NightSettingRow(
                                            icon: FluentIcons.cloud,
                                            label: "上传诊断日志",
                                            onTap: onUploadDiagLog
                                        )
                                    }
                                    NightSettingRow(
                                        icon: FluentIcons.sync,
                                        label: onCheckUpdate != nil ? "检查更新" : "版本",
                                        value: appVersionLabel,
                                        onTap: onCheckUpdate
                                    )
                                    NightSettingRow(
                                        icon: FluentIcons.book,
                                        label: LegalContent.userAgreementTitle,
                                        onTap: {
                                            overlay?.show(
                                                .document(
                                                    .init(
                                                        title: LegalContent.userAgreementTitle,
                                                        body: LegalContent.userAgreementBody
                                                    )
                                                )
                                            )
                                        }
                                    )
                                    NightSettingRow(
                                        icon: FluentIcons.shield,
                                        label: LegalContent.privacyPolicyTitle,
                                        onTap: {
                                            overlay?.show(
                                                .document(
                                                    .init(
                                                        title: LegalContent.privacyPolicyTitle,
                                                        body: LegalContent.privacyPolicyBody
                                                    )
                                                )
                                            )
                                        }
                                    )

                                    if settings.hosted.signedIn {
                                        NightDivider()
                                            .padding(.horizontal, 14)
                                            .padding(.vertical, 4)

                                        NightSettingRow(
                                            icon: FluentIcons.signout,
                                            label: "退出账号",
                                            enabled: !hostedBusy,
                                            onTap: hostedActions.onLogout
                                        )
                                        NightSettingRow(
                                            icon: FluentIcons.delete,
                                            label: "删除账号",
                                            danger: true,
                                            enabled: !hostedBusy,
                                            onTap: confirmDeleteAccount
                                        )
                                    }
                                }
                                .padding(.vertical, 4)
                            }

                            Spacer().frame(height: 24)
                        }
                        .padding(.horizontal, 20)
                    }
                }
            }
        }
    }

    private func confirmDeleteAccount() {
        let hosted = settings.hosted
        let emailPrefix = hosted.email.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? ""
            : "\(hosted.email)\n"
        let body = "\(emailPrefix)删除后剩余 \(hosted.credits) Credits 清零且不可恢复，本机对话与生词保留。若仍有活跃的 App Store 订阅，请另行前往系统设置取消。"

        if let overlay {
            overlay.show(
                .confirm(
                    .init(
                        title: "删除账号",
                        body: body,
                        confirmLabel: "删除",
                        destructive: true,
                        busy: hostedBusy,
                        onConfirm: {
                            overlay.dismiss()
                            hostedActions.onDeleteAccount()
                        }
                    )
                )
            )
        } else {
            hostedActions.onDeleteAccount()
        }
    }
}

private struct SettingsSectionHeader: View {
    let title: String
    var dimmed: Bool = false

    var body: some View {
        Text(title)
            .vocaStyle(VocaType.sectionLabel)
            .padding(.horizontal, 4)
            .opacity(dimmed ? SettingsDisabledAlpha : 1.0)
    }
}

private struct NightSettingRow: View {
    let icon: FluentIcon
    let label: String
    var value: String? = nil
    var danger: Bool = false
    var enabled: Bool = true
    var onTap: (() -> Void)? = nil

    var body: some View {
        let tileFill = danger ? Palette.dangerTint : Palette.s3
        let tileTint = danger ? Palette.danger : Palette.text2
        let labelColor = danger ? Palette.danger : Palette.text1

        let content = HStack(spacing: 12) {
            ZStack {
                Circle().fill(tileFill)
                FluentIconView(icon, size: 18, tint: tileTint)
            }
            .frame(width: 36, height: 36)

            Text(label)
                .font(Font(VocaFonts.inter(size: 15, weight: 500, opsz: 16)))
                .foregroundStyle(labelColor)
                .lineLimit(1)
                .truncationMode(.tail)
                .frame(maxWidth: .infinity, alignment: .leading)

            if let value, !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Text(value)
                    .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                    .foregroundStyle(Palette.text3)
                    .lineLimit(1)
                    .truncationMode(.tail)
            }

            if onTap != nil && !danger {
                FluentIconView(FluentIcons.chevR, size: 18, tint: Palette.text4)
            }
        }
        .padding(.horizontal, 14)
        .frame(maxWidth: .infinity)
        .frame(height: 56)
        .opacity(enabled ? 1.0 : 0.45)
        .contentShape(Rectangle())

        if let onTap {
            Button {
                guard enabled else { return }
                onTap()
            } label: {
                content
            }
            .buttonStyle(.plain)
            .disabled(!enabled)
        } else {
            content
        }
    }
}

// MARK: - F6 全屏文本编辑器（系统提示词 / 全局记忆）

public struct NightTextEditorScreen: View {
    public let title: String
    public let updatedAtLabel: String
    public let initialText: String
    public let defaultText: String
    public let onDismiss: () -> Void
    public let onSave: (String) -> Void

    @State private var text: String

    public init(
        title: String,
        updatedAtLabel: String = "",
        initialText: String,
        defaultText: String,
        onDismiss: @escaping () -> Void,
        onSave: @escaping (String) -> Void
    ) {
        self.title = title
        self.updatedAtLabel = updatedAtLabel
        self.initialText = initialText
        self.defaultText = defaultText
        self.onDismiss = onDismiss
        self.onSave = onSave
        self._text = State(initialValue: initialText)
    }

    public var body: some View {
        let editorShape = RoundedRectangle(cornerRadius: 24, style: .continuous)

        NightAmbientCanvas {
            VStack(spacing: 0) {
                NightTopBar(kind: .back, title: title, onLeadingClick: onDismiss)

                VStack(alignment: .leading, spacing: 0) {
                    if !updatedAtLabel.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text(updatedAtLabel)
                            .font(Font(VocaFonts.inter(size: 12, weight: 500, opsz: 16)))
                            .foregroundStyle(Palette.text3)
                            .padding(.leading, 4)
                            .padding(.bottom, 10)
                    } else {
                        Spacer().frame(height: 6)
                    }

                    TextEditor(text: $text)
                        .font(Font(VocaFonts.inter(size: 15, weight: 400, opsz: 16)))
                        .lineSpacing(6)
                        .foregroundStyle(Palette.text2)
                        .tint(Palette.lime)
                        .scrollContentBackground(.hidden)
                        .padding(14)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(editorShape.fill(Palette.s1))
                        .overlay(editorShape.strokeBorder(Palette.lime.opacity(0.50), lineWidth: 1))
                        .clipShape(editorShape)
                }
                .padding(.horizontal, 20)
                .frame(maxHeight: .infinity)

                HStack(spacing: 10) {
                    NightButton(
                        label: "恢复默认",
                        kind: .secondary,
                        size: .medium,
                        fullWidth: true
                    ) {
                        text = defaultText
                    }
                    NightButton(
                        label: "保存",
                        kind: .primary,
                        size: .medium,
                        fullWidth: true
                    ) {
                        onSave(text)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
            }
        }
    }
}
