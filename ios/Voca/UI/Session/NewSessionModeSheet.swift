import SwiftUI

private let DefaultDrillChunks: [VocabCard] = [
    VocabCard(id: "seed-snowed-under", word: "snowed under", phonetic: "", meaning: "忙得不可开交", example: "", highlight: "snowed under", repeats: 0),
    VocabCard(id: "seed-get-a-chance-to", word: "get a chance to", phonetic: "", meaning: "有机会做某事", example: "", highlight: "get a chance to", repeats: 0),
    VocabCard(id: "seed-up-to-my-ears", word: "up to my ears", phonetic: "", meaning: "深陷其中、忙不过来", example: "", highlight: "up to my ears", repeats: 0),
    VocabCard(id: "seed-a-lot-to-do-with", word: "it has a lot to do with", phonetic: "", meaning: "与……大有关系", example: "", highlight: "it has a lot to do with", repeats: 0),
]

/// C6 · 新会话玩法面板：六种口语训练模式选择、语块特训多选胶囊、台词半句粘贴框与动态主按钮。
public struct NewSessionModeSheet: View {
    public let vocab: [VocabCard]
    public let initialMode: PracticeMode
    public let onDismiss: () -> Void
    public let onStart: (_ mode: PracticeMode, _ targetChunks: [VocabCard], _ scriptText: String) -> Void

    @Environment(\.vocaSheetBottomInset) private var sheetBottomInset

    @State private var selectedMode: PracticeMode
    @State private var selectedChunkIds: Set<String>
    @State private var scriptText = ""

    public init(
        vocab: [VocabCard],
        initialMode: PracticeMode = .free,
        onDismiss: @escaping () -> Void,
        onStart: @escaping (_ mode: PracticeMode, _ targetChunks: [VocabCard], _ scriptText: String) -> Void
    ) {
        self.vocab = vocab
        self.initialMode = initialMode
        self.onDismiss = onDismiss
        self.onStart = onStart
        self._selectedMode = State(initialValue: initialMode)

        let candidates = Self.buildCandidates(from: vocab)
        self._selectedChunkIds = State(initialValue: Set(candidates.prefix(3).map(\.id)))
    }

    private static func buildCandidates(from vocab: [VocabCard]) -> [VocabCard] {
        guard !vocab.isEmpty else { return DefaultDrillChunks }
        let sorted = vocab.sorted { a, b in
            if a.mastery.code != b.mastery.code { return a.mastery.code < b.mastery.code }
            return a.repeats < b.repeats
        }
        return Array(sorted.prefix(8))
    }

    private var candidateChunks: [VocabCard] {
        Self.buildCandidates(from: vocab)
    }

    private var dueCount: Int {
        vocab.filter { $0.repeats > 0 }.count
    }

    private var ctaLabel: String {
        switch selectedMode {
        case .free: return "开始"
        case .chunkDrill: return "开始 · 15 分钟"
        case .diagnostic: return "开始 · 5 分钟"
        case .blindRecall: return "开始盲测"
        case .ielts: return "开始 · Part 1–3"
        case .scriptPause: return "开始"
        }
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
            NightSheetHeader(title: "新会话", onClose: onDismiss)

            Spacer().frame(height: 10)

            ScrollView(showsIndicators: false) {
                VStack(spacing: 6) {
                    ForEach(PracticeMode.allCases, id: \.wire) { mode in
                        let active = (mode == selectedMode)
                        let (icon, accent) = practiceModeVisual(mode)
                        let meta = (mode == .blindRecall && dueCount > 0) ? "\(dueCount) 条" : mode.meta

                        ModeOptionRow(
                            name: mode.label,
                            meta: meta,
                            icon: icon,
                            accent: accent,
                            selected: active
                        ) {
                            Haptics.selection()
                            VocaMotion.withMotion(VocaMotion.popup) {
                                selectedMode = mode
                            }
                        }

                        if active && mode == .chunkDrill {
                            FlowLayout(horizontalSpacing: 6, verticalSpacing: 6) {
                                ForEach(candidateChunks) { card in
                                    let picked = selectedChunkIds.contains(card.id)
                                    NightPill(
                                        label: card.word,
                                        fill: picked ? Palette.lavender.opacity(0.18) : Palette.s3,
                                        contentColor: picked ? Palette.lavender : Palette.text3,
                                        height: 30,
                                        icon: picked ? FluentIcons.check : FluentIcons.add,
                                        iconSize: 13,
                                        fontSize: 13,
                                        fontWeight: 500
                                    ) {
                                        if picked {
                                            selectedChunkIds.remove(card.id)
                                        } else {
                                            selectedChunkIds.insert(card.id)
                                        }
                                    }
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, 12)
                            .padding(.top, 2)
                            .padding(.bottom, 6)
                        }

                        if active && mode == .scriptPause {
                            NightField(
                                text: $scriptText,
                                placeholder: "贴入英文台词或播客片段…",
                                singleLine: false,
                                minHeight: 76,
                                autocapitalization: .sentences
                            )
                            .padding(.horizontal, 12)
                            .padding(.top, 2)
                            .padding(.bottom, 6)
                        }
                    }
                }
            }
            .frame(maxHeight: 440)

            Spacer().frame(height: 16)

            NightButton(
                label: ctaLabel,
                kind: selectedMode == .free ? .primary : .coach,
                size: .large,
                fullWidth: true
            ) {
                let chosenChunks = (selectedMode == .chunkDrill)
                    ? candidateChunks.filter { selectedChunkIds.contains($0.id) }
                    : []
                onStart(selectedMode, chosenChunks, scriptText.trimmingCharacters(in: .whitespacesAndNewlines))
            }
            .padding(.horizontal, 8)
        }
        .padding(.horizontal, 16)
        .padding(.top, 12)
        .padding(.bottom, 24 + sheetBottomInset)
        .frame(maxWidth: .infinity)
        .background(shape.fill(Palette.s1))
        .clipShape(shape)
    }
}

private struct ModeOptionRow: View {
    let name: String
    let meta: String
    let icon: FluentIcon
    let accent: Color
    let selected: Bool
    let onTap: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        Button(action: onTap) {
            HStack(spacing: 12) {
                ZStack {
                    Circle().fill(accent.opacity(0.16))
                    FluentIconView(icon, size: 20, tint: accent)
                }
                .frame(width: 40, height: 40)

                Text(name)
                    .font(Font(VocaFonts.inter(size: 16, weight: 600, opsz: 16)))
                    .foregroundStyle(Palette.text1)
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .frame(maxWidth: .infinity, alignment: .leading)

                Text(meta)
                    .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                    .foregroundStyle(Palette.text3)
                    .lineLimit(1)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(shape.fill(selected ? Palette.s2 : Color.clear))
            .overlay {
                if selected {
                    shape.strokeBorder(accent.opacity(0.50), lineWidth: 1)
                }
            }
            .clipShape(shape)
            .contentShape(shape)
        }
        .buttonStyle(.plain)
    }
}
