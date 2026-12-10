import SwiftUI

// MARK: - 安全区透传环境键

private struct VocaHostSafeAreaInsetsKey: EnvironmentKey {
    static let defaultValue: EdgeInsets? = nil
}

private struct VocaSheetBottomInsetKey: EnvironmentKey {
    static let defaultValue: CGFloat = 0
}

public extension EnvironmentValues {
    /// 宿主容器捕获的真实窗口安全区（含灵动岛、底部指示条与键盘避让），供全出血容器内部恢复安全区。
    var vocaHostSafeAreaInsets: EdgeInsets? {
        get { self[VocaHostSafeAreaInsetsKey.self] }
        set { self[VocaHostSafeAreaInsetsKey.self] = newValue }
    }

    /// 底部半屏面板的真实底部安全区高度，面板卡片背景延展到底边同时内部操作按钮避开 Home 指示条。
    var vocaSheetBottomInset: CGFloat {
        get { self[VocaSheetBottomInsetKey.self] }
        set { self[VocaSheetBottomInsetKey.self] = newValue }
    }
}

// MARK: - 路由渲染对账

private struct RouteRenderEntry: Identifiable, Equatable {
    let route: VocaRoute
    let presentation: RoutePresentation
    var exiting: Bool = false

    var id: String { route.key }

    init(route: VocaRoute, exiting: Bool = false) {
        self.route = route
        self.presentation = route.presentation
        self.exiting = exiting
    }
}

private func reconcileRouteEntries(
    current: [RouteRenderEntry],
    targetOverlayRoutes: [VocaRoute]
) -> [RouteRenderEntry] {
    let targetKeys = Set(targetOverlayRoutes.map(\.key))
    let previousActive = current.filter { !$0.exiting }
    let previousVisibleTop = previousActive.last
    let stillExiting = current.filter { $0.exiting && !targetKeys.contains($0.route.key) }

    var result: [RouteRenderEntry] = targetOverlayRoutes.map { RouteRenderEntry(route: $0, exiting: false) }
    for entry in stillExiting {
        if !result.contains(where: { $0.route.key == entry.route.key }) {
            result.append(entry)
        }
    }
    if let top = previousVisibleTop,
       !targetKeys.contains(top.route.key),
       !result.contains(where: { $0.route.key == top.route.key }) {
        result.append(RouteRenderEntry(route: top.route, exiting: true))
    }
    return result
}

private struct BackdropInfluence {
    let horizontalProgress: CGFloat
    let verticalProgress: CGFloat
}

private func computeBackdropInfluence(
    coveringEntries: [RouteRenderEntry],
    progressOf: (String) -> CGFloat
) -> BackdropInfluence {
    var horizontal: CGFloat = 0
    var vertical: CGFloat = 0
    for entry in coveringEntries {
        let p = max(0, min(1, progressOf(entry.route.key)))
        switch entry.presentation {
        case .horizontal: horizontal = max(horizontal, p)
        case .vertical: vertical = max(vertical, p)
        }
    }
    return BackdropInfluence(horizontalProgress: horizontal, verticalProgress: vertical)
}

// MARK: - 栈式物理弹簧路由宿主

/// 栈式路由宿主：
/// - 根页面（Chat）始终挂载在底层保留全部对话与滚动状态；
/// - 新入栈页面首帧先以 `progress = 0` 落位，下一个主线程周期再启动临界阻尼弹簧滑入，消除同帧闪现；
/// - 左边缘右滑返回挂在未变换的祖先容器上，使用 `simultaneousGesture` 绝不抢占左上角返回按钮，
///   拖动直接驱动 `progressMap[key]`，松手通过 `VocaMotion.velocitySpring` 将真实甩动速度无折角传入弹簧；
/// - 离场清理统一走 `completionCriteria: .logicallyComplete` 与版本计数，杜绝快速连续出入栈竞态。
public struct VocaRouteHost<RootContent: View, OverlayContent: View>: View {
    public let stack: [VocaRoute]
    public let onInteractivePop: () -> Void
    private let rootContent: RootContent
    private let overlayContent: (VocaRoute) -> OverlayContent

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var rendered: [RouteRenderEntry]
    @State private var progressMap: [String: CGFloat]
    @State private var transitionEpoch: [String: Int] = [:]
    @State private var activeEdgeDragKey: String?
    @State private var pendingExitVelocity: [String: Double] = [:]

