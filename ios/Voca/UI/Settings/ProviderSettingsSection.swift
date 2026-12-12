import SwiftUI

public let SettingsDisabledAlpha: Double = 0.40

public extension ProviderGroup {
    var displayTitle: String {
        switch self {
        case .asr: return "语音识别"
        case .text: return "对话与分析"
        case .tts: return "语音合成"
        case .assessor: return "发音评测"
        }
    }

    var displayIcon: FluentIcon {
        switch self {
        case .asr: return FluentIcons.mic
        case .text: return FluentIcons.brain
        case .tts: return FluentIcons.speaker
        case .assessor: return FluentIcons.sparkle
        }
    }
}

private extension AsrVendor {
    var shortLabel: String {
        label.replacingOccurrences(of: "语音识别", with: "")
    }
}

private extension TtsVendor {
    var shortLabel: String {
        label.replacingOccurrences(of: "语音合成", with: "")
    }
}

private extension AssessorProvider {
    var shortLabel: String {
        switch self {
        case .none: return label
        case .azure: return "微软 Azure"
        case .tencent: return "腾讯智聆"
        case .xfyun: return "讯飞"
        }
    }
}

private extension TextProvider {
    var shortLabel: String {
        label.replacingOccurrences(of: "端点", with: "")
    }
}

// MARK: - F4 四组自带密钥服务概览卡

public struct ProviderSummaryCard: View {
    public let providers: [ProviderLine]
    public let hostedActive: Bool
    public let onHostedLocked: () -> Void
    public let onOpenGroup: (ProviderGroup) -> Void

    public init(
        providers: [ProviderLine],
        hostedActive: Bool,
        onHostedLocked: @escaping () -> Void,
        onOpenGroup: @escaping (ProviderGroup) -> Void
    ) {
        self.providers = providers
        self.hostedActive = hostedActive
        self.onHostedLocked = onHostedLocked
        self.onOpenGroup = onOpenGroup
    }

    public var body: some View {
        let byGroup = Dictionary(grouping: providers, by: \.group)

        NightCard(padding: 0) {
            VStack(spacing: 0) {
                ForEach(ProviderGroup.allCases, id: \.self) { group in
                    let lines = byGroup[group] ?? []
                    let activeLine = lines.first(where: { $0.active && $0.configured })
                        ?? lines.first(where: \.configured)
                    let ready = activeLine != nil
                    let summary: String = {
                        guard let activeLine else { return UnpickedLabel }
                        let shortName = activeLine.name
                            .replacingOccurrences(of: "语音识别", with: "")
                            .replacingOccurrences(of: "语音合成", with: "")
                            .replacingOccurrences(of: "端点", with: "")
                        let detail = activeLine.detail.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !detail.isEmpty && detail != UnpickedLabel {
                            return "\(shortName) · \(detail)"
                        }
                        return shortName
                    }()

                    NightProviderSummaryRow(
                        icon: group.displayIcon,
                        groupTitle: group.displayTitle,
                        value: summary,
                        ready: ready
                    ) {
                        if hostedActive {
                            onHostedLocked()
                        } else {
                            onOpenGroup(group)
                        }
                    }
                }
            }
            .padding(.vertical, 4)
        }
        .opacity(hostedActive ? SettingsDisabledAlpha : 1.0)
    }
}

private struct NightProviderSummaryRow: View {
    let icon: FluentIcon
    let groupTitle: String
    let value: String
    let ready: Bool
    let onTap: () -> Void

