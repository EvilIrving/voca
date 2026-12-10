import SwiftUI

/// E2 语块详情页：大字头展示、发光朗读圆钮与音标、掌握度三格、高亮例句卡、三点轨迹卡与「练这个 · 语块特训」入口。
public struct VocabDetailScreen: View {
    public let card: VocabCard
    public let onDismiss: () -> Void
    public let onSpeak: (VocabCard) -> Void
    public let onPracticeChunk: (VocabCard) -> Void
    public let onDelete: (VocabCard) -> Void

    public init(
        card: VocabCard,
        onDismiss: @escaping () -> Void,
        onSpeak: @escaping (VocabCard) -> Void,
        onPracticeChunk: @escaping (VocabCard) -> Void,
        onDelete: @escaping (VocabCard) -> Void
    ) {
        self.card = card
        self.onDismiss = onDismiss
        self.onSpeak = onSpeak
        self.onPracticeChunk = onPracticeChunk
        self.onDelete = onDelete
    }

    private var dateLabel: String {
        guard card.lastSeenAt > 0 else { return "" }
        let date = Date(timeIntervalSince1970: Double(card.lastSeenAt) / 1000.0)
        let cal = Calendar.current
        return "\(cal.component(.month, from: date)) 月 \(cal.component(.day, from: date)) 日"
    }

    private var sourceMeta: String {
        let parts = [card.register.trimmingCharacters(in: .whitespacesAndNewlines), dateLabel]
            .filter { !$0.isEmpty }
        return parts.isEmpty ? card.entryType.label : parts.joined(separator: " · ")
    }

    private var stageColor: Color {
        switch card.mastery {
        case .new: return Palette.violet
        case .prompted: return Palette.lavender
        case .mastered: return Palette.lime
        }
    }

    public var body: some View {
        let shortWord = card.word.count <= 16
        let wordSize: CGFloat = shortWord ? 52 : 44
        let wordLineHeight: CGFloat = shortWord ? 52 : 46
        let wordTracking: CGFloat = shortWord ? -1.04 : -0.88

        NightAmbientCanvas(topGlowColor: Palette.lime, topGlowAlpha: 0.18) {
            VStack(spacing: 0) {
                NightTopBar(
                    kind: .back,
                    onLeadingClick: onDismiss,
                    trailingIcon: FluentIcons.delete,
                    trailingDescription: "删除语块",
                    onTrailingClick: {
                        onDelete(card)
                    }
                )

                ScrollView(showsIndicators: false) {
                    VStack(alignment: .leading, spacing: 0) {
                        Spacer().frame(height: 14)

                        Text(card.word)
                            .vocaStyle(
                                VocaType.nightDisplay.copy(
                                    size: wordSize,
                                    lineHeight: wordLineHeight,
                                    tracking: wordTracking,
                                    color: Palette.text1
                                )
                            )

                        Spacer().frame(height: 20)

                        HStack(spacing: 12) {
                            NightIconButton(
                                icon: FluentIcons.speaker,
                                accessibilityLabel: "朗读",
                                kind: .solid,
                                size: 46,
                                iconSize: 20,
                                tintOverride: Palette.bg,
                                fillOverride: Palette.lime
                            ) {
                                onSpeak(card)
                            }
                            .nightGlow(color: Palette.lime, alpha: 0.45, radius: 18)

                            if !card.phonetic.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                Text(card.phonetic)
                                    .vocaStyle(VocaType.nightIpa.copy(size: 16, lineHeight: 20, color: Palette.text2))
                            }
                        }

                        Spacer().frame(height: 24)

                        HStack(spacing: 10) {
                            NightMasteryBars(mastery: card.mastery)
                            Text("\(card.mastery.label) · \(card.repeats) 次")
                                .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                                .foregroundStyle(Palette.text2)
                        }

                        if !card.meaning.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            Spacer().frame(height: 12)
                            Text(card.meaning)
                                .vocaStyle(VocaType.nightChatCn.copy(size: 16, lineHeight: 25, color: Palette.text2))
                        }

                        if !card.example.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            Spacer().frame(height: 14)
                            let target = card.highlight.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                                ? card.word
                                : card.highlight
                            NightCard(radius: 22, padding: 16) {
                                Text(sourceMeta)
                                    .vocaStyle(VocaType.sectionLabel)
                                Spacer().frame(height: 8)
                                Text(nightHighlighted(text: card.example, highlight: target, baseColor: Palette.text1, weight: .semibold))
                                    .lineSpacing(5)
                            }
                        }

                        Spacer().frame(height: 12)

                        NightCard(radius: 22, padding: 16) {
                            VStack(spacing: 10) {
                                MasteryTimelineRow(
                                    dotColor: Palette.violet,
                                    label: "已收录",
                                    status: card.register.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                                        ? card.entryType.label
                                        : card.register
                                )
                                MasteryTimelineRow(
                                    dotColor: Palette.lavender,
                                    label: "复现 \(card.repeats) 次",
                                    status: dateLabel.isEmpty ? "待复习" : dateLabel
                                )
                                MasteryTimelineRow(
                                    dotColor: stageColor,
                                    label: "当前阶段",
                                    status: card.mastery.label
                                )
                            }
                        }

                        Spacer().frame(height: 20)
                    }
                    .padding(.horizontal, Spacing.screen)
                }

                NightButton(
                    label: "练这个 · 语块特训",
                    kind: .coach,
                    size: .large,
                    fullWidth: true
                ) {
                    onPracticeChunk(card)
                }
                .padding(.horizontal, Spacing.screen)
                .padding(.vertical, 16)
            }
        }
    }
}

private struct MasteryTimelineRow: View {
    let dotColor: Color
    let label: String
    let status: String

    var body: some View {
        HStack(spacing: 10) {
            Circle()
                .fill(dotColor)
                .frame(width: 8, height: 8)
                .nightGlow(color: dotColor, alpha: 0.60, radius: 6)

            Text(label)
                .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                .foregroundStyle(Palette.text3)
                .frame(maxWidth: .infinity, alignment: .leading)

            Text(status)
                .font(Font(VocaFonts.inter(size: 13, weight: 600, opsz: 16)))
                .foregroundStyle(dotColor)
        }
    }
}