    private static var edgeStartMaxX: CGFloat { 26 }
    private static var popFractionThreshold: CGFloat { 0.34 }
    private static var popPredictedThreshold: CGFloat { 0.48 }
    private static var popVelocityThresholdPtPerSec: CGFloat { 520 }

    public init(
        stack: [VocaRoute],
        onInteractivePop: @escaping () -> Void = {},
        @ViewBuilder rootContent: () -> RootContent,
        @ViewBuilder overlayContent: @escaping (VocaRoute) -> OverlayContent
    ) {
        self.stack = stack
        self.onInteractivePop = onInteractivePop
        self.rootContent = rootContent()
        self.overlayContent = overlayContent

        let initialOverlays = stack.count > 1 ? Array(stack.dropFirst()) : []
        self._rendered = State(initialValue: initialOverlays.map { RouteRenderEntry(route: $0) })
        var initialProgress: [String: CGFloat] = [:]
        for route in initialOverlays {
            initialProgress[route.key] = 1.0
        }
        self._progressMap = State(initialValue: initialProgress)
    }

    private var targetOverlayRoutes: [VocaRoute] {
        stack.count > 1 ? Array(stack.dropFirst()) : []
    }

    private var topActiveHorizontalRouteKey: String? {
        guard let top = targetOverlayRoutes.last,
              top.presentation == .horizontal,
              rendered.contains(where: { $0.route.key == top.key && !$0.exiting }) else {
            return nil
        }
        return top.key
    }

    private func progressValue(for key: String) -> CGFloat {
        max(0, min(1, progressMap[key] ?? 0))
    }

    public var body: some View {
        GeometryReader { safeProxy in
            let insets = safeProxy.safeAreaInsets
            let screenWidth = safeProxy.size.width + insets.leading + insets.trailing
            let screenHeight = safeProxy.size.height + insets.top + insets.bottom
            let centerX = safeProxy.size.width / 2 + (insets.trailing - insets.leading) / 2
            let centerY = safeProxy.size.height / 2 + (insets.bottom - insets.top) / 2
            let size = CGSize(width: screenWidth, height: screenHeight)

            ZStack {
                // 第 0 层：根对话页常驻底层，透传真实窗口安全区供 DrawerScaffold 全出血卡片与内层内容分别使用
                let rootCovering = coveringEntries(after: -1)
                let rootInfluence = computeBackdropInfluence(coveringEntries: rootCovering) { progressValue(for: $0) }
                let rootCovered = rootCovering.contains { !$0.exiting && progressValue(for: $0.route.key) >= 0.999 }

                rootContent
                    .environment(\.vocaHostSafeAreaInsets, insets)
                    .frame(width: size.width, height: size.height)
                    .modifier(RouteBackdropModifier(influence: rootInfluence, width: size.width))
                    .allowsHitTesting(!rootCovered)
                    .accessibilityHidden(rootCovered)

                // 第 1..N 层：栈内子页与退场顶层页，全屏背景延展至物理边同时内层注入真实安全区
                ForEach(Array(rendered.enumerated()), id: \.element.id) { index, entry in
                    let routeKey = entry.route.key
                    let progress = progressValue(for: routeKey)
                    let above = coveringEntries(after: index)
                    let aboveInfluence = computeBackdropInfluence(coveringEntries: above) { progressValue(for: $0) }
                    let fullyCovered = above.contains { !$0.exiting && progressValue(for: $0.route.key) >= 0.999 }

                    overlayContent(entry.route)
                        .safeAreaPadding(insets)
                        .frame(width: size.width, height: size.height)
                        .background(Palette.bg)
                        .modifier(
                            RouteForegroundModifier(
                                presentation: entry.presentation,
                                progress: progress,
                                containerSize: size
                            )
                        )
                        .modifier(RouteBackdropModifier(influence: aboveInfluence, width: size.width))
                        .allowsHitTesting(!entry.exiting && !fullyCovered && activeEdgeDragKey != routeKey)
                        .accessibilityHidden(entry.exiting || fullyCovered)
                }
            }
            .ignoresSafeArea(.container)
            .frame(width: size.width, height: size.height)
            .clipped()
            // 手势挂在未变换的外层祖先，不阻断左上角返回点击，也不会随子页偏移坐标漂移。
            .simultaneousGesture(edgeBackGesture(width: size.width))
            .position(x: centerX, y: centerY)
        }
        .onChange(of: targetOverlayRoutes) { _, nextTargets in
            syncRoutes(nextTargets)
        }
    }

