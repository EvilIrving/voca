import StoreKit
import SwiftUI

/// F2 订阅页（iOS Apple StoreKit 2 纯订阅专版）：
/// - 仅保留 3 档按月自动续期订阅（轻练月卡 / 高频月卡 / 畅练月卡），价格全部以 StoreKit 本地化 `Product.displayPrice` 为准；
/// - 内置已付款待入账确认态卡片与手动重试入口，购买流程拆分为「等待确认支付」与「已付款，正在入账」两阶段；
/// - 辅助操作统一调用 SwiftUI 原生 `.offerCodeRedemption` 与 `.manageSubscriptionsSheet`，底部附完整自动续期披露与协议直达链接。
public struct TopupScreen: View {
    public let signedIn: Bool
    public let credits: Int64
    public let storeProducts: [Product]
    public let loadingProducts: Bool
    public let productsError: String?
    public let introEligibleProductIds: Set<String>
    public let subscriptionPlans: [SubscriptionPlanOption]
    public let billing: HostedBillingState
    public let purchaseStage: PurchaseStage
    public let pendingSettlement: PendingAppleSettlement?
    public let onDismiss: () -> Void
    public let onOpenLogin: () -> Void
    public let onLoadProducts: () async -> Void
    public let onSubscribe: (String) -> Void
    public let onRetryPending: () -> Void
    public let onRestorePurchases: () -> Void
    public let onOfferCodeRedeemed: () -> Void
    public let onManageSubscriptionsDismissed: () -> Void

    @State private var selectedProductId: String = AppleIAPProductIDs.subLite
    @State private var showingManageSubscriptions = false
    @State private var showingOfferCodeSheet = false

    public init(
        signedIn: Bool,
        credits: Int64,
        storeProducts: [Product] = [],
        loadingProducts: Bool = false,
        productsError: String? = nil,
        introEligibleProductIds: Set<String> = [],
        subscriptionPlans: [SubscriptionPlanOption] = HostedBillingState.defaultSubscriptionPlans,
        billing: HostedBillingState = HostedBillingState(),
        purchaseStage: PurchaseStage = .idle,
        pendingSettlement: PendingAppleSettlement? = nil,
        onDismiss: @escaping () -> Void,
        onOpenLogin: @escaping () -> Void = {},
        onLoadProducts: @escaping () async -> Void = {},
        onSubscribe: @escaping (String) -> Void = { _ in },
        onRetryPending: @escaping () -> Void = {},
        onRestorePurchases: @escaping () -> Void = {},
        onOfferCodeRedeemed: @escaping () -> Void = {},
        onManageSubscriptionsDismissed: @escaping () -> Void = {}
    ) {
        self.signedIn = signedIn
        self.credits = credits
        self.storeProducts = storeProducts
        self.loadingProducts = loadingProducts
        self.productsError = productsError
        self.introEligibleProductIds = introEligibleProductIds
        self.subscriptionPlans = subscriptionPlans.isEmpty ? HostedBillingState.defaultSubscriptionPlans : subscriptionPlans
        self.billing = billing
        self.purchaseStage = purchaseStage
        self.pendingSettlement = pendingSettlement
        self.onDismiss = onDismiss
        self.onOpenLogin = onOpenLogin
        self.onLoadProducts = onLoadProducts
        self.onSubscribe = onSubscribe
        self.onRetryPending = onRetryPending
        self.onRestorePurchases = onRestorePurchases
        self.onOfferCodeRedeemed = onOfferCodeRedeemed
        self.onManageSubscriptionsDismissed = onManageSubscriptionsDismissed
    }

    private var effectivePlans: [SubscriptionPlanOption] {
        billing.subscriptionPlans.isEmpty ? subscriptionPlans : billing.subscriptionPlans
    }

    private var activeSub: ActiveSubscription? {
        billing.subscription?.isLive == true ? billing.subscription : nil
    }

    private var selectedProduct: Product? {
        storeProducts.first(where: { $0.id == selectedProductId }) ?? storeProducts.first
    }

    private var isInteractionLocked: Bool {
        purchaseStage.isActive
    }

    private func planMeta(for product: Product) -> SubscriptionPlanOption? {
        if let byProduct = effectivePlans.first(where: { $0.appleProductId == product.id }) {
            return byProduct
        }
        if let planId = AppleIAPProductIDs.subscriptionPlanId(forProductId: product.id) {
            return effectivePlans.first(where: { $0.id == planId })
        }
        return nil
    }

