import SwiftUI

public let UnpickedLabel = "未选择"

public struct MenuOption: Identifiable, Hashable, Sendable {
    public let id: String
    public let label: String
    public let note: String?
    public let group: String

    public init(
        id: String,
        label: String? = nil,
        note: String? = nil,
        group: String = ""
    ) {
        self.id = id
        self.label = label ?? id
        self.note = note
        self.group = group
    }
}

public struct MenuSpec: Hashable, Sendable {
    public let options: [MenuOption]
    public let selected: String

    public init(options: [MenuOption], selected: String) {
        self.options = options
        self.selected = selected
    }
}

public func voiceMenu(vendor: TtsVendor, selected: String) -> MenuSpec {
    MenuSpec(
        options: TtsVoiceCatalog.voices(vendor).map {
            MenuOption(id: $0.id, label: $0.name, note: $0.style, group: $0.group)
        },
        selected: selected
    )
}

public func hostedVoiceMenu(selected: String) -> MenuSpec {
    MenuSpec(
        options: HostedVoiceCatalog.voices.map {
            MenuOption(id: $0.id, label: $0.name, note: $0.style, group: $0.group)
        },
        selected: selected
    )
}

public func voiceName(vendor: TtsVendor, id: String) -> String {
    TtsVoiceCatalog.displayName(vendor, id)
}

public func currentVoice(tts: TtsSettings, vendor: TtsVendor) -> String {
    tts.voiceOf(vendor)
}

private func formatTokenCount(_ value: Int) -> String {
    if value >= 1_000_000 { return "\(value / 1_000_000)M" }
    if value >= 1_000 { return "\(value / 1_000)K" }
    return "\(value)"
}

public func compactModelMeta(_ model: TextModel) -> String? {
    var parts: [String] = []
    if model.context > 0 { parts.append(formatTokenCount(model.context)) }
    if model.maxOutput > 0 { parts.append("输出 \(formatTokenCount(model.maxOutput))") }
    if let release = model.releaseDate?.trimmingCharacters(in: .whitespacesAndNewlines), !release.isEmpty {
        parts.append(String(release.prefix(7)))
    }
    if model.thinking { parts.append("思考") }
    let joined = parts.joined(separator: " · ")
    return joined.isEmpty ? nil : joined
}

public func modelChoices(provider: TextProvider, selected: String) -> MenuSpec {
    MenuSpec(
        options: provider.models.map { MenuOption(id: $0.id, note: compactModelMeta($0)) },
        selected: selected
    )
}

public extension AppSettings {
    func withAnalysisCredentials(
        provider: TextProvider,
        apiKey: String,
        model: String,
        endpoint: String,
        authKind: AuthKind?,
        authName: String,
        authPrefix: String
    ) -> AppSettings {
        let current = analysis.of(provider.id)
        let trimmedModel = model.trimmingCharacters(in: .whitespacesAndNewlines)
        let next = AnalysisCredentials(
            apiKey: apiKey.trimmingCharacters(in: .whitespacesAndNewlines),
            model: trimmedModel.isEmpty ? current.model : trimmedModel,
            endpoint: provider.custom ? endpoint.trimmingCharacters(in: .whitespacesAndNewlines) : "",
            authKind: provider.custom ? authKind : nil,
            authName: provider.custom ? authName.trimmingCharacters(in: .whitespacesAndNewlines) : "",
            authPrefix: provider.custom ? authPrefix.trimmingCharacters(in: .whitespacesAndNewlines) : ""
        )
        var copy = self
        copy.analysis = analysis.amend(provider.id) { _ in next }.selectIfReady(provider.id)
        return copy
    }

    func withAnalysisModel(provider: TextProvider, modelId: String) -> AppSettings? {
        guard provider.models.contains(where: { $0.id == modelId }) else { return nil }
        var copy = self
        copy.analysis = analysis.amend(provider.id) { cred in
            var next = cred
            next.model = modelId
            return next
        }.selectIfReady(provider.id)
        return copy
    }
}

public extension AuthKind {
    var displayLabel: String {
        switch self {
        case .bearer: return "Bearer"
        case .header: return "请求头"
        case .query: return "查询参数"
        }
    }
}

/// 夜光浮层选择面板：供模型清单与音色目录弹出挑选。
public struct ModelMenuSheet: View {
    public let title: String
    public let spec: MenuSpec
    public let monospaceLabels: Bool
    public let onPick: (String) -> Void
    public let onDismiss: () -> Void

    @Environment(\.vocaSheetBottomInset) private var sheetBottomInset

    public init(
        title: String,
        spec: MenuSpec,
        monospaceLabels: Bool = true,
        onPick: @escaping (String) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        self.title = title
        self.spec = spec
        self.monospaceLabels = monospaceLabels
        self.onPick = onPick
        self.onDismiss = onDismiss
    }

    public var body: some View {
        let shape = UnevenRoundedRectangle(
            topLeadingRadius: Radius.sheet,
            bottomLeadingRadius: 0,
            bottomTrailingRadius: 0,
            topTrailingRadius: Radius.sheet,
            style: .continuous
        )

        VStack(spacing: 0) {
            NightSheetHeader(title: title, onClose: onDismiss)
                .padding(.horizontal, 20)
                .padding(.top, 12)
                .padding(.bottom, 10)

            ScrollView(showsIndicators: false) {
                VStack(alignment: .leading, spacing: 2) {
                    ForEach(Array(spec.options.enumerated()), id: \.element.id) { index, option in
                        let prevGroup = index > 0 ? spec.options[index - 1].group : ""
                        let isNewGroup = !option.group.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            && option.group != prevGroup
                        if isNewGroup {
                            Text(option.group)
                                .vocaStyle(VocaType.nightLabel.copy(size: 11, color: Palette.text4))
                                .padding(.leading, 10)
                                .padding(.top, 8)
                                .padding(.bottom, 2)
                        }
                        ModelMenuRow(
                            option: option,
                            selected: option.id == spec.selected,
                            monospace: monospaceLabels
                        ) {
                            Haptics.selection()
                            onPick(option.id)
                        }
                    }
                }
                .padding(.horizontal, 14)
                .padding(.bottom, 20 + sheetBottomInset)
            }
            .frame(maxHeight: 380)
        }
        .frame(maxWidth: .infinity)
        .background(shape.fill(Palette.s1))
        .overlay(shape.strokeBorder(Palette.strokeSoft, lineWidth: 1))
        .clipShape(shape)
    }
}

private struct ModelMenuRow: View {
    let option: MenuOption
    let selected: Bool
    let monospace: Bool
    let onPick: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        let labelFont = monospace
            ? Font(VocaFonts.mono(size: 14, weight: 500, tabularNumbers: true))
            : Font(VocaFonts.inter(size: 14, weight: 500, opsz: 16))

        Button(action: onPick) {
            HStack(spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(option.label)
                        .font(labelFont)
                        .foregroundStyle(selected ? Palette.lime : Palette.text1)
                        .lineLimit(1)
                        .truncationMode(.tail)
                    if let note = option.note, !note.isEmpty {
                        Text(note)
                            .font(Font(VocaFonts.inter(size: 11, weight: 500, opsz: 16)))
                            .foregroundStyle(Palette.text3)
                            .lineLimit(1)
                            .truncationMode(.tail)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                if selected {
                    FluentIconView(FluentIcons.check, size: 16, tint: Palette.lime)
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .frame(minHeight: 44)
            .background(shape.fill(selected ? Palette.lime.opacity(0.10) : Color.clear))
            .clipShape(shape)
            .contentShape(shape)
        }
        .buttonStyle(.plain)
    }
}