    private func coveringEntries(after index: Int) -> [RouteRenderEntry] {
        let start = index + 1
        guard start < rendered.count else { return [] }
        let rest = Array(rendered[start...])
        if let firstActive = rest.firstIndex(where: { !$0.exiting }) {
            return Array(rest[...firstActive])
        }
        return rest
    }

    private func syncRoutes(_ nextTargets: [VocaRoute]) {
        let updated = reconcileRouteEntries(current: rendered, targetOverlayRoutes: nextTargets)
        rendered = updated

        for entry in updated {
            let key = entry.route.key
            let isBrandNew = (progressMap[key] == nil)
            let target: CGFloat = entry.exiting ? 0.0 : 1.0
            let duration = (entry.presentation == .horizontal) ? VocaMotion.navDurationSec : VocaMotion.modalDurationSec

            let nextEpoch = (transitionEpoch[key] ?? 0) + 1
            transitionEpoch[key] = nextEpoch

            if isBrandNew {
                progressMap[key] = reduceMotion ? target : 0.0
                if !reduceMotion && target == 1.0 {
                    // 等首帧以 progress=0 提交后再驱动弹簧入场，避免同事务跳过入场动画。
                    DispatchQueue.main.async {
                        guard transitionEpoch[key] == nextEpoch,
                              rendered.contains(where: { $0.route.key == key && !$0.exiting }) else { return }
                        let anim = VocaMotion.velocitySpring(durationSec: duration, initialVelocity: 0)
                        VocaMotion.withMotion(anim, reducedMotion: reduceMotion) {
                            progressMap[key] = 1.0
                        }
                    }
                }
                continue
            }

            let exitVelocity = entry.exiting ? (pendingExitVelocity.removeValue(forKey: key) ?? 0.0) : 0.0
            let anim = VocaMotion.velocitySpring(durationSec: duration, initialVelocity: exitVelocity)

            if entry.exiting {
                VocaMotion.withMotionCompletion(anim, reducedMotion: reduceMotion) {
                    progressMap[key] = 0.0
                } completion: {
                    guard transitionEpoch[key] == nextEpoch else { return }
                    if rendered.contains(where: { $0.route.key == key && $0.exiting }) {
                        rendered.removeAll { $0.route.key == key && $0.exiting }
                        if !rendered.contains(where: { $0.route.key == key }) {
                            progressMap.removeValue(forKey: key)
                            transitionEpoch.removeValue(forKey: key)
                        }
                    }
                }
            } else if progressMap[key] != 1.0 {
                VocaMotion.withMotion(anim, reducedMotion: reduceMotion) {
                    progressMap[key] = 1.0
                }
            }
        }
    }