    private func savingsBadge(for product: Product, meta: SubscriptionPlanOption?) -> String? {
        if let sub = activeSub, sub.planId == meta?.id {
            return "当前"
        }
        if introEligibleProductIds.contains(product.id),
           product.subscription?.introductoryOffer != nil {
            return "首期优惠"
        }
        if product.id == AppleIAPProductIDs.subLite {
            return "推荐"
        }
        guard let liteProduct = storeProducts.first(where: { $0.id == AppleIAPProductIDs.subLite }),
              let liteMeta = planMeta(for: liteProduct),
              let thisMeta = meta,
              liteMeta.creditsPerCycle > 0,
              thisMeta.creditsPerCycle > 0 else {
            return meta?.tag
        }
        let liteUnit = NSDecimalNumber(decimal: liteProduct.price).doubleValue / Double(liteMeta.creditsPerCycle)
        let thisUnit = NSDecimalNumber(decimal: product.price).doubleValue / Double(thisMeta.creditsPerCycle)
        guard liteUnit > 0, thisUnit > 0, thisUnit < liteUnit else { return nil }
        let pct = Int(((liteUnit - thisUnit) / liteUnit * 100.0).rounded())
        return pct >= 5 ? "省 \(pct)%" : nil
    }

    private func introOfferSubtitle(for product: Product) -> String? {
        guard introEligibleProductIds.contains(product.id),
              let offer = product.subscription?.introductoryOffer else {
            return nil
        }
        switch offer.paymentMode {
        case .freeTrial:
            return "首期免费试用，之后 \(product.displayPrice)/月"
        case .payAsYouGo, .payUpFront:
            return "首期 \(offer.displayPrice)，之后 \(product.displayPrice)/月"
        default:
            return nil
        }
    }

    public var body: some View {
        NightAmbientCanvas {
            VStack(spacing: 0) {
                NightTopBar(
                    kind: .back,
                    title: "订阅",
                    onLeadingClick: {
                        if !purchaseStage.isVerifyingServer {
                            onDismiss()
                        }
                    }
                )
                .opacity(purchaseStage.isVerifyingServer ? 0.45 : 1.0)

                ScrollView(showsIndicators: false) {
                    VStack(alignment: .leading, spacing: 0) {
                        Spacer().frame(height: 6)

                        Text(formatNightCredits(credits))
                            .vocaStyle(
                                VocaType.nightMetric.copy(size: 52, lineHeight: 58, tracking: -1.04, color: Palette.lime)
                            )
                            .contentTransition(.numericText())
                            .padding(.horizontal, 4)

                        Spacer().frame(height: 4)

                        HStack(spacing: 10) {
                            Text("Credits · ≈ \(HostedSettings.estimateMinutes(credits)) 分钟")
                                .font(Font(VocaFonts.inter(size: 14, weight: 500, opsz: 16)))
                                .foregroundStyle(Palette.text3)

                            if billing.subscriptionCredits > 0 {
                                Text("月卡 \(formatNightCredits(billing.subscriptionCredits)) · 通用 \(formatNightCredits(billing.permanentCredits))")
                                    .font(Font(VocaFonts.inter(size: 12, weight: 500, opsz: 16)))
                                    .foregroundStyle(Palette.text4)
                                    .lineLimit(1)
                                    .truncationMode(.tail)
                            }
                        }
                        .padding(.horizontal, 6)

                        if let pending = pendingSettlement {
                            Spacer().frame(height: 14)
                            PendingSettlementCard(
                                pending: pending,
                                verifying: purchaseStage.isVerifyingServer,
                                onRetry: onRetryPending
                            )
                            .transition(.move(edge: .top).combined(with: .opacity))
                        }

                        if let activeSub {
                            Spacer().frame(height: 16)
                            ActiveAppleSubscriptionCard(
                                sub: activeSub,
                                busy: isInteractionLocked,
                                onManage: { showingManageSubscriptions = true }
                            )
                        }

                        Spacer().frame(height: 16)

                        subscriptionTierSection

                        Spacer().frame(height: 14)

                        secondaryActionsRow

                        Spacer().frame(height: 12)

                        disclosureAndLegalSection

                        Spacer().frame(height: 16)
                    }
                    .padding(.horizontal, 20)
                }

                bottomCtaBar
                    .padding(.horizontal, 24)
                    .padding(.vertical, 14)
            }
        }
        .animation(VocaMotion.resolve(VocaMotion.popup), value: pendingSettlement)
        .animation(VocaMotion.resolve(VocaMotion.popup), value: selectedProductId)
        .manageSubscriptionsSheet(isPresented: $showingManageSubscriptions)
        .offerCodeRedemption(isPresented: $showingOfferCodeSheet) { result in
            if case .success = result {
                onOfferCodeRedeemed()
            }
        }
        .onChange(of: showingManageSubscriptions) { wasPresented, isPresented in
            if wasPresented && !isPresented {
                onManageSubscriptionsDismissed()
            }
        }
        .task {
            if storeProducts.isEmpty && !loadingProducts {
                await onLoadProducts()
            }
            alignDefaultSelection()
        }
        .onChange(of: storeProducts.map(\.id)) { _, _ in
            alignDefaultSelection()
        }
    }

