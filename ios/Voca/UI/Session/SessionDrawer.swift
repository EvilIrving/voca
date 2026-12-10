import Observation
import SwiftUI

// MARK: - 横向滚动独占区上报（防止玩法卡与统计条横滑误拉抽屉）

public struct DrawerHorizontalExclusionKey: PreferenceKey {
    public static var defaultValue: [CGRect] = []

    public static func reduce(value: inout [CGRect], nextValue: () -> [CGRect]) {
        value.append(contentsOf: nextValue())
    }
}

public extension View {
    /// 声明本区域归横向滚动控件独占，落在此区域内的横滑不会漏给外层会话抽屉。
    func claimDrawerHorizontalScroll() -> some View {
        background {
            GeometryReader { geo in
                Color.clear.preference(
                    key: DrawerHorizontalExclusionKey.self,
                    value: [geo.frame(in: .global)]
                )
            }
        }
    }
}

// MARK: - 抽屉几何与状态机

public enum SessionDrawerSpec {
    public static let widthRatio: CGFloat = 0.82
    public static let maxWidth: CGFloat = 320
    public static let peek: CGFloat = 48
    public static let nightRowHeight: CGFloat = 56
    public static let menuWidth: CGFloat = 232
    public static let menuRowHeight: CGFloat = 44
    public static let headerHeight: CGFloat = 44
    public static let headerGap: CGFloat = 12
    public static let listGap: CGFloat = 12
    public static let dockPadding: CGFloat = 12
    public static let swipeGuardBottom: CGFloat = 96
    public static let velocityThreshold: CGFloat = 250
    public static let contentScale: CGFloat = 0.94
    public static let veilAlpha: Double = 0.60
    public static let cardShadow: CGFloat = 20

    public static func drawerWidth(for screenWidth: CGFloat) -> CGFloat {
        min(maxWidth, screenWidth * widthRatio, max(240, screenWidth - peek))
    }

    public static func cardRadius(progress: CGFloat) -> CGFloat {
        let p = max(0, min(1, progress))
        if p <= 0.5 {
            return Radius.drawerCardMid * (p / 0.5)
        }
        return Radius.drawerCardMid + (Radius.drawerCard - Radius.drawerCardMid) * ((p - 0.5) / 0.5)
    }

    public static func shouldOpen(progress: CGFloat, velocityPtPerSec: CGFloat) -> Bool {
        if velocityPtPerSec > velocityThreshold { return true }
        if velocityPtPerSec < -velocityThreshold { return false }
        return progress > 0.5
    }
}

@MainActor
@Observable
public final class DrawerState {
    public private(set) var progress: CGFloat = 0
    /// 离散开关态，仅在目标确认时翻转；`VocaRoot` 只读 `isOpen`，拖动期间 120Hz `progress` 更新不会触发根节点重算。
    public private(set) var isOpen: Bool = false

    public init() {}

    public func open(initialVelocity: Double = 0, reducedMotion: Bool? = nil) {
        isOpen = true
        let anim = VocaMotion.velocitySpring(
            durationSec: VocaMotion.drawerDurationSec,
            initialVelocity: initialVelocity
        )
        VocaMotion.withMotion(anim, reducedMotion: reducedMotion) {
            progress = 1.0
        }
    }

    public func close(initialVelocity: Double = 0, reducedMotion: Bool? = nil) {
        isOpen = false
        let anim = VocaMotion.velocitySpring(
            durationSec: VocaMotion.drawerDurationSec,
            initialVelocity: initialVelocity
        )
        VocaMotion.withMotion(anim, reducedMotion: reducedMotion) {
            progress = 0.0
        }
    }

    public func dragTo(_ value: CGFloat, drawerWidth: CGFloat) {
        if value <= 0 {
            progress = 0
        } else if value <= 1 {
            progress = value
        } else if drawerWidth > 0 {
            let extraPx = (value - 1.0) * drawerWidth
            progress = 1.0 + VocaMotion.rubberBand(distance: extraPx, range: 56) / drawerWidth
        } else {
            progress = 1.0
        }
    }