    private func edgeBackGesture(width: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 6, coordinateSpace: .local)
            .onChanged { value in
                guard width > 0 else { return }
                if activeEdgeDragKey == nil {
                    guard let topKey = topActiveHorizontalRouteKey,
                          value.startLocation.x <= Self.edgeStartMaxX,
                          value.translation.width > 0,
                          value.translation.width > abs(value.translation.height) * 1.15 else {
                        return
                    }
                    activeEdgeDragKey = topKey
                }
                guard let key = activeEdgeDragKey else { return }
                let dx = max(0, value.translation.width)
                var tx = Transaction(animation: nil)
                tx.disablesAnimations = true
                withTransaction(tx) {
                    progressMap[key] = max(0, min(1, 1.0 - dx / width))
                }
            }
            .onEnded { value in
                guard let key = activeEdgeDragKey else { return }
                activeEdgeDragKey = nil
                guard width > 0 else { return }

                let currentFraction = max(0, min(1, value.translation.width / width))
                let predictedFraction = max(0, min(1, value.predictedEndTranslation.width / width))
                let velocityPtPerSec = value.velocity.width
                let shouldPop = currentFraction > Self.popFractionThreshold
                    || predictedFraction > Self.popPredictedThreshold
                    || velocityPtPerSec > Self.popVelocityThresholdPtPerSec
                let currentProgress = progressValue(for: key)
                let valueVelocity = Double(-velocityPtPerSec / width)

                if shouldPop {
                    pendingExitVelocity[key] = VocaMotion.unitSpringVelocity(
                        valueVelocity: valueVelocity,
                        current: currentProgress,
                        target: 0.0
                    )
                    Haptics.light()
                    onInteractivePop()
                } else {
                    let cancelVelocity = VocaMotion.unitSpringVelocity(
                        valueVelocity: valueVelocity,
                        current: currentProgress,
                        target: 1.0
                    )
                    let cancelAnim = VocaMotion.velocitySpring(
                        durationSec: VocaMotion.navDurationSec,
                        initialVelocity: cancelVelocity
                    )
                    VocaMotion.withMotion(cancelAnim, reducedMotion: reduceMotion) {
                        progressMap[key] = 1.0
                    }
                }
            }
    }
}

private struct RouteForegroundModifier: ViewModifier, Animatable {
    let presentation: RoutePresentation
    var progress: CGFloat
    let containerSize: CGSize

    var animatableData: CGFloat {
        get { progress }
        set { progress = newValue }
    }

    func body(content: Content) -> some View {
        let p = max(0, min(1, progress))
        let tx = (presentation == .horizontal) ? (1 - p) * containerSize.width : 0
        let ty = (presentation == .vertical) ? (1 - p) * containerSize.height : 0
        let edgeAlpha: Double = (presentation == .horizontal && p > 0.002 && p < 0.998)
            ? max(0, min(1, Double(1 - (p - 0.5) * (p - 0.5) * 4)))
            : 0

        content
            .overlay(alignment: .leading) {
                if edgeAlpha > 0.001 {
                    ZStack(alignment: .trailing) {
                        LinearGradient(
                            colors: [.clear, Color.black.opacity(0.35 * edgeAlpha)],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                        .frame(width: 18)
                        .offset(x: -18)

                        Rectangle()
                            .fill(Palette.text1.opacity(0.10 * edgeAlpha))
                            .frame(width: 1)
                    }
                    .allowsHitTesting(false)
                }
            }
            .offset(x: tx, y: ty)
    }
}

private struct RouteBackdropModifier: ViewModifier, Animatable {
    var horizontalProgress: CGFloat
    var verticalProgress: CGFloat
    let width: CGFloat

    init(influence: BackdropInfluence, width: CGFloat) {
        self.horizontalProgress = influence.horizontalProgress
        self.verticalProgress = influence.verticalProgress
        self.width = width
    }

    var animatableData: AnimatablePair<CGFloat, CGFloat> {
        get { AnimatablePair(horizontalProgress, verticalProgress) }
        set {
            horizontalProgress = newValue.first
            verticalProgress = newValue.second
        }
    }

