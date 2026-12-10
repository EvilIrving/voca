import SwiftUI

private let VocabDeleteBlockWidth: CGFloat = 80
private let VocabSnapTranslation: CGFloat = 40
private let VocabSnapVelocity: CGFloat = 650
private let VocabFullSwipeFraction: CGFloat = 0.75
private let VocabFullSwipeVelocity: CGFloat = 1000
private let VocabFilterOrder: [VocabFilter] = [.all, .today, .due]

/// E1 语块库主屏：搜索展开框、盲测横幅、三档筛选胶囊、分段列表与左滑删除（含 5 秒撤销）。
public struct VocabScreen: View {
    public let cards: [VocabCard]
    public let onDismiss: () -> Void
    public let onSpeak: (VocabCard) -> Void
    public let onDelete: (String) -> Void
    public let onRestore: (VocabCard) -> Void
    public let onShowUndo: (_ message: String, _ undo: @escaping @MainActor @Sendable () -> Void) -> Void
    public let onStartBlindTest: () -> Void
    public let onOpenDetail: (VocabCard) -> Void

    @State private var filter: VocabFilter = .all
    @State private var query = ""
    @State private var searchOpen = false
    @State private var openSwipeId: String?
    @State private var undoCard: VocabCard?
    @State private var undoTask: Task<Void, Never>?

    public init(
        cards: [VocabCard],
        onDismiss: @escaping () -> Void,
        onSpeak: @escaping (VocabCard) -> Void = { _ in },
        onDelete: @escaping (String) -> Void = { _ in },
        onRestore: @escaping (VocabCard) -> Void = { _ in },
        onShowUndo: @escaping (_ message: String, _ undo: @escaping @MainActor @Sendable () -> Void) -> Void = { _, _ in },
        onStartBlindTest: @escaping () -> Void = {},
        onOpenDetail: @escaping (VocabCard) -> Void = { _ in }
    ) {
        self.cards = cards
        self.onDismiss = onDismiss
        self.onSpeak = onSpeak
        self.onDelete = onDelete
        self.onRestore = onRestore
        self.onShowUndo = onShowUndo
        self.onStartBlindTest = onStartBlindTest
        self.onOpenDetail = onOpenDetail
    }

    private func scheduleDelete(_ card: VocabCard) {
        if openSwipeId == card.id { openSwipeId = nil }
        Haptics.rigid()
        onDelete(card.word)
        undoCard = card
        undoTask?.cancel()
        undoTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            guard !Task.isCancelled else { return }
            if undoCard?.id == card.id { undoCard = nil }
        }
        onShowUndo("已删除") {
            guard undoCard?.id == card.id else { return }
            undoTask?.cancel()
            undoTask = nil
            undoCard = nil
            onRestore(card)
        }
    }

    public var body: some View {
        let todayStartMs = startOfLocalDay(Int64(Date().timeIntervalSince1970 * 1000))
        let page = buildVocabPage(cards: cards, todayStart: todayStartMs, filter: filter, query: query)

        NightAmbientCanvas {
            VStack(spacing: 0) {
                NightTopBar(
                    kind: .back,
                    title: "语块",
                    onLeadingClick: onDismiss,
                    trailingIcon: FluentIcons.search,
                    trailingDescription: "搜索",
                    onTrailingClick: {
                        VocaMotion.withMotion(VocaMotion.popup) {
                            if searchOpen {
                                searchOpen = false
                                query = ""
                            } else {
                                searchOpen = true
                            }
                        }
                    }
                )

                if searchOpen || !query.isEmpty {
                    NightField(
                        text: $query,
                        placeholder: "搜索词或音标",
                        leadingIcon: FluentIcons.search,
                        singleLine: true
                    ) {
                        if !query.isEmpty {
                            NightIconButton(
                                icon: FluentIcons.dismiss,
                                accessibilityLabel: "清空搜索",
                                size: 32,
                                iconSize: 16,
                                tintOverride: Palette.text3
                            ) {
                                query = ""
                            }
                        }
                    }
                    .padding(.horizontal, Spacing.screen)
                    .padding(.vertical, 6)
                    .transition(.move(edge: .top).combined(with: .opacity))
                }

                if !cards.isEmpty {
                    Spacer().frame(height: 6)
                    BlindTestHeroBanner(dueCount: page.counts.due, onStartBlindTest: onStartBlindTest)
                        .padding(.horizontal, Spacing.screen)
                }

                Spacer().frame(height: 12)

                HStack(spacing: 8) {
                    ForEach(VocabFilterOrder, id: \.self) { option in
                        let selected = (filter == option)
                        NightPill(
                            label: "\(option.label) \(page.counts[option])",
                            fill: selected ? Palette.text1 : Palette.s1,
                            contentColor: selected ? Palette.bg : Palette.text2,
                            height: 34,
                            horizontalPadding: 14,
                            fontSize: 13,
                            fontWeight: 600
                        ) {
                            filter = option
                        }
                    }
                    Spacer()
                }
                .padding(.horizontal, Spacing.screen)

                ScrollView(showsIndicators: false) {
                    LazyVStack(alignment: .leading, spacing: 12) {
                        if page.sections.isEmpty {
                            Text(vocabEmptyHint(query: query, filter: filter))
                                .vocaStyle(VocaType.nightBody.withColor(Palette.text3))
                                .padding(.top, Spacing.screen)
                        } else {
                            ForEach(page.sections) { section in
                                Text(section.bucket.label)
                                    .vocaStyle(VocaType.sectionLabel)

                                ForEach(section.cards) { card in
                                    SwipeableChunkCard(
                                        card: card,
                                        isOpen: openSwipeId == card.id,
                                        onOpen: { openSwipeId = card.id },
                                        onClose: { if openSwipeId == card.id { openSwipeId = nil } },
                                        onDelete: { scheduleDelete(card) },
                                        onSpeak: onSpeak,
                                        onOpenDetail: onOpenDetail
                                    )
                                }
                            }
                        }
                    }
                    .padding(.horizontal, Spacing.screen)
                    .padding(.top, 12)
                    .padding(.bottom, Spacing.screen)
                }
            }
        }
    }
}