    private func alignDefaultSelection() {
        if let active = activeSub,
           let activePid = AppleIAPProductIDs.productId(forSubscriptionPlanId: active.planId),
           storeProducts.contains(where: { $0.id == activePid }) {
            selectedProductId = activePid
            return
        }
        if !storeProducts.contains(where: { $0.id == selectedProductId }),
           let first = storeProducts.first {
            selectedProductId = first.id
        }
    }

    @ViewBuilder
    private var subscriptionTierSection: some View {
        if loadingProducts && storeProducts.isEmpty {
            VStack(spacing: 10) {
                ForEach(0..<3, id: \.self) { _ in
                    SubscriptionSkeletonCard()
                }
            }
        } else if storeProducts.isEmpty {
            NightCard(fill: Palette.s1, borderColor: Palette.strokeSoft, radius: 24, padding: 18) {
                VStack(alignment: .leading, spacing: 12) {
                    Text(productsError ?? "暂无法获取 App Store 订阅方案，请检查网络后重试")
                        .font(Font(VocaFonts.inter(size: 14, weight: 500, opsz: 16)))
                        .foregroundStyle(Palette.text2)
                        .fixedSize(horizontal: false, vertical: true)

                    NightButton(
                        label: "重新加载",
                        kind: .secondary,
                        size: .medium,
                        icon: FluentIcons.sync,
                        enabled: !loadingProducts
                    ) {
                        Task { await onLoadProducts() }
                    }
                }
            }
        } else {
            VStack(spacing: 10) {
                ForEach(storeProducts, id: \.id) { product in
                    let meta = planMeta(for: product)
                    let title = meta?.name ?? product.displayName
                    let creditsText: String = {
                        if let intro = introOfferSubtitle(for: product) {
                            return intro
                        }
                        if let meta {
                            return "\(formatNightCredits(meta.creditsPerCycle)) Credits/月 · ≈ \(formatDurationBrief(minutes: meta.estimatedMinutes))"
                        }
                        return product.description
                    }()
                    let badge = savingsBadge(for: product, meta: meta)
                    SubscriptionTierCard(
                        name: title,
                        creditsLabel: creditsText,
                        price: "\(product.displayPrice)/月",
                        tag: badge,
                        selected: product.id == selectedProduct?.id,
                        enabled: !isInteractionLocked
                    ) {
                        Haptics.selection()
                        VocaMotion.withMotion(VocaMotion.popup) {
                            selectedProductId = product.id
                        }
                    }
                }
            }
        }
    }

    private var secondaryActionsRow: some View {
        HStack(spacing: 8) {
            secondaryLinkButton(label: "兑换优惠码", icon: FluentIcons.gift, enabled: !isInteractionLocked) {
                showingOfferCodeSheet = true
            }

            Text("·")
                .font(Font(VocaFonts.inter(size: 13, weight: 600, opsz: 16)))
                .foregroundStyle(Palette.text4)

            secondaryLinkButton(label: "恢复购买", icon: FluentIcons.sync, enabled: signedIn && !isInteractionLocked) {
                onRestorePurchases()
            }

            Text("·")
                .font(Font(VocaFonts.inter(size: 13, weight: 600, opsz: 16)))
                .foregroundStyle(Palette.text4)

            secondaryLinkButton(label: "管理订阅", icon: FluentIcons.settings, enabled: !isInteractionLocked) {
                showingManageSubscriptions = true
            }
        }
        .frame(maxWidth: .infinity)
    }