    func body(content: Content) -> some View {
        let hp = max(0, min(1, horizontalProgress))
        let vp = max(0, min(1, verticalProgress))
        let tx = -hp * width * VocaMotion.horizontalParallaxRatio
        let scale = 1 - vp * (1 - VocaMotion.modalBackdropScale)
        let scrim = max(Double(hp) * VocaMotion.horizontalScrimAlpha, Double(vp) * VocaMotion.modalScrimAlpha)

        content
            .scaleEffect(scale, anchor: .center)
            .offset(x: tx)
            .overlay {
                if scrim > 0.002 {
                    Color.black.opacity(scrim)
                        .ignoresSafeArea()
                        .allowsHitTesting(false)
                }
            }
    }
}

// MARK: - 底部半屏面板容器

/// 底部半屏面板容器：
/// - 读取面板真实高度做垂直位移，不乘整屏高度浪费前段弹簧行程；
/// - 仅在面板顶部拉手与标题区（76pt）响应下滑关闭，绝不与面板内部 `ScrollView` 抢纵向滚动；
/// - 拖动直接写入单一进度源 `progress`（上拉带橡皮筋阻力，下滑松手无缝传承真实初速度到弹簧，零回跳）。
public struct VocaBottomSheetOverlay<Item, SheetContent: View>: View {
    public let value: Item?
    public let onDismiss: () -> Void
    public let scrimAlpha: Double
    private let sheetContent: (Item) -> SheetContent

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var carried: Item?
    @State private var progress: CGFloat
    @State private var measuredHeight: CGFloat = 480
    @State private var draggingHeader = false
    @State private var pendingExitVelocity: Double = 0
    @State private var epoch: Int = 0

    private static var headerDragHeight: CGFloat { 76 }
    private static var dismissDistancePt: CGFloat { 110 }
    private static var dismissPredictedPt: CGFloat { 220 }
    private static var dismissVelocityPtPerSec: CGFloat { 650 }

    public init(
        value: Item?,
        scrimAlpha: Double = VocaMotion.sheetScrimAlpha,
        onDismiss: @escaping () -> Void,
        @ViewBuilder sheetContent: @escaping (Item) -> SheetContent
    ) {
        self.value = value
        self.scrimAlpha = scrimAlpha
        self.onDismiss = onDismiss
        self.sheetContent = sheetContent
        self._carried = State(initialValue: value)
        self._progress = State(initialValue: value != nil && VocaMotion.prefersReducedMotion ? 1.0 : 0.0)
    }

    private var isVisible: Bool { value != nil }

    public var body: some View {
        let active = value ?? carried
        let mounted = isVisible || carried != nil

        GeometryReader { safeProxy in
            if mounted, let active {
                let insets = safeProxy.safeAreaInsets
                let screenWidth = safeProxy.size.width + insets.leading + insets.trailing
                let screenHeight = safeProxy.size.height + insets.top + insets.bottom
                let centerX = safeProxy.size.width / 2 + (insets.trailing - insets.leading) / 2
                let centerY = safeProxy.size.height / 2 + (insets.bottom - insets.top) / 2
                let effectiveHeight = max(120, min(screenHeight * 0.92, measuredHeight))
                let clampedForScrim = max(0, min(1, progress))
                let sheetOffsetY: CGFloat = {
                    if progress <= 1.0 {
                        return (1.0 - max(0, progress)) * effectiveHeight
                    }
                    // 越过展开终态继续上拉时应用 gesture-guide 橡皮筋阻力。
                    return -VocaMotion.rubberBand(distance: (progress - 1.0) * effectiveHeight, range: 44)
                }()

                ZStack(alignment: .bottom) {
                    Color.black
                        .opacity(Double(clampedForScrim) * scrimAlpha)
                        .ignoresSafeArea()
                        .onTapGesture {
                            if isVisible { onDismiss() }
                        }

                    sheetContent(active)
                        .environment(\.vocaSheetBottomInset, insets.bottom)
                        .frame(maxHeight: screenHeight * 0.90)
                        .onGeometryChange(for: CGFloat.self) { proxy in
                            proxy.size.height
                        } action: { newHeight in
                            if newHeight > 60 {
                                measuredHeight = newHeight
                            }
                        }
                        .offset(y: sheetOffsetY)
                        .allowsHitTesting(isVisible)
                }
                .ignoresSafeArea(.container)
                .frame(width: screenWidth, height: screenHeight)
                // 手势挂在未变换的外层祖先，避免偏移反馈抖动，并严格限定顶部拉手区不抢 ScrollView。
                .simultaneousGesture(
                    headerDismissGesture(
                        screenHeight: screenHeight,
                        sheetHeight: effectiveHeight
                    )
                )
                .position(x: centerX, y: centerY)
            }
        }
        .onAppear {
            if isVisible && progress < 1.0 {
                carried = value
                triggerOpen()
            }
        }
        .onChange(of: isVisible) { _, visible in
            if visible {
                carried = value
                pendingExitVelocity = 0
                triggerOpen()
            } else {
                triggerClose()
            }
        }
    }