private func vocabEmptyHint(query: String, filter: VocabFilter) -> String {
    if !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
        return "\(filter.label)里没有匹配的词"
    }
    switch filter {
    case .today: return "今天还没有新词"
    case .due: return "没有待复习的词"
    case .all: return "还没有生词，对话里出现的地道搭配会自己进来"
    }
}

// MARK: - 盲测横幅与粉色按钮

private struct BlindTestHeroBanner: View {
    let dueCount: Int
    let onStartBlindTest: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Radius.card, style: .continuous)
        let title = dueCount > 0 ? "待复习 \(dueCount)" : "语块盲测"

        HStack(spacing: 12) {
            FluentIconView(FluentIcons.flash, size: 22, tint: Palette.pink)
            Text(title)
                .font(Font(VocaFonts.inter(size: 16, weight: 700, opsz: 16)))
                .foregroundStyle(Palette.text1)
                .lineLimit(1)
                .truncationMode(.tail)
                .frame(maxWidth: .infinity, alignment: .leading)
            PinkMediumButton(label: "盲测", action: onStartBlindTest)
        }
        .padding(.leading, 18)
        .padding(.trailing, 14)
        .padding(.vertical, 14)
        .background(shape.fill(Palette.pink.opacity(0.10)))
        .overlay(shape.strokeBorder(Palette.pink.opacity(0.35), lineWidth: 1))
    }
}

private struct PinkMediumButton: View {
    let label: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(label)
                .font(Font(VocaFonts.inter(size: 14, weight: 700, opsz: 16)))
                .foregroundStyle(Palette.bg)
                .lineLimit(1)
                .padding(.horizontal, 16)
                .frame(height: 40)
                .contentShape(Capsule())
        }
        .buttonStyle(PinkButtonPressStyle())
    }
}

private struct PinkButtonPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        let fill = configuration.isPressed ? Palette.darken(Palette.pink, amount: 0.08) : Palette.pink
        configuration.label
            .background(Capsule().fill(fill))
            .offset(y: configuration.isPressed ? 2 : 0)
            .animation(.easeOut(duration: 0.09), value: configuration.isPressed)
    }
}

// MARK: - 左滑删除语块卡片

private struct SwipeableChunkCard: View {
    let card: VocabCard
    let isOpen: Bool
    let onOpen: () -> Void
    let onClose: () -> Void
    let onDelete: () -> Void
    let onSpeak: (VocabCard) -> Void
    let onOpenDetail: (VocabCard) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var settledOffset: CGFloat = 0
    @State private var dragDelta: CGFloat = 0
    @State private var dragging = false
    @State private var crossedFullSwipe = false
    @State private var cardWidth: CGFloat = 320

    private var currentOffset: CGFloat {
        let raw = dragging ? (settledOffset + dragDelta) : settledOffset
        return max(-cardWidth, min(0, raw))
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Radius.vocabCard, style: .continuous)