    public func settle(
        velocityPtPerSec: CGFloat,
        drawerWidth: CGFloat,
        reducedMotion: Bool? = nil
    ) {
        let clampedProgress = max(0, min(1, progress))
        let valueVelocity = drawerWidth > 0 ? Double(velocityPtPerSec / drawerWidth) : 0.0
        if SessionDrawerSpec.shouldOpen(progress: clampedProgress, velocityPtPerSec: velocityPtPerSec) {
            let unitVel = VocaMotion.unitSpringVelocity(
                valueVelocity: valueVelocity,
                current: progress,
                target: 1.0
            )
            open(initialVelocity: unitVel, reducedMotion: reducedMotion)
        } else {
            let unitVel = VocaMotion.unitSpringVelocity(
                valueVelocity: valueVelocity,
                current: progress,
                target: 0.0
            )
            close(initialVelocity: unitVel, reducedMotion: reducedMotion)
        }
    }
}

// MARK: - 抽屉外壳容器

/// 抽屉外壳：抽屉垫在底层，主卡片右推、缩至 0.94、圆角渐长至 32pt 并叠加 60% 暗幕；
/// - 底部 96pt 语音坞禁区与 `claimDrawerHorizontalScroll()` 上报的横滑区（玩法卡、统计芯片）均不误触发抽屉；
/// - 拖动直接跟手（越界带橡皮筋阻力），松手将真实甩动初速度传入临界阻尼弹簧。
public struct DrawerScaffold<DrawerContent: View, MainContent: View>: View {
    public var state: DrawerState
    public let gesturesEnabled: Bool
    private let drawer: DrawerContent
    private let content: MainContent

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.vocaHostSafeAreaInsets) private var hostSafeAreaInsets

    @State private var dragOrigin: CGFloat?
    @State private var dragLockedHorizontal = false
    @State private var horizontalExclusions: [CGRect] = []

    private static var edgeOverrideMaxX: CGFloat { 20 }

    public init(
        state: DrawerState,
        gesturesEnabled: Bool = true,
        @ViewBuilder drawer: () -> DrawerContent,
        @ViewBuilder content: () -> MainContent
    ) {
        self.state = state
        self.gesturesEnabled = gesturesEnabled
        self.drawer = drawer()
        self.content = content()
    }

    public var body: some View {
        GeometryReader { geo in
            let insets = hostSafeAreaInsets ?? geo.safeAreaInsets
            let fullWidth = hostSafeAreaInsets != nil ? geo.size.width : (geo.size.width + insets.leading + insets.trailing)
            let fullHeight = hostSafeAreaInsets != nil ? geo.size.height : (geo.size.height + insets.top + insets.bottom)
            let centerX = hostSafeAreaInsets != nil ? (geo.size.width / 2) : (geo.size.width / 2 + (insets.trailing - insets.leading) / 2)
            let centerY = hostSafeAreaInsets != nil ? (geo.size.height / 2) : (geo.size.height / 2 + (insets.bottom - insets.top) / 2)
            let drawerInsets = EdgeInsets(top: insets.top, leading: insets.leading, bottom: insets.bottom, trailing: 0)
            let containerFrame = geo.frame(in: .global)
            let width = SessionDrawerSpec.drawerWidth(for: fullWidth)
            let rawP = state.progress
            let clampedP = max(0, min(1, rawP))
            let overscrollX = max(0, rawP - 1.0) * width
            let drawerScale = SessionDrawerSpec.contentScale + (1 - SessionDrawerSpec.contentScale) * clampedP
            let contentScale = 1 - (1 - SessionDrawerSpec.contentScale) * clampedP
            let cornerRadius = SessionDrawerSpec.cardRadius(progress: clampedP)

            ZStack(alignment: .leading) {
                Palette.bg.frame(width: fullWidth, height: fullHeight)

                drawer
                    .safeAreaPadding(drawerInsets)
                    .frame(width: width, height: fullHeight)
                    .scaleEffect(drawerScale, anchor: .center)
                    .offset(x: width * (clampedP - 1) + overscrollX * 0.35)

                ZStack {
                    content
                        .safeAreaPadding(insets)
                        .frame(width: fullWidth, height: fullHeight)

                    if clampedP > 0.001 {
                        Color.black.opacity(SessionDrawerSpec.veilAlpha * Double(clampedP))
                            .ignoresSafeArea()
                            .contentShape(Rectangle())
                            .onTapGesture {
                                state.close(reducedMotion: reduceMotion)
                            }
                    }
                }
                .frame(width: fullWidth, height: fullHeight)
                .background(Palette.bg)
                .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
                .shadow(color: Palette.shade.opacity(Double(clampedP)), radius: SessionDrawerSpec.cardShadow * clampedP, x: 0, y: 0)
                .scaleEffect(contentScale, anchor: .center)
                .offset(x: width * clampedP + overscrollX)
            }
            .ignoresSafeArea(.container)
            .frame(width: fullWidth, height: fullHeight)
            .clipped()
            .onPreferenceChange(DrawerHorizontalExclusionKey.self) { rects in
                horizontalExclusions = rects
            }
            .simultaneousGesture(
                gesturesEnabled
                    ? drawerDragGesture(drawerWidth: width, containerFrame: containerFrame, bottomInset: insets.bottom)
                    : nil
            )
            .position(x: centerX, y: centerY)
        }
    }

    private func drawerDragGesture(drawerWidth: CGFloat, containerFrame: CGRect, bottomInset: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 10, coordinateSpace: .global)
            .onChanged { value in
                if dragOrigin == nil {
                    let isClosed = state.progress <= 0.001
                    if isClosed {
                        // 底部 96pt 语音坞禁区（叠真实底部安全区）起手不拉抽屉
                        if value.startLocation.y > containerFrame.maxY - SessionDrawerSpec.swipeGuardBottom - bottomInset {
                            return
                        }
                        // 横向滚动独占区（玩法卡、统计芯片）内起手不拉抽屉，仅极左边缘 20pt 允许边缘呼出
                        if value.startLocation.x > containerFrame.minX + Self.edgeOverrideMaxX,
                           horizontalExclusions.contains(where: { $0.insetBy(dx: -4, dy: -4).contains(value.startLocation) }) {
                            return
                        }
                    }
                    let ax = abs(value.translation.width)
                    let ay = abs(value.translation.height)
                    guard ax > ay * 1.15 else { return }
                    if value.translation.width < 0 && isClosed { return }
                    dragOrigin = state.progress
                    dragLockedHorizontal = true
                }
                guard dragLockedHorizontal, let origin = dragOrigin, drawerWidth > 0 else { return }
                var tx = Transaction(animation: nil)
                tx.disablesAnimations = true
                withTransaction(tx) {
                    state.dragTo(origin + value.translation.width / drawerWidth, drawerWidth: drawerWidth)
                }
            }
            .onEnded { value in
                defer {
                    dragOrigin = nil
                    dragLockedHorizontal = false
                }
                guard dragLockedHorizontal else { return }
                state.settle(
                    velocityPtPerSec: value.velocity.width,
                    drawerWidth: drawerWidth,
                    reducedMotion: reduceMotion
                )
            }
    }
}