    private func triggerOpen() {
        epoch += 1
        let myEpoch = epoch
        if reduceMotion {
            progress = 1.0
            return
        }
        if progress <= 0.001 {
            // 确保挂载首帧以 progress=0 提交后再弹起。
            DispatchQueue.main.async {
                guard epoch == myEpoch, isVisible else { return }
                let anim = VocaMotion.velocitySpring(durationSec: VocaMotion.modalDurationSec, initialVelocity: 0)
                VocaMotion.withMotion(anim, reducedMotion: reduceMotion) {
                    progress = 1.0
                }
            }
        } else {
            let anim = VocaMotion.velocitySpring(durationSec: VocaMotion.modalDurationSec, initialVelocity: 0)
            VocaMotion.withMotion(anim, reducedMotion: reduceMotion) {
                progress = 1.0
            }
        }
    }

    private func triggerClose() {
        epoch += 1
        let myEpoch = epoch
        let vel = pendingExitVelocity
        pendingExitVelocity = 0
        let anim = VocaMotion.velocitySpring(durationSec: VocaMotion.modalDurationSec, initialVelocity: vel)
        VocaMotion.withMotionCompletion(anim, reducedMotion: reduceMotion) {
            progress = 0.0
        } completion: {
            guard epoch == myEpoch, !isVisible else { return }
            carried = nil
        }
    }

    private func headerDismissGesture(screenHeight: CGFloat, sheetHeight: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 8, coordinateSpace: .local)
            .onChanged { val in
                guard isVisible, sheetHeight > 0 else { return }
                if !draggingHeader {
                    // 仅当起手落在未变换面板顶部拉手/标题区域（76pt）且纵向主导时接管，不与内部 ScrollView 抢滚动。
                    let sheetTopY = screenHeight - sheetHeight
                    let localY = val.startLocation.y - sheetTopY
                    guard localY >= -8 && localY <= Self.headerDragHeight else { return }
                    guard abs(val.translation.height) > abs(val.translation.width) else { return }
                    draggingHeader = true
                }
                let dy = val.translation.height
                var tx = Transaction(animation: nil)
                tx.disablesAnimations = true
                withTransaction(tx) {
                    progress = 1.0 - (dy / sheetHeight)
                }
            }
            .onEnded { val in
                guard draggingHeader else { return }
                draggingHeader = false
                guard isVisible, sheetHeight > 0 else { return }

                let dy = val.translation.height
                let predictedY = val.predictedEndTranslation.height
                let velocityY = val.velocity.height
                let shouldDismiss = dy > Self.dismissDistancePt
                    || predictedY > Self.dismissPredictedPt
                    || velocityY > Self.dismissVelocityPtPerSec
                let valueVelocity = Double(-velocityY / sheetHeight)

                if shouldDismiss {
                    pendingExitVelocity = VocaMotion.unitSpringVelocity(
                        valueVelocity: valueVelocity,
                        current: progress,
                        target: 0.0
                    )
                    onDismiss()
                } else {
                    let snapVelocity = VocaMotion.unitSpringVelocity(
                        valueVelocity: valueVelocity,
                        current: progress,
                        target: 1.0
                    )
                    let anim = VocaMotion.velocitySpring(
                        durationSec: VocaMotion.modalDurationSec,
                        initialVelocity: snapVelocity
                    )
                    VocaMotion.withMotion(anim, reducedMotion: reduceMotion) {
                        progress = 1.0
                    }
                }
            }
    }
}