        ZStack(alignment: .trailing) {
            // 红色删除底块：随左滑全宽铺开，跨过 75% 全滑删除线轻震反馈
            HStack {
                Spacer()
                Button(action: onDelete) {
                    VStack(spacing: 4) {
                        FluentIconView(FluentIcons.delete, size: 22, tint: Palette.bg)
                        Text("删除")
                            .font(Font(VocaFonts.inter(size: 12, weight: 600, opsz: 16)))
                            .foregroundStyle(Palette.bg)
                    }
                    .frame(width: VocabDeleteBlockWidth)
                    .frame(maxHeight: .infinity)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
            .background(Palette.danger)

            // 前景语块卡
            ChunkCardContent(card: card, onSpeak: onSpeak)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(shape.fill(Palette.s1))
                .overlay(shape.strokeBorder(Palette.strokeSubtle, lineWidth: 1))
                .clipShape(shape)
                .contentShape(shape)
                .offset(x: currentOffset)
                .onTapGesture {
                    if isOpen {
                        onClose()
                    } else {
                        onOpenDetail(card)
                    }
                }
        }
        .clipShape(shape)
        .onGeometryChange(for: CGFloat.self) { proxy in
            proxy.size.width
        } action: { newWidth in
            if newWidth > 0 { cardWidth = newWidth }
        }
        // 手势挂在未变换的外层容器，不阻断纵向滚动，同时避免随卡片左移产生坐标反馈抖动。
        .simultaneousGesture(
            DragGesture(minimumDistance: 12, coordinateSpace: .local)
                .onChanged { val in
                    let ax = abs(val.translation.width)
                    let ay = abs(val.translation.height)
                    if !dragging {
                        guard ax > ay * 1.15 else {
                            if isOpen { onClose() }
                            return
                        }
                        if !isOpen && val.translation.width >= 0 {
                            return
                        }
                        dragging = true
                        crossedFullSwipe = false
                    }
                    var tx = Transaction(animation: nil)
                    tx.disablesAnimations = true
                    withTransaction(tx) {
                        dragDelta = val.translation.width
                    }
                    let overFull = abs(currentOffset) >= cardWidth * VocabFullSwipeFraction
                    if overFull != crossedFullSwipe {
                        crossedFullSwipe = overFull
                        Haptics.selection()
                    }
                }
                .onEnded { val in
                    guard dragging else { return }
                    let finalOffset = max(-cardWidth, min(0, settledOffset + val.translation.width))
                    let magnitude = abs(finalOffset)
                    let leftSpeed = val.velocity.width < 0 ? abs(val.velocity.width) : 0
                    dragging = false
                    dragDelta = 0
                    crossedFullSwipe = false

                    if magnitude >= cardWidth * VocabFullSwipeFraction || leftSpeed >= VocabFullSwipeVelocity {
                        onDelete()
                    } else if magnitude >= VocabSnapTranslation || leftSpeed >= VocabSnapVelocity {
                        onOpen()
                        let target: CGFloat = -VocabDeleteBlockWidth
                        let vel = VocaMotion.unitSpringVelocity(
                            valueVelocity: Double(val.velocity.width),
                            current: finalOffset,
                            target: target
                        )
                        let anim = VocaMotion.velocitySpring(durationSec: 0.28, initialVelocity: vel)
                        settledOffset = finalOffset
                        VocaMotion.withMotion(anim, reducedMotion: reduceMotion) {
                            settledOffset = target
                        }
                    } else {
                        onClose()
                        let vel = VocaMotion.unitSpringVelocity(
                            valueVelocity: Double(val.velocity.width),
                            current: finalOffset,
                            target: 0
                        )
                        let anim = VocaMotion.velocitySpring(durationSec: 0.28, initialVelocity: vel)
                        settledOffset = finalOffset
                        VocaMotion.withMotion(anim, reducedMotion: reduceMotion) {
                            settledOffset = 0
                        }
                    }
                }
        )
        .onChange(of: isOpen) { _, nowOpen in
            if !nowOpen && settledOffset != 0 {
                VocaMotion.withMotion(VocaMotion.dialog, reducedMotion: reduceMotion) {
                    settledOffset = 0
                }
            }
        }
    }
}

private struct ChunkCardContent: View {
    let card: VocabCard
    let onSpeak: (VocabCard) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                HStack(spacing: 8) {
                    Text(card.word)
                        .vocaStyle(VocaType.nightHeading.copy(size: 20, lineHeight: 26))
                        .lineLimit(1)
                        .truncationMode(.tail)
                    if !card.phonetic.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text(card.phonetic)
                            .vocaStyle(VocaType.nightIpa.copy(size: 12, lineHeight: 16, color: Palette.text3))
                            .lineLimit(1)
                            .truncationMode(.tail)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                NightIconButton(
                    icon: FluentIcons.speaker,
                    accessibilityLabel: "朗读",
                    size: 32,
                    iconSize: 16,
                    tintOverride: Palette.text2,
                    fillOverride: Palette.s3
                ) {
                    onSpeak(card)
                }
            }

            if !card.meaning.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                Text(card.meaning)
                    .vocaStyle(VocaType.nightBody.copy(size: 13.5, lineHeight: 20, color: Palette.text2))
                    .lineLimit(2)
                    .truncationMode(.tail)
            }

            if !card.example.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                let highlightTarget = card.highlight.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    ? card.word
                    : card.highlight
                Text(nightHighlighted(text: card.example, highlight: highlightTarget, baseColor: Palette.text3))
                    .lineSpacing(3)
                    .lineLimit(3)
                    .truncationMode(.tail)
            }

            Spacer().frame(height: 2)
            NightMasteryBars(mastery: card.mastery)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
    }
}