// MARK: - C5 会话记录抽屉

private let UntitledSessionLabel = "本次会话"

public struct SessionDrawer: View {
    public let sessions: [SessionRecord]
    public let viewingId: String?
    public let open: Bool
    public let streakDays: Int
    public let overlay: OverlayController?
    public let onNewSession: () -> Void
    public let onPick: (String) -> Void
    public let onSettings: () -> Void
    public let onDelete: (String) -> Void
    public let onRename: (String, String) -> Void
    public let onDeleteMany: ([String]) -> Void
    public let onOpenProfile: (() -> Void)?

    @State private var query = ""
    @State private var searching = false
    @State private var activeMenuRecord: SessionRecord?
    @State private var selecting = false
    @State private var selectedIds: Set<String> = []

    public init(
        sessions: [SessionRecord],
        viewingId: String?,
        open: Bool,
        streakDays: Int = 0,
        overlay: OverlayController? = nil,
        onNewSession: @escaping () -> Void,
        onPick: @escaping (String) -> Void,
        onSettings: @escaping () -> Void,
        onDelete: @escaping (String) -> Void = { _ in },
        onRename: @escaping (String, String) -> Void = { _, _ in },
        onDeleteMany: @escaping ([String]) -> Void = { _ in },
        onOpenProfile: (() -> Void)? = nil
    ) {
        self.sessions = sessions
        self.viewingId = viewingId
        self.open = open
        self.streakDays = streakDays
        self.overlay = overlay
        self.onNewSession = onNewSession
        self.onPick = onPick
        self.onSettings = onSettings
        self.onDelete = onDelete
        self.onRename = onRename
        self.onDeleteMany = onDeleteMany
        self.onOpenProfile = onOpenProfile
    }