// MARK: - 独立全屏模态覆盖层

/// 独立全屏模态覆盖层（如全屏跟读、首装引导）：
/// 支持 `startSettled` 冷启动直达终态、自带暗幕压暗、首帧落位后再弹簧升起，以及基于动画完成回调的安全清理。
public struct VocaModalOverlay<Item, Content: View>: View {
    public let value: Item?
    public let startSettled: Bool
    private let content: (Item) -> Content

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @State private var carried: Item?
    @State private var progress: CGFloat
    @State private var epoch: Int = 0

    public init(
        value: Item?,
        startSettled: Bool = false,
        @ViewBuilder content: @escaping (Item) -> Content
    ) {
        self.value = value
        self.startSettled = startSettled
        self.content = content
        self._carried = State(initialValue: value)
        let settled = value != nil && (startSettled || VocaMotion.prefersReducedMotion)
        self._progress = State(initialValue: settled ? 1.0 : 0.0)
    }

    private var isVisible: Bool { value != nil }

    public var body: some View {
        let active = value ?? carried
        let mounted = isVisible || carried != nil

        GeometryReader { safeProxy in
            if mounted, let active {
                let insets = safeProxy.safeAreaInsets
                let screenWidth = safeProxy.size.width + insets.leading + insets.trailing
                let screenHeight = safeProxy.size.height + insets.top + insets.bottom
                let centerX = safeProxy.size.width / 2 + (insets.trailing - insets.leading) / 2
                let centerY = safeProxy.size.height / 2 + (insets.bottom - insets.top) / 2
                let p = max(0, min(1, progress))

                ZStack {
                    if p > 0.002 {
                        Color.black
                            .opacity(Double(p) * VocaMotion.modalScrimAlpha)
                            .ignoresSafeArea()
                            .allowsHitTesting(false)
                    }

                    content(active)
                        .safeAreaPadding(insets)
                        .frame(width: screenWidth, height: screenHeight)
                        .background(Palette.bg)
                        .offset(y: (1 - p) * screenHeight)
                        .allowsHitTesting(isVisible)
                }
                .ignoresSafeArea(.container)
                .frame(width: screenWidth, height: screenHeight)
                .position(x: centerX, y: centerY)
            }
        }
        .onAppear {
            if isVisible && progress < 1.0 {
                carried = value
                triggerOpen()
            }
        }
        .onChange(of: isVisible) { _, visible in
            if visible {
                carried = value
                triggerOpen()
            } else {
                triggerClose()
            }
        }
    }

    private func triggerOpen() {
        epoch += 1
        let myEpoch = epoch
        if reduceMotion {
            progress = 1.0
            return
        }
        if progress <= 0.001 {
            DispatchQueue.main.async {
                guard epoch == myEpoch, isVisible else { return }
                let anim = VocaMotion.velocitySpring(durationSec: VocaMotion.modalDurationSec, initialVelocity: 0)
                VocaMotion.withMotion(anim, reducedMotion: reduceMotion) {
                    progress = 1.0
                }
            }
        } else {
            let anim = VocaMotion.velocitySpring(durationSec: VocaMotion.modalDurationSec, initialVelocity: 0)
            VocaMotion.withMotion(anim, reducedMotion: reduceMotion) {
                progress = 1.0
            }
        }
    }

    private func triggerClose() {
        epoch += 1
        let myEpoch = epoch
        let anim = VocaMotion.velocitySpring(durationSec: VocaMotion.modalDurationSec, initialVelocity: 0)
        VocaMotion.withMotionCompletion(anim, reducedMotion: reduceMotion) {
            progress = 0.0
        } completion: {
            guard epoch == myEpoch, !isVisible else { return }
            carried = nil
        }
    }
}