    var body: some View {
        Button(action: onTap) {
            HStack(spacing: 12) {
                ZStack {
                    Circle().fill(ready ? Palette.limeTint : Palette.s3)
                    FluentIconView(icon, size: 20, tint: ready ? Palette.lime : Palette.text3)
                }
                .frame(width: 40, height: 40)

                VStack(alignment: .leading, spacing: 2) {
                    Text(groupTitle)
                        .font(Font(VocaFonts.inter(size: 15, weight: 600, opsz: 16)))
                        .foregroundStyle(Palette.text1)
                        .lineLimit(1)
                    Text(value)
                        .vocaStyle(VocaType.mono.withColor(Palette.text3))
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                HStack(spacing: 6) {
                    Circle()
                        .fill(ready ? Palette.lime : Palette.text4)
                        .frame(width: 6, height: 6)
                        .modifier(ProviderDotGlow(active: ready))
                    Text(ready ? "已配置" : "未配置")
                        .font(Font(VocaFonts.inter(size: 12, weight: 500, opsz: 16)))
                        .foregroundStyle(Palette.text3)
                        .lineLimit(1)
                }
            }
            .padding(.horizontal, 14)
            .frame(maxWidth: .infinity)
            .frame(height: 64)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

private struct ProviderDotGlow: ViewModifier {
    let active: Bool

    func body(content: Content) -> some View {
        if active {
            content.nightGlow(color: Palette.lime, alpha: 0.70, radius: 6)
        } else {
            content
        }
    }
}

// MARK: - F5 四组服务详情页

public struct ProviderDetailScreen: View {
    public let group: ProviderGroup
    public let settings: AppSettings
    public let textProviders: [TextProvider]
    public let probing: Bool
    public let onDismiss: () -> Void
    public let onUpdate: (@escaping (AppSettings) -> AppSettings) -> Void
    public let onLoadModels: (String) -> Void
    public let onProbe: (ProviderGroup) -> Void
    public let onNotice: (String) -> Void

    public init(
        group: ProviderGroup,
        settings: AppSettings,
        textProviders: [TextProvider] = TextProviderCatalog.all,
        probing: Bool = false,
        onDismiss: @escaping () -> Void,
        onUpdate: @escaping (@escaping (AppSettings) -> AppSettings) -> Void,
        onLoadModels: @escaping (String) -> Void = { _ in },
        onProbe: @escaping (ProviderGroup) -> Void = { _ in },
        onNotice: @escaping (String) -> Void = { _ in }
    ) {
        self.group = group
        self.settings = settings
        self.textProviders = textProviders.isEmpty ? TextProviderCatalog.all : textProviders
        self.probing = probing
        self.onDismiss = onDismiss
        self.onUpdate = onUpdate
        self.onLoadModels = onLoadModels
        self.onProbe = onProbe
        self.onNotice = onNotice
    }

    public var body: some View {
        switch group {
        case .asr:
            AsrDetailView(
                settings: settings,
                probing: probing,
                onDismiss: onDismiss,
                onUpdate: onUpdate,
                onProbe: { onProbe(.asr) },
                onNotice: onNotice
            )
        case .text:
            TextDetailView(
                settings: settings,
                textProviders: textProviders,
                probing: probing,
                onDismiss: onDismiss,
                onUpdate: onUpdate,
                onLoadModels: onLoadModels,
                onProbe: { onProbe(.text) },
                onNotice: onNotice
            )
        case .tts:
            TtsDetailView(
                settings: settings,
                probing: probing,
                onDismiss: onDismiss,
                onUpdate: onUpdate,
                onProbe: { onProbe(.tts) },
                onNotice: onNotice
            )
        case .assessor:
            AssessorDetailView(
                settings: settings,
                probing: probing,
                onDismiss: onDismiss,
                onUpdate: onUpdate,
                onProbe: { onProbe(.assessor) },
                onNotice: onNotice
            )
        }
    }
}

// MARK: - 语音识别详情

private struct AsrDetailView: View {
    let settings: AppSettings
    let probing: Bool
    let onDismiss: () -> Void
    let onUpdate: (@escaping (AppSettings) -> AppSettings) -> Void
    let onProbe: () -> Void
    let onNotice: (String) -> Void

    @State private var selected: AsrVendor
    @State private var drafts: [String: String]

    init(
        settings: AppSettings,
        probing: Bool,
        onDismiss: @escaping () -> Void,
        onUpdate: @escaping (@escaping (AppSettings) -> AppSettings) -> Void,
        onProbe: @escaping () -> Void,
        onNotice: @escaping (String) -> Void
    ) {
        self.settings = settings
        self.probing = probing
        self.onDismiss = onDismiss
        self.onUpdate = onUpdate
        self.onProbe = onProbe
        self.onNotice = onNotice
        let initial = settings.asr.provider ?? AsrVendor.allCases[0]
        self._selected = State(initialValue: initial)
        self._drafts = State(initialValue: initial.readFields(settings.asr))
    }

    private func persist() -> Bool {
        let next = settings.asr.apply(selected, values: drafts)
        guard next.ready(selected) else { return false }
        let vendor = selected
        let values = drafts
        onUpdate { cur in
            var copy = cur
            copy.asr = cur.asr.apply(vendor, values: values)
            return copy
        }
        return true
    }

    var body: some View {
        let configured = settings.asr.ready(selected)

        ProviderDetailScaffold(
            title: ProviderGroup.asr.displayTitle,
            probing: probing,
            onDismiss: onDismiss,
            onProbe: {
                if persist() { onProbe() } else { onNotice("请先填写完整凭据") }
            },
            onSave: {
                if persist() {
                    onNotice("已保存")
                    onDismiss()
                } else {
                    onNotice("请先填写完整凭据")
                }
            }
        ) {
            FlowLayout(horizontalSpacing: 8, verticalSpacing: 8) {
                ForEach(AsrVendor.allCases, id: \.self) { vendor in
                    ProviderChoicePill(label: vendor.shortLabel, selected: vendor == selected) {
                        selected = vendor
                        drafts = vendor.readFields(settings.asr)
                    }
                }
            }

            ForEach(selected.fields) { field in
                NightField(
                    text: Binding(
                        get: { drafts[field.key] ?? "" },
                        set: { drafts[field.key] = $0 }
                    ),
                    placeholder: field.label,
                    leadingIcon: FluentIcons.key,
                    monospace: true,
                    isSecure: field.secret
                )
            }

            Text("模型").vocaStyle(VocaType.sectionLabel)
            NightCard(padding: 6) {
                SelectionListRow(
                    primary: selected.defaultModel,
                    secondary: selected.label,
                    selected: true,
                    monospacePrimary: true,
                    onTap: {}
                )
            }

            if configured {
                NightButton(
                    label: "清除配置",
                    kind: .danger,
                    size: .medium,
                    icon: FluentIcons.delete,
                    fullWidth: true
                ) {
                    let vendor = selected
                    onUpdate { cur in
                        var copy = cur
                        copy.asr = cur.asr.cleared(vendor)
                        return copy
                    }
                    drafts = [:]
                    onNotice("已清除配置")
                }
            }
        }
    }
}

// MARK: - 对话与分析详情

private struct TextDetailView: View {
    let settings: AppSettings
    let textProviders: [TextProvider]
    let probing: Bool
    let onDismiss: () -> Void
    let onUpdate: (@escaping (AppSettings) -> AppSettings) -> Void
    let onLoadModels: (String) -> Void
    let onProbe: () -> Void
    let onNotice: (String) -> Void

    @State private var selectedId: String
    @State private var apiKey = ""
    @State private var endpoint = ""
    @State private var model = ""
    @State private var authKind: AuthKind = .bearer
    @State private var authName = ""
    @State private var authPrefix = ""
    @State private var thinkingEnabled: Bool
    @State private var modelMenuOpen = false

    init(
        settings: AppSettings,
        textProviders: [TextProvider],
        probing: Bool,
        onDismiss: @escaping () -> Void,
        onUpdate: @escaping (@escaping (AppSettings) -> AppSettings) -> Void,
        onLoadModels: @escaping (String) -> Void,
        onProbe: @escaping () -> Void,
        onNotice: @escaping (String) -> Void
    ) {
        self.settings = settings
        self.textProviders = textProviders
        self.probing = probing
        self.onDismiss = onDismiss
        self.onUpdate = onUpdate
        self.onLoadModels = onLoadModels
        self.onProbe = onProbe
        self.onNotice = onNotice

        let initialProvider = textProviders.first(where: { $0.id == settings.analysis.provider }) ?? textProviders[0]
        let own = settings.analysis.of(initialProvider.id)
        self._selectedId = State(initialValue: initialProvider.id)
        self._apiKey = State(initialValue: own.apiKey)
        self._endpoint = State(initialValue: own.endpoint)
        self._model = State(initialValue: own.model)
        self._authKind = State(initialValue: own.authKind ?? initialProvider.auth.kind)
        self._authName = State(initialValue: own.authName.isEmpty ? initialProvider.auth.name : own.authName)
        self._authPrefix = State(initialValue: own.authPrefix.isEmpty ? initialProvider.auth.prefix : own.authPrefix)
        self._thinkingEnabled = State(initialValue: settings.analysis.thinking)
    }

    private var provider: TextProvider {
        textProviders.first(where: { $0.id == selectedId }) ?? textProviders[0]
    }

    private func loadDrafts(for target: TextProvider) {
        let own = settings.analysis.of(target.id)
        apiKey = own.apiKey
        endpoint = own.endpoint
        model = own.model
        authKind = own.authKind ?? target.auth.kind
        authName = own.authName.isEmpty ? target.auth.name : own.authName
        authPrefix = own.authPrefix.isEmpty ? target.auth.prefix : own.authPrefix
    }

    private func persist() -> Bool {
        let trimmedKey = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedKey.isEmpty else { return false }
        if provider.custom && endpoint.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return false
        }
        let target = provider
        let nextModel = model
        let nextEndpoint = endpoint
        let nextKind = authKind
        let nextName = authName
        let nextPrefix = authPrefix
        let nextThinking = thinkingEnabled
        onUpdate { cur in
            var updated = cur.withAnalysisCredentials(
                provider: target,
                apiKey: trimmedKey,
                model: nextModel,
                endpoint: nextEndpoint,
                authKind: nextKind,
                authName: nextName,
                authPrefix: nextPrefix
            )
            updated.analysis.thinking = nextThinking
            return updated
        }
        return true
    }

    var body: some View {
        let current = provider
        let configured = settings.analysis.of(current.id).ready

        ZStack {
            ProviderDetailScaffold(
                title: ProviderGroup.text.displayTitle,
                probing: probing,
                onDismiss: onDismiss,
                onProbe: {
                    if persist() { onProbe() } else { onNotice("请先填写完整凭据") }
                },
                onSave: {
                    if persist() {
                        onNotice("已保存")
                        onDismiss()
                    } else {
                        onNotice("请先填写完整凭据")
                    }
                }
            ) {
                FlowLayout(horizontalSpacing: 8, verticalSpacing: 8) {
                    ForEach(textProviders) { item in
                        ProviderChoicePill(label: item.shortLabel, selected: item.id == current.id) {
                            selectedId = item.id
                            loadDrafts(for: item)
                            if !item.custom { onLoadModels(item.id) }
                        }
                    }
                }

                if current.custom {
                    NightField(
                        text: $endpoint,
                        placeholder: "端点",
                        leadingIcon: FluentIcons.globe,
                        monospace: true,
                        keyboardType: .URL
                    )
                }

                NightField(
                    text: $apiKey,
                    placeholder: "密钥",
                    leadingIcon: FluentIcons.key,
                    monospace: true,
                    isSecure: true
                )

                // 深度思考开关
                NightCard(radius: 20, padding: 14) {
                    HStack {
                        Text("深度思考")
                            .font(Font(VocaFonts.inter(size: 15, weight: 500, opsz: 16)))
                            .foregroundStyle(Palette.text1)
                        Spacer()
                        NightSwitch(checked: thinkingEnabled) { next in
                            thinkingEnabled = next
                            onUpdate { cur in
                                var copy = cur
                                copy.analysis.thinking = next
                                return copy
                            }
                        }
                    }
                }

                if current.custom {
                    NightField(
                        text: $model,
                        placeholder: "模型",
                        leadingIcon: FluentIcons.brain,
                        monospace: true
                    )

                    FlowLayout(horizontalSpacing: 8, verticalSpacing: 8) {
                        ForEach(AuthKind.allCases, id: \.self) { kind in
                            ProviderChoicePill(label: kind.displayLabel, selected: kind == authKind) {
                                authKind = kind
                            }
                        }
                    }

                    if authKind != .bearer {
                        NightField(
                            text: $authName,
                            placeholder: authKind == .header ? "请求头" : "查询参数",
                            leadingIcon: FluentIcons.key,
                            monospace: true
                        )
                    }
                    if authKind == .header {
                        NightField(
                            text: $authPrefix,
                            placeholder: "前缀",
                            leadingIcon: FluentIcons.key,
                            monospace: true
                        )
                    }
                } else {
                    HStack {
                        Text("模型").vocaStyle(VocaType.sectionLabel)
                        Spacer()
                        if !current.models.isEmpty {
                            Button {
                                modelMenuOpen = true
                            } label: {
                                Text("全部模型")
                                    .font(Font(VocaFonts.inter(size: 12, weight: 600, opsz: 16)))
                                    .foregroundStyle(Palette.text2)
                            }
                            .buttonStyle(.plain)
                        }
                        Button {
                            onLoadModels(current.id)
                        } label: {
                            HStack(spacing: 4) {
                                FluentIconView(FluentIcons.sync, size: 13, tint: Palette.lime)
                                Text("刷新模型")
                                    .font(Font(VocaFonts.inter(size: 12, weight: 600, opsz: 16)))
                                    .foregroundStyle(Palette.lime)
                            }
                        }
                        .buttonStyle(.plain)
                    }

                    if !current.models.isEmpty {
                        NightCard(padding: 6) {
                            VStack(spacing: 4) {
                                ForEach(current.models) { item in
                                    SelectionListRow(
                                        primary: item.id,
                                        secondary: compactModelMeta(item),
                                        selected: item.id == model,
                                        monospacePrimary: true
                                    ) {
                                        model = item.id
                                    }
                                }
                            }
                        }
                    }
                }

                if configured {
                    NightButton(
                        label: "清除配置",
                        kind: .danger,
                        size: .medium,
                        icon: FluentIcons.delete,
                        fullWidth: true
                    ) {
                        let pid = current.id
                        onUpdate { cur in
                            var copy = cur
                            copy.analysis = cur.analysis.cleared(pid)
                            return copy
                        }
                        apiKey = ""
                        endpoint = ""
                        model = ""
                        onNotice("已清除配置")
                    }
                }
            }

            VocaBottomSheetOverlay(
                value: modelMenuOpen ? modelChoices(provider: current, selected: model) : nil,
                onDismiss: { modelMenuOpen = false }
            ) { spec in
                ModelMenuSheet(
                    title: "选择模型",
                    spec: spec,
                    monospaceLabels: true,
                    onPick: { picked in
                        model = picked
                        modelMenuOpen = false
                    },
                    onDismiss: { modelMenuOpen = false }
                )
            }
        }
        .onAppear {
            if !current.custom { onLoadModels(current.id) }
        }
    }
}

// MARK: - 语音合成详情

private struct TtsDetailView: View {
    let settings: AppSettings
    let probing: Bool
    let onDismiss: () -> Void
    let onUpdate: (@escaping (AppSettings) -> AppSettings) -> Void
    let onProbe: () -> Void
    let onNotice: (String) -> Void

    @State private var selected: TtsVendor
    @State private var drafts: [String: String]
    @State private var selectedVoice: String
    @StateObject private var audition = VoiceAuditionPlayer()

    init(
        settings: AppSettings,
        probing: Bool,
        onDismiss: @escaping () -> Void,
        onUpdate: @escaping (@escaping (AppSettings) -> AppSettings) -> Void,
        onProbe: @escaping () -> Void,
        onNotice: @escaping (String) -> Void
    ) {
        self.settings = settings
        self.probing = probing
        self.onDismiss = onDismiss
        self.onUpdate = onUpdate
        self.onProbe = onProbe
        self.onNotice = onNotice
        let initial = settings.tts.provider ?? TtsVendor.allCases[0]
        self._selected = State(initialValue: initial)
        self._drafts = State(initialValue: initial.readFields(settings.tts))
        self._selectedVoice = State(initialValue: currentVoice(tts: settings.tts, vendor: initial))
    }

    private func persist() -> Bool {
        let next = settings.tts.apply(selected, values: drafts, voice: selectedVoice)
        guard next.ready(selected) else { return false }
        let vendor = selected
        let values = drafts
        let voice = selectedVoice
        onUpdate { cur in
            var copy = cur
            copy.tts = cur.tts.apply(vendor, values: values, voice: voice)
            return copy
        }
        return true
    }

    var body: some View {
        let voices = TtsVoiceCatalog.voices(selected)
        let configured = settings.tts.ready(selected)

        ProviderDetailScaffold(
            title: ProviderGroup.tts.displayTitle,
            probing: probing,
            onDismiss: onDismiss,
            onProbe: {
                if persist() { onProbe() } else { onNotice("请先填写完整凭据") }
            },
            onSave: {
                if persist() {
                    onNotice("已保存")
                    onDismiss()
                } else {
                    onNotice("请先填写完整凭据")
                }
            }
        ) {
            FlowLayout(horizontalSpacing: 8, verticalSpacing: 8) {
                ForEach(TtsVendor.allCases, id: \.self) { vendor in
                    ProviderChoicePill(label: vendor.shortLabel, selected: vendor == selected) {
                        audition.stop()
                        selected = vendor
                        drafts = vendor.readFields(settings.tts)
                        selectedVoice = currentVoice(tts: settings.tts, vendor: vendor)
                    }
                }
            }

            ForEach(selected.fields) { field in
                NightField(
                    text: Binding(
                        get: { drafts[field.key] ?? "" },
                        set: { drafts[field.key] = $0 }
                    ),
                    placeholder: field.label,
                    leadingIcon: FluentIcons.key,
                    monospace: true,
                    isSecure: field.secret
                )
            }

            Text("音色").vocaStyle(VocaType.sectionLabel)
            NightCard(padding: 6) {
                VStack(spacing: 4) {
                    ForEach(voices) { voice in
                        let key = VoiceAuditionPlayer.keyOf(vendorKey: selected.key, voiceId: voice.id)
                        let active = audition.activeKey == key
                        let loading = active && audition.loading
                        SelectionListRow(
                            primary: voice.name,
                            secondary: voice.style.isEmpty ? nil : voice.style,
                            selected: voice.id == selectedVoice,
                            monospacePrimary: false,
                            onTap: { selectedVoice = voice.id },
                            trailing: {
                                Button {
                                    let candidate = settings.tts.apply(selected, values: drafts, voice: voice.id)
                                    let fallback = candidate.ready(selected) ? candidate : nil
                                    audition.toggle(
                                        vendorKey: selected.key,
                                        voiceId: voice.id,
                                        fallbackSettings: fallback,
                                        onNotice: onNotice
                                    )
                                } label: {
                                    FluentIconView(
                                        active ? FluentIcons.stop : FluentIcons.speaker,
                                        size: 18,
                                        tint: loading ? Palette.text3 : (active ? Palette.lime : Palette.text2)
                                    )
                                    .frame(width: 34, height: 34)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityLabel(active ? "停止试听" : "试听")
                            }
                        )
                    }
                }
            }

            if configured {
                NightButton(
                    label: "清除配置",
                    kind: .danger,
                    size: .medium,
                    icon: FluentIcons.delete,
                    fullWidth: true
                ) {
                    let vendor = selected
                    onUpdate { cur in
                        var copy = cur
                        copy.tts = cur.tts.cleared(vendor)
                        return copy
                    }
                    drafts = [:]
                    onNotice("已清除配置")
                }
            }
        }
        .onDisappear { audition.stop() }
    }
}

// MARK: - 发音评测详情（含「未选择」）

private struct AssessorDetailView: View {
    let settings: AppSettings
    let probing: Bool
    let onDismiss: () -> Void
    let onUpdate: (@escaping (AppSettings) -> AppSettings) -> Void
    let onProbe: () -> Void
    let onNotice: (String) -> Void

    @State private var selected: AssessorProvider
    @State private var drafts: [String: String]

    init(
        settings: AppSettings,
        probing: Bool,
        onDismiss: @escaping () -> Void,
        onUpdate: @escaping (@escaping (AppSettings) -> AppSettings) -> Void,
        onProbe: @escaping () -> Void,
        onNotice: @escaping (String) -> Void
    ) {
        self.settings = settings
        self.probing = probing
        self.onDismiss = onDismiss
        self.onUpdate = onUpdate
        self.onProbe = onProbe
        self.onNotice = onNotice
        let initial = settings.assessor.resolvedProvider
        self._selected = State(initialValue: initial)
        self._drafts = State(initialValue: Self.readFields(for: initial, from: settings.assessor))
    }

    private static func readFields(for vendor: AssessorProvider, from assessor: AssessorSettings) -> [String: String] {
        var map: [String: String] = [:]
        for field in vendor.fields {
            map[field.key] = field.read(assessor)
        }
        return map
    }

    private func persist() -> Bool {
        if selected == .none {
            onUpdate { cur in
                var copy = cur
                copy.assessor.provider = .none
                return copy
            }
            return true
        }
        let next = settings.assessor.apply(selected, values: drafts)
        guard next.ready(selected) else { return false }
        let vendor = selected
        let values = drafts
        onUpdate { cur in
            var copy = cur
            copy.assessor = cur.assessor.apply(vendor, values: values)
            return copy
        }
        return true
    }

    var body: some View {
        let configured = selected != .none && settings.assessor.ready(selected)

        ProviderDetailScaffold(
            title: ProviderGroup.assessor.displayTitle,
            probing: probing,
            probeEnabled: selected != .none,
            onDismiss: onDismiss,
            onProbe: {
                if persist() { onProbe() } else { onNotice("请先填写完整凭据") }
            },
            onSave: {
                if persist() {
                    onNotice("已保存")
                    onDismiss()
                } else {
                    onNotice("请先填写完整凭据")
                }
            }
        ) {
            FlowLayout(horizontalSpacing: 8, verticalSpacing: 8) {
                ForEach(AssessorProvider.allCases, id: \.self) { vendor in
                    ProviderChoicePill(label: vendor.shortLabel, selected: vendor == selected) {
                        selected = vendor
                        drafts = Self.readFields(for: vendor, from: settings.assessor)
                    }
                }
            }

            ForEach(selected.fields) { field in
                NightField(
                    text: Binding(
                        get: { drafts[field.key] ?? "" },
                        set: { drafts[field.key] = $0 }
                    ),
                    placeholder: field.label,
                    leadingIcon: FluentIcons.key,
                    monospace: true,
                    isSecure: field.secret
                )
            }

            if configured {
                NightButton(
                    label: "清除配置",
                    kind: .danger,
                    size: .medium,
                    icon: FluentIcons.delete,
                    fullWidth: true
                ) {
                    let vendor = selected
                    onUpdate { cur in
                        var copy = cur
                        copy.assessor = cur.assessor.cleared(vendor)
                        return copy
                    }
                    drafts = [:]
                    onNotice("已清除配置")
                }
            }
        }
    }
}

// MARK: - 共享骨架与列表行

private struct ProviderDetailScaffold<Content: View>: View {
    let title: String
    let probing: Bool
    var probeEnabled: Bool = true
    let onDismiss: () -> Void
    let onProbe: () -> Void
    let onSave: () -> Void
    @ViewBuilder let content: () -> Content

    var body: some View {
        NightAmbientCanvas {
            VStack(spacing: 0) {
                NightTopBar(kind: .back, title: title, onLeadingClick: onDismiss)

                ScrollView(showsIndicators: false) {
                    VStack(alignment: .leading, spacing: 14) {
                        Spacer().frame(height: 2)
                        content()
                        Spacer().frame(height: 12)
                    }
                    .padding(.horizontal, 20)
                }

                HStack(spacing: 10) {
                    NightButton(
                        label: probing ? "测试中" : "测试连接",
                        kind: .secondary,
                        size: .large,
                        icon: FluentIcons.plug,
                        enabled: !probing && probeEnabled,
                        busy: probing,
                        fullWidth: true,
                        action: onProbe
                    )
                    NightButton(
                        label: "保存",
                        kind: .primary,
                        size: .large,
                        fullWidth: true,
                        action: onSave
                    )
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
            }
        }
    }
}

private struct ProviderChoicePill: View {
    let label: String
    let selected: Bool
    let onTap: () -> Void

    var body: some View {
        NightPill(
            label: label,
            fill: selected ? Palette.lime : Palette.s1,
            contentColor: selected ? Palette.bg : Palette.text2,
            borderColor: selected ? nil : Palette.strokeSoft,
            height: 36,
            horizontalPadding: 14,
            icon: selected ? FluentIcons.check : nil,
            iconSize: 14,
            fontSize: 13,
            fontWeight: 600,
            onTap: onTap
        )
    }
}

private struct SelectionListRow<Trailing: View>: View {
    let primary: String
    let secondary: String?
    let selected: Bool
    let monospacePrimary: Bool
    let onTap: () -> Void
    @ViewBuilder let trailing: () -> Trailing

    init(
        primary: String,
        secondary: String?,
        selected: Bool,
        monospacePrimary: Bool,
        onTap: @escaping () -> Void,
        @ViewBuilder trailing: @escaping () -> Trailing
    ) {
        self.primary = primary
        self.secondary = secondary
        self.selected = selected
        self.monospacePrimary = monospacePrimary
        self.onTap = onTap
        self.trailing = trailing
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
        let primaryFont = monospacePrimary
            ? Font(VocaFonts.mono(size: 14, weight: 500, tabularNumbers: true))
            : Font(VocaFonts.inter(size: 14, weight: 500, opsz: 16))

        HStack(spacing: 6) {
            Button(action: onTap) {
                HStack(spacing: 10) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(primary)
                            .font(primaryFont)
                            .foregroundStyle(selected ? Palette.lime : Palette.text1)
                            .lineLimit(1)
                            .truncationMode(.tail)
                        if let secondary, !secondary.isEmpty {
                            Text(secondary)
                                .font(Font(VocaFonts.inter(size: 11, weight: 500, opsz: 16)))
                                .foregroundStyle(Palette.text3)
                                .lineLimit(1)
                                .truncationMode(.tail)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)

                    if selected {
                        FluentIconView(FluentIcons.check, size: 18, tint: Palette.lime)
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            trailing()
        }
        .padding(.horizontal, 12)
        .frame(maxWidth: .infinity)
        .frame(height: 56)
        .background(shape.fill(selected ? Palette.lime.opacity(0.10) : Color.clear))
        .clipShape(shape)
    }
}

private extension SelectionListRow where Trailing == EmptyView {
    init(
        primary: String,
        secondary: String?,
        selected: Bool,
        monospacePrimary: Bool,
        onTap: @escaping () -> Void
    ) {
        self.init(
            primary: primary,
            secondary: secondary,
            selected: selected,
            monospacePrimary: monospacePrimary,
            onTap: onTap,
            trailing: { EmptyView() }
        )
    }
}