    private var groups: [SessionGroup] {
        let keyword = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let matched = keyword.isEmpty
            ? sessions
            : sessions.filter { $0.name.localizedCaseInsensitiveContains(keyword) }
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        return groupSessions(matched, now: nowMs)
    }

    private var allVisibleIds: Set<String> {
        Set(groups.flatMap { $0.sessions.map(\.id) })
    }

    public var body: some View {
        let panelShape = UnevenRoundedRectangle(
            topLeadingRadius: 0,
            bottomLeadingRadius: 0,
            bottomTrailingRadius: 32,
            topTrailingRadius: 32,
            style: .continuous
        )

        ZStack {
            VStack(alignment: .leading, spacing: 0) {
                headerRow

                if !selecting {
                    Spacer().frame(height: SessionDrawerSpec.headerGap)
                    NightButton(
                        label: "新会话",
                        kind: .primary,
                        size: .medium,
                        icon: FluentIcons.add,
                        fullWidth: true,
                        action: onNewSession
                    )
                }

                Spacer().frame(height: SessionDrawerSpec.listGap)

                if groups.isEmpty {
                    Text(query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "还没有会话" : "没有匹配的会话")
                        .vocaStyle(VocaType.nightLabel.withColor(Palette.text4))
                        .padding(.leading, 4)
                        .padding(.top, 12)
                    Spacer()
                } else {
                    ScrollView(showsIndicators: false) {
                        LazyVStack(alignment: .leading, spacing: 4) {
                            ForEach(groups) { group in
                                Text(group.label)
                                    .vocaStyle(VocaType.nightLabel.withColor(Palette.text4))
                                    .padding(.leading, 4)
                                    .padding(.top, 10)
                                    .padding(.bottom, 4)

                                ForEach(group.sessions) { record in
                                    SessionRowView(
                                        record: record,
                                        isCurrent: record.id == viewingId,
                                        selecting: selecting,
                                        checked: selectedIds.contains(record.id),
                                        onTap: {
                                            if selecting {
                                                if selectedIds.contains(record.id) {
                                                    selectedIds.remove(record.id)
                                                } else {
                                                    selectedIds.insert(record.id)
                                                }
                                            } else {
                                                onPick(record.id)
                                            }
                                        },
                                        onLongPress: {
                                            guard !selecting else { return }
                                            Haptics.medium()
                                            VocaMotion.withMotion(VocaMotion.popup) {
                                                activeMenuRecord = record
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                    .frame(maxHeight: .infinity)
                }

                if selecting {
                    DrawerBatchBar(
                        allSelected: !allVisibleIds.isEmpty && selectedIds.count == allVisibleIds.count,
                        count: selectedIds.count,
                        onSelectAll: {
                            if selectedIds.count == allVisibleIds.count {
                                selectedIds.removeAll()
                            } else {
                                selectedIds = allVisibleIds
                            }
                        },
                        onDelete: {
                            let ids = Array(selectedIds)
                            selecting = false
                            selectedIds.removeAll()
                            onDeleteMany(ids)
                        }
                    )
                } else {
                    DrawerFooterDock(
                        streakDays: streakDays,
                        onSettings: onSettings,
                        onOpenProfile: onOpenProfile
                    )
                }
            }
            .padding(.horizontal, Spacing.drawer)
            .padding(.top, 12)
            .padding(.bottom, 12)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background {
                ZStack(alignment: .topLeading) {
                    Palette.bg
                    RadialGradient(
                        colors: [
                            Palette.violet.opacity(0.30),
                            Palette.violet.opacity(0.10),
                            .clear,
                        ],
                        center: .topLeading,
                        startRadius: 0,
                        endRadius: 240
                    )
                }
            }
            .clipShape(panelShape)
            .overlay(panelShape.strokeBorder(Palette.strokeSubtle, lineWidth: 1))

            // 长按会话行弹出夜光上下文菜单
            if let menuRecord = activeMenuRecord {
                Color.black.opacity(0.35)
                    .clipShape(panelShape)
                    .onTapGesture {
                        VocaMotion.withMotion(VocaMotion.popup) {
                            activeMenuRecord = nil
                        }
                    }
                    .transition(.opacity)

                SessionRowMenuPopover(
                    title: menuRecord.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        ? UntitledSessionLabel
                        : menuRecord.name,
                    onRename: {
                        activeMenuRecord = nil
                        overlay?.show(
                            .textEditor(
                                .init(
                                    title: "重命名会话",
                                    initialText: menuRecord.name,
                                    placeholder: "输入会话名称",
                                    singleLine: true,
                                    confirmLabel: "保存",
                                    onConfirm: { newName in
                                        onRename(menuRecord.id, newName.trimmingCharacters(in: .whitespacesAndNewlines))
                                    }
                                )
                            )
                        )
                    },
                    onBatchSelect: {
                        activeMenuRecord = nil
                        selecting = true
                        selectedIds = [menuRecord.id]
                    },
                    onDelete: {
                        activeMenuRecord = nil
                        onDelete(menuRecord.id)
                    }
                )
                .transition(.scale(scale: VocaMotion.popupStartScale).combined(with: .opacity))
            }
        }
        .onChange(of: open) { _, isNowOpen in
            if !isNowOpen {
                searching = false
                query = ""
                activeMenuRecord = nil
                selecting = false
                selectedIds.removeAll()
            }
        }
    }

    @ViewBuilder
    private var headerRow: some View {
        if selecting {
            HStack {
                Text("选择会话")
                    .vocaStyle(VocaType.nightHeading.copy(size: 22))
                Spacer()
                Button {
                    selecting = false
                    selectedIds.removeAll()
                } label: {
                    Text("取消")
                        .vocaStyle(VocaType.uiStrong.withColor(Palette.text2))
                        .padding(.horizontal, 6)
                        .padding(.vertical, 4)
                }
                .buttonStyle(.plain)
            }
            .frame(height: SessionDrawerSpec.headerHeight)
        } else if searching {
            HStack(spacing: 6) {
                NightField(
                    text: $query,
                    placeholder: "搜索会话",
                    singleLine: true,
                    minHeight: 40
                )
                NightIconButton(
                    icon: FluentIcons.dismiss,
                    accessibilityLabel: "收起搜索",
                    kind: .surface,
                    size: 36,
                    iconSize: 18
                ) {
                    searching = false
                    query = ""
                }
            }
            .frame(height: SessionDrawerSpec.headerHeight)
        } else {
            HStack {
                Text("会话")
                    .vocaStyle(VocaType.nightHeading.copy(size: 24, lineHeight: 30))
                Spacer()
                NightIconButton(
                    icon: FluentIcons.search,
                    accessibilityLabel: "搜索会话",
                    kind: .surface,
                    size: 40,
                    iconSize: 20
                ) {
                    searching = true
                }
            }
            .frame(height: SessionDrawerSpec.headerHeight)
        }
    }
}

private struct SessionRowView: View {
    let record: SessionRecord
    let isCurrent: Bool
    let selecting: Bool
    let checked: Bool
    let onTap: () -> Void
    let onLongPress: () -> Void

    @State private var pressing = false

    private var averageScore: Int? {
        switch (record.pronunciationAvg, record.grammarAvg) {
        case let (p?, g?): return Int((Double(p + g) / 2.0).rounded())
        case let (p?, nil): return p
        case let (nil, g?): return g
        case (nil, nil): return nil
        }
    }

    var body: some View {
        let (modeIcon, modeColor) = practiceModeVisual(record.mode)
        let modeTag: String? = (record.mode == .free) ? nil : record.mode.label
        let title = record.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? UntitledSessionLabel
            : record.name
        let highlightCurrent = isCurrent && !selecting
        let shape = RoundedRectangle(cornerRadius: Radius.drawerRow, style: .continuous)
        let rowFill: Color = {
            if pressing { return highlightCurrent ? Palette.s3 : Palette.s1 }
            return highlightCurrent ? Palette.s2 : Color.clear
        }()

        HStack(spacing: 12) {
            if selecting {
                NightCheck(checked: checked, onToggle: onTap)
            }

            ZStack {
                Circle().fill(modeColor.opacity(0.16))
                FluentIconView(modeIcon, size: 18, tint: modeColor)
            }
            .frame(width: 36, height: 36)

            VStack(alignment: .leading, spacing: 1) {
                Text(title)
                    .font(Font(VocaFonts.inter(size: 15, weight: isCurrent ? 500 : 400, opsz: 16)))
                    .foregroundStyle(Palette.text1)
                    .lineLimit(1)
                    .truncationMode(.tail)

                if let modeTag {
                    Text(modeTag)
                        .vocaStyle(VocaType.nightBody.copy(size: 12, lineHeight: 16, color: Palette.text3))
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            if let avg = averageScore {
                Text("\(avg)")
                    .vocaStyle(VocaType.monoScore.withColor(Palette.nightScoreColor(avg)))
                    .lineLimit(1)
            }
        }
        .padding(.horizontal, 10)
        .frame(maxWidth: .infinity)
        .frame(height: SessionDrawerSpec.nightRowHeight)
        .background(shape.fill(rowFill))
        .overlay {
            if highlightCurrent {
                shape.strokeBorder(Palette.lime.opacity(0.30), lineWidth: 1)
            }
        }
        .clipShape(shape)
        .contentShape(shape)
        .animation(.easeOut(duration: 0.09), value: pressing)
        .onTapGesture(perform: onTap)
        .onLongPressGesture(minimumDuration: 0.4, pressing: { isDown in
            pressing = isDown
        }, perform: onLongPress)
    }
}

private struct SessionRowMenuPopover: View {
    let title: String
    let onRename: () -> Void
    let onBatchSelect: () -> Void
    let onDelete: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Radius.card, style: .continuous)
        VStack(spacing: 2) {
            menuRow(label: "重命名", icon: FluentIcons.edit, tint: Palette.text2, labelColor: Palette.text1, action: onRename)
            menuRow(label: "批量选择", icon: FluentIcons.check, tint: Palette.text2, labelColor: Palette.text1, action: onBatchSelect)
            Rectangle()
                .fill(Palette.strokeSoft)
                .frame(width: 200, height: 1)
                .padding(.vertical, 2)
            menuRow(label: "删除", icon: FluentIcons.delete, tint: Palette.danger, labelColor: Palette.danger, action: onDelete)
        }
        .padding(6)
        .frame(width: SessionDrawerSpec.menuWidth)
        .background(shape.fill(Palette.s2))
        .overlay(shape.strokeBorder(Palette.strokeSoft, lineWidth: 1))
        .clipShape(shape)
        .shadow(color: Palette.shade, radius: 16, x: 0, y: 4)
    }

    private func menuRow(
        label: String,
        icon: FluentIcon,
        tint: Color,
        labelColor: Color,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                FluentIconView(icon, size: 16, tint: tint)
                Text(label)
                    .font(Font(VocaFonts.inter(size: 13, weight: 600, opsz: 16)))
                    .foregroundStyle(labelColor)
                Spacer()
            }
            .padding(.horizontal, 12)
            .frame(maxWidth: .infinity)
            .frame(height: SessionDrawerSpec.menuRowHeight)
            .contentShape(RoundedRectangle(cornerRadius: Radius.chip, style: .continuous))
        }
        .buttonStyle(NightPressableStyle(resting: .clear, cornerRadius: Radius.chip))
    }
}

private struct DrawerBatchBar: View {
    let allSelected: Bool
    let count: Int
    let onSelectAll: () -> Void
    let onDelete: () -> Void

    var body: some View {
        HStack {
            Button(action: onSelectAll) {
                HStack(spacing: 8) {
                    NightCheck(checked: allSelected, onToggle: onSelectAll)
                    Text("全选")
                        .vocaStyle(VocaType.uiStrong)
                }
                .padding(.horizontal, 6)
                .padding(.vertical, 4)
            }
            .buttonStyle(.plain)

            Spacer()

            NightButton(
                label: "删除 \(count) 项",
                kind: .danger,
                size: .medium,
                enabled: count > 0,
                action: onDelete
            )
        }
        .padding(.vertical, 8)
    }
}

/// 抽屉底栏右对齐：`[🔥 N 天] [⚙️]`。
private struct DrawerFooterDock: View {
    let streakDays: Int
    let onSettings: () -> Void
    let onOpenProfile: (() -> Void)?

    var body: some View {
        HStack(spacing: 8) {
            Spacer()
            NightStatChip(
                label: "\(streakDays) 天",
                icon: FluentIcons.fire,
                iconTint: Palette.amber,
                onTap: onOpenProfile
            )
            NightIconButton(
                icon: FluentIcons.settings,
                accessibilityLabel: "设置",
                kind: .surface,
                size: 40,
                iconSize: 20,
                action: onSettings
            )
        }
        .padding(.top, SessionDrawerSpec.dockPadding)
        .padding(.bottom, 4)
    }
}