    private func secondaryLinkButton(
        label: String,
        icon: FluentIcon,
        enabled: Bool,
        action: @escaping () -> Void
    ) -> some View {
        Button {
            guard enabled else { return }
            action()
        } label: {
            HStack(spacing: 5) {
                FluentIconView(icon, size: 14, tint: Palette.text2)
                Text(label)
                    .font(Font(VocaFonts.inter(size: 13, weight: 600, opsz: 16)))
                    .foregroundStyle(Palette.text2)
                    .lineLimit(1)
            }
            .frame(height: 40)
            .padding(.horizontal, 6)
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1.0 : 0.42)
    }

    private var disclosureAndLegalSection: some View {
        VStack(spacing: 8) {
            VStack(spacing: 3) {
                Text("确认订阅后将从你的 Apple ID 账户扣款。")
                Text("订阅将按月自动续期，除非在当前周期结束前至少 24 小时取消。可随时在系统订阅设置中管理或取消。")
            }
            .font(Font(VocaFonts.inter(size: 11.5, weight: 400, opsz: 16)))
            .foregroundStyle(Palette.text4)
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
            .padding(.horizontal, 6)

            HStack(spacing: 12) {
                Link("服务条款", destination: LegalContent.termsURL)
                Text("·")
                    .foregroundStyle(Palette.text4)
                Link("隐私政策", destination: LegalContent.privacyURL)
            }
            .font(Font(VocaFonts.inter(size: 12, weight: 500, opsz: 16)))
            .foregroundStyle(Palette.text3)
            .frame(maxWidth: .infinity)
        }
    }

    @ViewBuilder
    private var bottomCtaBar: some View {
        if !signedIn {
            NightButton(
                label: "登录后订阅",
                kind: .primary,
                size: .large,
                fullWidth: true,
                action: onOpenLogin
            )
        } else if activeSub?.status == "PAST_DUE" && !isInteractionLocked {
            NightButton(
                label: "处理账单",
                kind: .primary,
                size: .large,
                fullWidth: true
            ) {
                showingManageSubscriptions = true
            }
        } else {
            let chosen = selectedProduct
            let chosenMeta = chosen.flatMap { planMeta(for: $0) }
            let isCurrent = chosen != nil && activeSub?.planId == chosenMeta?.id
            let label: String = {
                switch purchaseStage {
                case .requestingStoreKit:
                    return "等待确认支付"
                case .verifyingServer:
                    return "已付款，正在入账"
                case .restoring:
                    return "正在恢复订阅"
                case .idle:
                    guard let chosen else {
                        return loadingProducts ? "加载方案中" : "暂无法订阅"
                    }
                    if isCurrent { return "当前方案生效中" }
                    if introEligibleProductIds.contains(chosen.id),
                       chosen.subscription?.introductoryOffer?.paymentMode == .freeTrial {
                        return "开启免费试用 · 之后 \(chosen.displayPrice)/月"
                    }
                    if activeSub != nil { return "切换方案 · \(chosen.displayPrice)/月" }
                    return "订阅 · \(chosen.displayPrice)/月"
                }
            }()
            let enabled = !isInteractionLocked && chosen != nil && !isCurrent

            NightButton(
                label: label,
                kind: .primary,
                size: .large,
                enabled: enabled,
                busy: isInteractionLocked,
                fullWidth: true
            ) {
                if let chosen {
                    onSubscribe(chosen.id)
                }
            }
            .contentTransition(.numericText())
            .animation(VocaMotion.resolve(VocaMotion.popup), value: label)
        }
    }
}

// MARK: - 已付款待入账确认卡片

private struct PendingSettlementCard: View {
    let pending: PendingAppleSettlement
    let verifying: Bool
    let onRetry: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        let accent = verifying ? Palette.lime : Palette.amber

        HStack(spacing: 12) {
            if verifying {
                NightSpinner(color: Palette.lime, size: 18)
            } else {
                FluentIconView(FluentIcons.sync, size: 18, tint: Palette.amber)
            }

            VStack(alignment: .leading, spacing: 2) {
                Text(verifying ? "已付款，正在入账确认" : "付款已完成，等待入账确认")
                    .font(Font(VocaFonts.inter(size: 14, weight: 600, opsz: 16)))
                    .foregroundStyle(Palette.text1)
                    .lineLimit(1)
                if let msg = pending.failureMessage, !msg.isEmpty, !verifying {
                    Text(msg)
                        .font(Font(VocaFonts.inter(size: 12, weight: 400, opsz: 16)))
                        .foregroundStyle(Palette.text3)
                        .lineLimit(2)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            if !verifying {
                NightButton(
                    label: "重新确认",
                    kind: .tint,
                    size: .medium,
                    action: onRetry
                )
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(shape.fill(accent.opacity(0.10)))
        .overlay(shape.strokeBorder(accent.opacity(0.45), lineWidth: 1))
    }
}

// MARK: - 生效中月卡卡片

private struct ActiveAppleSubscriptionCard: View {
    let sub: ActiveSubscription
    let busy: Bool
    let onManage: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 24, style: .continuous)
        let progress: CGFloat = sub.periodCredits > 0
            ? CGFloat(max(0.0, min(1.0, Double(sub.remainingCredits) / Double(sub.periodCredits))))
            : 0
        let statusColor: Color = {
            if sub.status == "PAST_DUE" { return Palette.danger }
            if sub.cancelAtPeriodEnd { return Palette.amber }
            return Palette.lime
        }()
        let statusText: String = {
            if sub.status == "PAST_DUE" { return "宽限中" }
            if sub.cancelAtPeriodEnd { return "待取消" }
            return "生效中"
        }()
        let planName = sub.planName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "连续月卡"
            : sub.planName
        let dateText: String = {
            guard sub.currentPeriodEndSec > 0 else { return "" }
            let md = formatShortMonthDay(sub.currentPeriodEndSec)
            return sub.cancelAtPeriodEnd ? "\(md) 到期" : "\(md) 续费"
        }()
        let summaryText = dateText.isEmpty
            ? "\(formatNightCredits(sub.remainingCredits)) / \(formatNightCredits(sub.periodCredits))"
            : "\(formatNightCredits(sub.remainingCredits)) / \(formatNightCredits(sub.periodCredits)) · \(dateText)"

        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                Text(planName)
                    .font(Font(VocaFonts.inter(size: 17, weight: 700, opsz: 16)))
                    .foregroundStyle(Palette.text1)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
                NightPill(
                    label: statusText,
                    fill: statusColor.opacity(0.16),
                    contentColor: statusColor,
                    height: 24,
                    horizontalPadding: 10,
                    fontSize: 11,
                    fontWeight: 700
                )
            }

            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    Capsule().fill(Palette.s2)
                    Capsule()
                        .fill(Palette.lime)
                        .frame(width: geo.size.width * progress)
                        .animation(VocaMotion.resolve(VocaMotion.popup), value: progress)
                }
            }
            .frame(height: 6)

            HStack(spacing: 8) {
                Text(summaryText)
                    .font(Font(VocaFonts.inter(size: 12, weight: 500, opsz: 16)))
                    .foregroundStyle(Palette.text3)
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .frame(maxWidth: .infinity, alignment: .leading)

                NightButton(
                    label: "管理订阅",
                    kind: .secondary,
                    size: .medium,
                    enabled: !busy,
                    action: onManage
                )
            }

            if !sub.pendingPlanName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                NightPill(
                    label: "下期切换 \(sub.pendingPlanName)",
                    fill: Palette.s2,
                    contentColor: Palette.lavender,
                    height: 24,
                    horizontalPadding: 10,
                    fontSize: 11,
                    fontWeight: 700
                )
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(shape.fill(Palette.lime.opacity(0.08)))
        .overlay(shape.strokeBorder(statusColor.opacity(0.55), lineWidth: 1.2))
    }
}

// MARK: - 订阅档位卡片（含按压下沉压暗与荧光渐进过渡）

private struct SubscriptionCardPressStyle: ButtonStyle {
    let selected: Bool
    let enabled: Bool

    func makeBody(configuration: Configuration) -> some View {
        let pressed = configuration.isPressed && enabled
        let shape = RoundedRectangle(cornerRadius: 24, style: .continuous)
        let baseFill = selected ? Palette.lime.opacity(0.08) : Palette.s1
        let fill = pressed ? Palette.darken(baseFill, amount: 0.08) : baseFill
        let borderColor = selected ? Palette.lime.opacity(0.90) : Palette.text1.opacity(0.07)
        let borderWidth: CGFloat = selected ? 1.5 : 1.0

        configuration.label
            .background(shape.fill(fill))
            .overlay(shape.strokeBorder(borderColor, lineWidth: borderWidth))
            .clipShape(shape)
            .nightGlow(color: Palette.lime, alpha: selected ? 0.18 : 0.0, radius: 18)
            .offset(y: pressed ? 2 : 0)
            .opacity(enabled ? 1.0 : 0.62)
            .animation(.easeOut(duration: 0.09), value: pressed)
            .animation(VocaMotion.resolve(VocaMotion.popup), value: selected)
    }
}

private struct SubscriptionTierCard: View {
    let name: String
    let creditsLabel: String
    let price: String
    let tag: String?
    let selected: Bool
    let enabled: Bool
    let onTap: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 24, style: .continuous)

        Button {
            guard enabled else { return }
            onTap()
        } label: {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 8) {
                        Text(name)
                            .font(Font(VocaFonts.inter(size: 16, weight: 700, opsz: 16)))
                            .foregroundStyle(Palette.text1)
                            .lineLimit(1)
                        if let tag, !tag.isEmpty {
                            NightPill(
                                label: tag,
                                fill: tag == "当前" ? Palette.lime : Palette.pink,
                                contentColor: Palette.bg,
                                height: 22,
                                horizontalPadding: 8,
                                fontSize: 11,
                                fontWeight: 700
                            )
                        }
                    }
                    Text(creditsLabel)
                        .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                        .foregroundStyle(Palette.text3)
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                Text(price)
                    .vocaStyle(
                        VocaType.nightMetric.copy(
                            size: 20,
                            lineHeight: 26,
                            tracking: -0.2,
                            color: selected ? Palette.lime : Palette.text1
                        )
                    )
                    .lineLimit(1)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 16)
            .frame(maxWidth: .infinity)
            .contentShape(shape)
        }
        .buttonStyle(SubscriptionCardPressStyle(selected: selected, enabled: enabled))
        .disabled(!enabled)
    }
}

private struct SubscriptionSkeletonCard: View {
    @State private var pulse = false

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 24, style: .continuous)
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 8) {
                Capsule()
                    .fill(Palette.s2)
                    .frame(width: 96, height: 16)
                Capsule()
                    .fill(Palette.s2)
                    .frame(width: 164, height: 12)
            }
            Spacer()
            Capsule()
                .fill(Palette.s2)
                .frame(width: 72, height: 20)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 18)
        .frame(maxWidth: .infinity)
        .background(shape.fill(Palette.s1))
        .overlay(shape.strokeBorder(Palette.text1.opacity(0.06), lineWidth: 1))
        .opacity(pulse ? 0.55 : 0.95)
        .onAppear {
            guard !VocaMotion.prefersReducedMotion else { return }
            withAnimation(.easeInOut(duration: 0.9).repeatForever(autoreverses: true)) {
                pulse = true
            }
        }
    }
}

// MARK: - F3 订阅成功页（含 VocaMotion.celebration 弹性入场动效）

public struct TopupSuccessScreen: View {
    public let addedCredits: Int64
    public let totalCredits: Int64
    public let kind: TopupSuccessKind
    public let detail: String
    public let onDone: () -> Void

    @State private var appeared = false

    public init(
        addedCredits: Int64,
        totalCredits: Int64,
        kind: TopupSuccessKind = .subscription,
        detail: String = "",
        onDone: @escaping () -> Void
    ) {
        self.addedCredits = addedCredits
        self.totalCredits = totalCredits
        self.kind = kind
        self.detail = detail
        self.onDone = onDone
    }

    public var body: some View {
        let heroText = "+\(formatNightCredits(addedCredits))"
        let cleanDetail = detail.trimmingCharacters(in: .whitespacesAndNewlines)
        let subText = cleanDetail.isEmpty ? "连续月卡已生效" : cleanDetail

        NightAmbientCanvas(
            topGlowColor: Palette.lime,
            topGlowAlpha: 0.28,
            bottomGlowColor: Palette.lime,
            bottomGlowAlpha: 0.22
        ) {
            ZStack {
                Canvas { context, size in
                    let dots: [(CGPoint, CGFloat, Color)] = [
                        (CGPoint(x: size.width * 0.14, y: size.height * 0.25), 6, Palette.lime),
                        (CGPoint(x: size.width * 0.84, y: size.height * 0.23), 5, Palette.pink),
                        (CGPoint(x: size.width * 0.22, y: size.height * 0.53), 4.5, Palette.lavender),
                        (CGPoint(x: size.width * 0.81, y: size.height * 0.54), 5.5, Palette.amber),
                        (CGPoint(x: size.width * 0.50, y: size.height * 0.19), 3.5, Palette.lime),
                    ]
                    for (center, radius, color) in dots {
                        let glowR = radius * 3.2
                        let glowRect = CGRect(x: center.x - glowR, y: center.y - glowR, width: glowR * 2, height: glowR * 2)
                        context.fill(
                            Path(ellipseIn: glowRect),
                            with: .radialGradient(
                                Gradient(colors: [color.opacity(0.55), .clear]),
                                center: center,
                                startRadius: 0,
                                endRadius: glowR
                            )
                        )
                        let rect = CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)
                        context.fill(Path(ellipseIn: rect), with: .color(color))
                    }

                    let sqCenter = CGPoint(x: size.width * 0.31, y: size.height * 0.22)
                    context.drawLayer { layer in
                        layer.translateBy(x: sqCenter.x, y: sqCenter.y)
                        layer.rotate(by: .degrees(30))
                        let rect = CGRect(x: -9, y: -9, width: 18, height: 18)
                        layer.fill(Path(roundedRect: rect, cornerRadius: 4), with: .color(Palette.lavender))
                    }
                }
                .ignoresSafeArea()
                .allowsHitTesting(false)
                .scaleEffect(appeared ? 1.0 : 0.86)
                .opacity(appeared ? 1.0 : 0.0)

                VStack(spacing: 0) {
                    Spacer()

                    ZStack {
                        Circle().fill(Palette.lime)
                        FluentIconView(FluentIcons.check, size: 24, tint: Palette.bg)
                    }
                    .frame(width: 48, height: 48)
                    .nightGlow(color: Palette.lime, alpha: 0.55, radius: 24)
                    .scaleEffect(appeared ? 1.0 : 0.52)
                    .opacity(appeared ? 1.0 : 0.0)

                    Spacer().frame(height: 22)

                    Text(heroText)
                        .vocaStyle(VocaType.nightMetric.withColor(Palette.lime))
                        .scaleEffect(appeared ? 1.0 : 0.88)
                        .offset(y: appeared ? 0 : 14)
                        .opacity(appeared ? 1.0 : 0.0)

                    Spacer().frame(height: 8)

                    Text(subText)
                        .font(Font(VocaFonts.inter(size: 16, weight: 600, opsz: 16)))
                        .foregroundStyle(Palette.text3)
                        .offset(y: appeared ? 0 : 10)
                        .opacity(appeared ? 1.0 : 0.0)

                    Spacer().frame(height: 24)

                    HStack(spacing: 8) {
                        Text("余额")
                            .font(Font(VocaFonts.inter(size: 13, weight: 500, opsz: 16)))
                            .foregroundStyle(Palette.text3)
                        Text("\(formatNightCredits(totalCredits)) · ≈ \(HostedSettings.estimateMinutes(totalCredits)) 分钟")
                            .font(Font(VocaFonts.inter(size: 13, weight: 600, opsz: 16)))
                            .foregroundStyle(Palette.text1)
                    }
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .background(Capsule().fill(Palette.s1))
                    .offset(y: appeared ? 0 : 10)
                    .opacity(appeared ? 1.0 : 0.0)

                    Spacer()

                    NightButton(
                        label: "继续练习",
                        kind: .primary,
                        size: .large,
                        icon: FluentIcons.mic,
                        fullWidth: true,
                        action: onDone
                    )
                }
                .padding(.horizontal, 24)
                .padding(.vertical, 16)
            }
        }
        .onAppear {
            Haptics.success()
            VocaMotion.withMotion(VocaMotion.celebration) {
                appeared = true
            }
        }
    }
}
