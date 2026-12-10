import Combine
import Foundation
import StoreKit

/// 托管账号、Sign in with Apple 与 StoreKit 2 纯订阅控制器：
/// - 先绑定交易监听回调再启动 `Transaction.updates`，消除冷启漏单窗口；
/// - 维护显式两阶段购买进度与 `pendingSettlement` 待确认入账态，区分永久拒绝与弱网暂败；
/// - 配合有限退避（2s -> 8s，冷却 30s）在冷启、断网恢复、回前台与优惠码兑换后自动完成对账。
@MainActor
public final class HostedAccountController: ObservableObject {
    private static let tag = "HostedAccountController"
    private static let foregroundRefreshThrottleMs: Int64 = 15_000
    private static let retryDelaysSec: [UInt64] = [2, 8]
    private static let exhaustedCooldownSec: TimeInterval = 30

    @Published public private(set) var busy: Bool = false
    @Published public private(set) var purchaseStage: PurchaseStage = .idle
    @Published public private(set) var pendingSettlement: PendingAppleSettlement?
    @Published public private(set) var otpCooldownSec: Int = 0
    @Published public private(set) var billingState: HostedBillingState = HostedBillingState()
    @Published public private(set) var voices: [VoiceOption] = HostedVoiceCatalog.voices
    @Published public private(set) var lastTopupSuccess: TopupSuccessInfo?
    @Published public private(set) var accountId: String = ""
    @Published public private(set) var appleAccountToken: String = ""

    public let storeKit: StoreKitBillingService
    public let appleSignIn: AppleSignInService

    public var storeProducts: [Product] { storeKit.products }
    public var loadingStoreProducts: Bool { storeKit.loadingProducts }
    public var storeProductsError: String? { storeKit.productsLoadError }
    public var introEligibleProductIds: Set<String> { storeKit.introEligibleProductIds }

    private let settingsStore: SettingsStore
    private let client: HostedAccountClient
    private let onNotice: @MainActor (String) -> Void
    private let onSignedInStateChanged: @MainActor (Bool) -> Void

    private var lastForegroundSyncMs: Int64 = 0
    private var rejectedTransactionIds: Set<String> = []
    private var pendingTransactionHandle: StoreKit.Transaction?
    private var retryAfter: Date = .distantPast
    private var backoffTask: Task<Void, Never>?
    private var cooldownTask: Task<Void, Never>?
    private var cancellables = Set<AnyCancellable>()

    public init(
        settingsStore: SettingsStore,
        client: HostedAccountClient = HostedAccountClient(),
        storeKit: StoreKitBillingService? = nil,
        appleSignIn: AppleSignInService? = nil,
        onNotice: @escaping @MainActor (String) -> Void = { _ in },
        onSignedInStateChanged: @escaping @MainActor (Bool) -> Void = { _ in }
    ) {
        let resolvedStoreKit = storeKit ?? StoreKitBillingService()
        let resolvedAppleSignIn = appleSignIn ?? AppleSignInService()
        self.settingsStore = settingsStore
        self.client = client
        self.storeKit = resolvedStoreKit
        self.appleSignIn = resolvedAppleSignIn
        self.onNotice = onNotice
        self.onSignedInStateChanged = onSignedInStateChanged
        self.accountId = settingsStore.settings.hosted.accountId
        self.appleAccountToken = settingsStore.settings.hosted.appleAccountToken

        resolvedStoreKit.objectWillChange
            .receive(on: RunLoop.main)
            .sink { [weak self] _ in
                self?.objectWillChange.send()
            }
            .store(in: &cancellables)

        // 先挂载认档回调，再启动 Transaction.updates 监听，消除冷启漏单竞态。
        resolvedStoreKit.onVerifiedUpdate = { [weak self] payload in
            guard let self else { return .retryLater }
            return await self.handleStoreKitTransactionUpdate(payload)
        }
        resolvedStoreKit.startObservingTransactions()
    }

    deinit {
        cooldownTask?.cancel()
        backoffTask?.cancel()
    }

    public func loadStoreProducts() async {
        await storeKit.loadProducts()
    }

    // MARK: - Auth: Email OTP & Sign in with Apple

    @discardableResult
    public func sendOtp(email rawEmail: String) async -> Bool {
        let email = rawEmail.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !email.isEmpty else {
            onNotice("请输入邮箱地址")
            return false
        }
        guard otpCooldownSec <= 0 else { return false }
        let baseUrl = settingsStore.settings.hosted.normalizedBaseUrl
        guard !baseUrl.isBlank else {
            onNotice(ProviderFault.hostedAccountUnavailable)
            return false
        }

        busy = true
        defer { busy = false }

        switch await client.sendEmailOtp(baseUrl: baseUrl, email: email) {
        case .ok(let reply):
            startCooldown(seconds: max(1, reply.cooldownSec))
            if let devCode = reply.devCode, !devCode.isBlank {
                onNotice("验证码已发送（开发码：\(devCode)）")
            } else {
                onNotice("验证码已发送到邮箱")
            }
            return true
        case .failed(_, let notice, _):
            onNotice(notice)
            return false
        }
    }

    @discardableResult
    public func verifyOtp(email rawEmail: String, code rawCode: String) async -> Bool {
        let email = rawEmail.trimmingCharacters(in: .whitespacesAndNewlines)
        let code = rawCode.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !email.isEmpty else {
            onNotice("请输入邮箱地址")
            return false
        }
        guard !code.isEmpty else {
            onNotice("请输入 6 位验证码")
            return false
        }
        let baseUrl = settingsStore.settings.hosted.normalizedBaseUrl
        guard !baseUrl.isBlank else {
            onNotice(ProviderFault.hostedAccountUnavailable)
            return false
        }

        busy = true
        defer { busy = false }

        switch await client.verifyEmailOtp(baseUrl: baseUrl, email: email, code: code) {
        case .ok(let auth):
            applyAuthSuccess(auth)
            onNotice(auth.isNew ? "欢迎加入 Voca，已开启托管额度" : "登录成功")
            Task { [weak self] in
                guard let self else { return }
                await self.loadStoreProducts()
                await self.refreshAccount(silent: true)
                await self.reconcileEntitlements(silent: true)
            }
            return true
        case .failed(_, let notice, _):
            onNotice(notice)
            return false
        }
    }

    @discardableResult
    public func signInWithApple() async -> Bool {
        let baseUrl = settingsStore.settings.hosted.normalizedBaseUrl
        guard !baseUrl.isBlank else {
            onNotice(ProviderFault.hostedAccountUnavailable)
            return false
        }

        busy = true
        let signInOutcome = await appleSignIn.signIn()
        switch signInOutcome {
        case .cancelled:
            busy = false
            return false
        case .failed(let notice):
            busy = false
            onNotice(notice)
            return false
        case .success(let identityToken):
            let res = await client.signInWithApple(baseUrl: baseUrl, identityToken: identityToken)
            busy = false
            switch res {
            case .ok(let auth):
                applyAuthSuccess(auth)
                onNotice(auth.isNew ? "欢迎加入 Voca，已开启托管额度" : "已通过 Apple 登录")
                Task { [weak self] in
                    guard let self else { return }
                    await self.loadStoreProducts()
                    await self.refreshAccount(silent: true)
                    await self.reconcileEntitlements(silent: true)
                }
                return true
            case .failed(_, let notice, _):
                onNotice(notice)
                return false
            }
        }
    }

    // MARK: - Account Snapshot & Cold-Start / Network Recovery

    public func refreshAccount(silent: Bool = false) async {
        let hosted = settingsStore.settings.hosted
        guard hosted.signedIn else { return }
        if hosted.isExpired() {
            handleUnauthorized(tokenSnapshot: hosted.sessionToken)
            return
        }

        if storeKit.products.isEmpty {
            Task { [weak self] in
                await self?.loadStoreProducts()
            }
        }

        switch await client.fetchAccount(baseUrl: hosted.normalizedBaseUrl, token: hosted.sessionToken) {
        case .ok(let snapshot):
            applyAccountSnapshot(snapshot)
        case .failed(_, let notice, let status):
            if !silent && status != 401 {
                onNotice(notice)
            }
        }
    }

    /// 冷启初始化完成且已登录时调用：扫描未完结交易与未确认的活跃订阅权益并自动入账。
    public func reconcileOnBootstrap() async {
        guard settingsStore.settings.hosted.signedIn else { return }
        await reconcileEntitlements(silent: true)
    }

    /// 网络从离线恢复在线时自动唤起待确认交易的补验。
    public func onNetworkRestored() {
        guard settingsStore.settings.hosted.signedIn else { return }
        retryAfter = .distantPast
        if pendingSettlement != nil {
            Task { [weak self] in
                await self?.retryPendingSettlement(manual: false)
            }
        } else {
            Task { [weak self] in
                await self?.reconcileEntitlements(silent: true)
            }
        }
    }

    // MARK: - StoreKit 2 Subscription Purchase, Settlement Confirmation & Restore

    @discardableResult
    public func purchaseSubscription(productId: String) async -> Bool {
        let hosted = settingsStore.settings.hosted
        guard hosted.signedIn else {
            onNotice("请先登录 Voca 账号")
            return false
        }
        guard !busy, !purchaseStage.isActive else { return false }

        busy = true
        purchaseStage = .requestingStoreKit(productId: productId)
        defer {
            busy = false
            purchaseStage = .idle
        }

        let outcome = await storeKit.purchase(
            productId: productId,
            accountId: accountId.isEmpty ? hosted.accountId : accountId,
            appleAccountToken: appleAccountToken.isEmpty ? hosted.appleAccountToken : appleAccountToken
        )
        switch outcome {
        case .cancelled:
            return false
        case .pending:
            onNotice("订阅已提交，等待 App Store 审批")
            return false
        case .failed(let notice):
            onNotice(notice)
            return false
        case .purchased(let payload):
            rejectedTransactionIds.remove(payload.transactionId)
            purchaseStage = .verifyingServer(productId: payload.productId)
            pendingTransactionHandle = payload.transaction
            pendingSettlement = PendingAppleSettlement(
                transactionId: payload.transactionId,
                originalTransactionId: payload.originalTransactionId,
                productId: payload.productId,
                jwsRepresentation: payload.jwsRepresentation,
                renewalJws: payload.renewalJws,
                failureMessage: nil
            )

            let disposition = await verifyPayloadOnServer(payload, hosted: hosted, showNotice: true)
            switch disposition {
            case .settled:
                await payload.transaction.finish()
                clearPendingSettlement()
                await storeKit.refreshIntroEligibility()
                return true
            case .permanentRejection:
                await payload.transaction.finish()
                clearPendingSettlement()
                return false
            case .retryLater:
                scheduleSettlementBackoff()
                return false
            }
        }
    }

    /// 手动或自动重试尚未入账确认的订阅交易。
    @discardableResult
    public func retryPendingSettlement(manual: Bool) async -> Bool {
        let hosted = settingsStore.settings.hosted
        guard hosted.signedIn else { return false }
        guard let pending = pendingSettlement else {
            await reconcileEntitlements(silent: !manual)
            return false
        }
        if !manual, Date() < retryAfter {
            return false
        }
        guard !purchaseStage.isActive else { return false }

        if manual {
            backoffTask?.cancel()
            backoffTask = nil
            retryAfter = .distantPast
            rejectedTransactionIds.remove(pending.transactionId)
        }

        busy = true
        purchaseStage = .verifyingServer(productId: pending.productId)
        defer {
            busy = false
            purchaseStage = .idle
        }

        switch await client.verifyAppleTransaction(
            baseUrl: hosted.normalizedBaseUrl,
            token: hosted.sessionToken,
            signedTransactionInfo: pending.jwsRepresentation,
            transactionId: pending.transactionId,
            signedRenewalInfo: pending.renewalJws
        ) {
        case .ok(let reply):
            if let txHandle = pendingTransactionHandle {
                await txHandle.finish()
            } else {
                await finishMatchingUnfinishedTransaction(id: pending.transactionId)
            }
            clearPendingSettlement()
            applyVerifySuccess(reply)
            await storeKit.refreshIntroEligibility()
            Task { [weak self] in
                await self?.refreshAccount(silent: true)
            }
            return true

        case .failed(let code, let notice, let status):
            if Self.isPermanentRejection(status: status, code: code) {
                rejectedTransactionIds.insert(pending.transactionId)
                if let txHandle = pendingTransactionHandle {
                    await txHandle.finish()
                } else {
                    await finishMatchingUnfinishedTransaction(id: pending.transactionId)
                }
                clearPendingSettlement()
                onNotice(notice)
                return false
            }
            pendingSettlement = PendingAppleSettlement(
                transactionId: pending.transactionId,
                originalTransactionId: pending.originalTransactionId,
                productId: pending.productId,
                jwsRepresentation: pending.jwsRepresentation,
                renewalJws: pending.renewalJws,
                failureMessage: notice
            )
            if manual {
                onNotice(notice)
            }
            return false
        }
    }

    @discardableResult
    public func restorePurchases() async -> Bool {
        let hosted = settingsStore.settings.hosted
        guard hosted.signedIn else {
            onNotice("请先登录 Voca 账号")
            return false
        }
        guard !busy, !purchaseStage.isActive else { return false }

        backoffTask?.cancel()
        backoffTask = nil
        retryAfter = .distantPast
        rejectedTransactionIds.removeAll()

        busy = true
        purchaseStage = .restoring
        defer {
            busy = false
            purchaseStage = .idle
        }

        do {
            let batch = try await storeKit.restoreAndCollectEntitlements()
            if batch.transactions.isEmpty {
                clearPendingSettlement()
                await refreshAccount(silent: true)
                onNotice("订阅已同步，未查询到有效月卡")
                return true
            }
            return await submitEntitlementBatch(batch, hosted: hosted, silent: false)
        } catch {
            DiagLog.w(Self.tag, "restorePurchases failed", error: error)
            onNotice("恢复购买失败，请检查 App Store 登录状态")
            return false
        }
    }

    public func onOfferCodeRedeemed() {
        Task { [weak self] in
            guard let self else { return }
            self.rejectedTransactionIds.removeAll()
            await self.reconcileEntitlements(silent: false)
            await self.refreshAccount(silent: true)
        }
    }

    public func onManageSubscriptionsDismissed() {
        Task { [weak self] in
            guard let self else { return }
            await self.reconcileEntitlements(silent: true)
            await self.refreshAccount(silent: true)
        }
    }

    // MARK: - Hosted Controls / Logout / Delete

    public func toggleEnabled(_ enabled: Bool) {
        settingsStore.update { current in
            var copy = current
            copy.hosted.enabled = enabled
            return copy
        }
        if enabled && settingsStore.settings.hosted.signedIn {
            onSignedInStateChanged(true)
            Task { [weak self] in
                await self?.refreshAccount(silent: true)
            }
        }
    }

    public func selectVoice(_ voiceId: String) {
        let trimmed = voiceId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        settingsStore.update { current in
            var copy = current
            copy.hosted.voice = trimmed
            return copy
        }
    }

    public func logout() async {
        let hosted = settingsStore.settings.hosted
        busy = true
        if hosted.signedIn {
            _ = await client.logout(baseUrl: hosted.normalizedBaseUrl, token: hosted.sessionToken)
        }
        busy = false
        clearLocalHostedSession()
        onNotice("已退出登录")
    }

    @discardableResult
    public func deleteAccount() async -> Bool {
        let hosted = settingsStore.settings.hosted
        guard hosted.signedIn else { return false }
        busy = true
        let res = await client.deleteAccount(baseUrl: hosted.normalizedBaseUrl, token: hosted.sessionToken)
        busy = false
        switch res {
        case .ok:
            clearLocalHostedSession()
            onNotice("账号已注销")
            return true
        case .failed(_, let notice, _):
            onNotice(notice)
            return false
        }
    }

    // MARK: - Foreground Resume, Unauthorized & Credit Sync

    public func onForegroundResume() {
        let hosted = settingsStore.settings.hosted
        guard hosted.signedIn else { return }
        let now = SessionStore.nowMs()
        let hasPending = pendingSettlement != nil
        guard hasPending || now - lastForegroundSyncMs >= Self.foregroundRefreshThrottleMs else { return }
        lastForegroundSyncMs = now

        Task { [weak self] in
            guard let self else { return }
            if self.pendingSettlement != nil {
                _ = await self.retryPendingSettlement(manual: false)
            }
            await self.refreshAccount(silent: true)
            await self.reconcileEntitlements(silent: true)
        }
    }

    /// 仅当收到的 401 快照令牌与当前仍存储的令牌一致时清退登录态，避免覆盖刚完成的重新登录。
    public func handleUnauthorized(tokenSnapshot: String) {
        let current = settingsStore.settings.hosted
        guard current.signedIn else { return }
        let snap = tokenSnapshot.trimmingCharacters(in: .whitespacesAndNewlines)
        let active = current.sessionToken.trimmingCharacters(in: .whitespacesAndNewlines)
        guard snap.isEmpty || snap == active else { return }

        clearLocalHostedSession()
        onNotice(ProviderFault.hostedSessionExpired)
    }

    public func updateCredits(_ credits: Int64) {
        let clamped = max(0, credits)
        guard settingsStore.settings.hosted.credits != clamped else { return }
        settingsStore.update { current in
            var copy = current
            copy.hosted.credits = clamped
            return copy
        }
    }

    public func handleAutoRenewed(_ addedCredits: Int64) {
        guard addedCredits > 0 else { return }
        let total = settingsStore.settings.hosted.credits
        lastTopupSuccess = TopupSuccessInfo(
            addedCredits: addedCredits,
            totalCredits: total,
            kind: .subscription,
            detail: "月卡已续期到账"
        )
    }

    public func consumeTopupSuccess() {
        lastTopupSuccess = nil
    }

    // MARK: - Private Settlement & Recovery Helpers

    private func handleStoreKitTransactionUpdate(_ payload: AppleTransactionPayload) async -> TransactionSettlementDisposition {
        if rejectedTransactionIds.contains(payload.transactionId) {
            return .permanentRejection
        }
        let hosted = settingsStore.settings.hosted
        guard hosted.signedIn else { return .retryLater }

        let disposition = await verifyPayloadOnServer(payload, hosted: hosted, showNotice: false)
        switch disposition {
        case .settled:
            if pendingSettlement?.transactionId == payload.transactionId {
                clearPendingSettlement()
            }
            await storeKit.refreshIntroEligibility()
            return .settled
        case .permanentRejection:
            if pendingSettlement?.transactionId == payload.transactionId {
                clearPendingSettlement()
            }
            return .permanentRejection
        case .retryLater:
            pendingTransactionHandle = payload.transaction
            pendingSettlement = PendingAppleSettlement(
                transactionId: payload.transactionId,
                originalTransactionId: payload.originalTransactionId,
                productId: payload.productId,
                jwsRepresentation: payload.jwsRepresentation,
                renewalJws: payload.renewalJws,
                failureMessage: "已收到订阅凭证，正在等待入账确认"
            )
            scheduleSettlementBackoff()
            return .retryLater
        }
    }

    private func verifyPayloadOnServer(
        _ payload: AppleTransactionPayload,
        hosted: HostedSettings,
        showNotice: Bool
    ) async -> TransactionSettlementDisposition {
        switch await client.verifyAppleTransaction(
            baseUrl: hosted.normalizedBaseUrl,
            token: hosted.sessionToken,
            signedTransactionInfo: payload.jwsRepresentation,
            transactionId: payload.transactionId,
            signedRenewalInfo: payload.renewalJws
        ) {
        case .ok(let reply):
            applyVerifySuccess(reply)
            Task { [weak self] in
                await self?.refreshAccount(silent: true)
            }
            return .settled

        case .failed(let code, let notice, let status):
            DiagLog.w(Self.tag, "tx verify failed id=\(payload.transactionId) code=\(code) status=\(status)")
            if Self.isPermanentRejection(status: status, code: code) {
                rejectedTransactionIds.insert(payload.transactionId)
                if showNotice {
                    onNotice(notice)
                }
                return .permanentRejection
            }
            pendingSettlement = PendingAppleSettlement(
                transactionId: payload.transactionId,
                originalTransactionId: payload.originalTransactionId,
                productId: payload.productId,
                jwsRepresentation: payload.jwsRepresentation,
                renewalJws: payload.renewalJws,
                failureMessage: notice
            )
            if showNotice {
                onNotice("已扣款，正在等待服务端入账确认")
            }
            return .retryLater
        }
    }

    private func reconcileEntitlements(silent: Bool) async {
        let hosted = settingsStore.settings.hosted
        guard hosted.signedIn else { return }
        let batch = await storeKit.collectCurrentEntitlements()
        let activeUnfinished = batch.unfinishedTransactions.filter { !rejectedTransactionIds.contains(String($0.id)) }
        let hasUnconfirmedEntitlement = !batch.payloads.filter { !rejectedTransactionIds.contains($0.transactionId) }.isEmpty
            && (billingState.subscription?.isLive != true)
        guard !activeUnfinished.isEmpty || hasUnconfirmedEntitlement || !silent else { return }

        let filteredPayloads = batch.payloads.filter { !rejectedTransactionIds.contains($0.transactionId) }
        guard !filteredPayloads.isEmpty else { return }
        let filteredBatch = AppleEntitlementBatch(
            transactions: filteredPayloads.map(\.jwsRepresentation),
            renewals: batch.renewals,
            unfinishedTransactions: activeUnfinished,
            payloads: filteredPayloads
        )
        _ = await submitEntitlementBatch(filteredBatch, hosted: hosted, silent: silent)
    }

    private func submitEntitlementBatch(
        _ batch: AppleEntitlementBatch,
        hosted: HostedSettings,
        silent: Bool
    ) async -> Bool {
        switch await client.syncAppleTransactions(
            baseUrl: hosted.normalizedBaseUrl,
            token: hosted.sessionToken,
            transactions: batch.transactions,
            renewals: batch.renewals
        ) {
        case .ok(let reply):
            for rejectedId in reply.rejectedTransactionIds {
                rejectedTransactionIds.insert(rejectedId)
            }
            // 服务端完成对账后完结全部已处理或明确拒绝的未完结交易，防止队列卡死。
            for tx in batch.unfinishedTransactions {
                await tx.finish()
            }
            clearPendingSettlement()
            updateCredits(reply.credits)
            billingState = HostedBillingState(
                subscriptionEnabled: billingState.subscriptionEnabled,
                autoRenewalEnabled: false,
                environment: billingState.environment,
                autoRenewalMode: "off",
                subscriptionCredits: reply.subscriptionCredits,
                permanentCredits: reply.permanentCredits,
                subscription: reply.subscription ?? billingState.subscription,
                subscriptionPlans: billingState.subscriptionPlans,
                autoRenewal: nil,
                autoRenewalPacks: [],
                autoRenewalThresholds: []
            )
            if reply.addedCredits > 0 {
                lastTopupSuccess = TopupSuccessInfo(
                    addedCredits: reply.addedCredits,
                    totalCredits: reply.credits,
                    kind: .subscription,
                    detail: "订阅权益已恢复并入账"
                )
                if !silent {
                    onNotice("已恢复订阅，新增 \(reply.addedCredits) 额度")
                }
            } else if reply.conflictCount > 0 && reply.settledCount == 0 && reply.alreadySettledCount == 0 {
                if !silent {
                    onNotice("该笔订阅已绑定其他账号")
                }
            } else if !silent {
                onNotice("订阅状态已同步")
            }
            await storeKit.refreshIntroEligibility()
            Task { [weak self] in
                await self?.refreshAccount(silent: true)
            }
            return true

        case .failed(let code, let notice, let status):
            if let first = batch.payloads.first, !Self.isPermanentRejection(status: status, code: code) {
                pendingTransactionHandle = first.transaction
                pendingSettlement = PendingAppleSettlement(
                    transactionId: first.transactionId,
                    originalTransactionId: first.originalTransactionId,
                    productId: first.productId,
                    jwsRepresentation: first.jwsRepresentation,
                    renewalJws: first.renewalJws,
                    failureMessage: notice
                )
                scheduleSettlementBackoff()
            }
            if !silent { onNotice(notice) }
            return false
        }
    }

    private func scheduleSettlementBackoff() {
        guard backoffTask == nil, pendingSettlement != nil else { return }
        backoffTask = Task { [weak self] in
            defer { self?.backoffTask = nil }
            for delaySec in Self.retryDelaysSec {
                try? await Task.sleep(nanoseconds: delaySec * 1_000_000_000)
                guard !Task.isCancelled, let self, self.pendingSettlement != nil else { return }
                let settled = await self.retryPendingSettlement(manual: false)
                if settled || self.pendingSettlement == nil {
                    return
                }
            }
            self?.retryAfter = Date().addingTimeInterval(Self.exhaustedCooldownSec)
        }
    }

    private func finishMatchingUnfinishedTransaction(id: String) async {
        for await verification in StoreKit.Transaction.unfinished {
            if case .verified(let tx) = verification, String(tx.id) == id {
                await tx.finish()
            }
        }
    }

    private func clearPendingSettlement() {
        backoffTask?.cancel()
        backoffTask = nil
        pendingSettlement = nil
        pendingTransactionHandle = nil
        retryAfter = .distantPast
    }

    private static func isPermanentRejection(status: Int, code: String) -> Bool {
        if code == "transaction_conflict"
            || code == "transaction_revoked"
            || code == "subscription_expired"
            || code == "unknown_product"
            || code == "bundle_id_mismatch"
            || code == "invalid_environment"
            || code == "invalid_jws"
            || code == "invalid_signature" {
            return true
        }
        return (400..<500).contains(status) && status != 401 && status != 408 && status != 429
    }

    private func applyAuthSuccess(_ auth: AuthReply) {
        accountId = auth.account.id
        appleAccountToken = auth.account.appleAccountToken
        settingsStore.update { current in
            var copy = current
            copy.hosted.enabled = true
            copy.hosted.sessionToken = auth.token
            copy.hosted.accountId = auth.account.id
            copy.hosted.appleAccountToken = auth.account.appleAccountToken
            copy.hosted.email = auth.account.email
            copy.hosted.credits = max(0, auth.account.credits)
            copy.hosted.expiresAt = auth.expiresAt > 0 ? auth.expiresAt : nil
            return copy
        }
        onSignedInStateChanged(true)
    }

    private func applyAccountSnapshot(_ snapshot: AccountSnapshot) {
        accountId = snapshot.account.id
        appleAccountToken = snapshot.account.appleAccountToken
        voices = snapshot.voices.isEmpty ? HostedVoiceCatalog.voices : snapshot.voices
        billingState = snapshot.billing

        settingsStore.update { current in
            var copy = current
            copy.hosted.accountId = snapshot.account.id
            copy.hosted.appleAccountToken = snapshot.account.appleAccountToken
            copy.hosted.email = snapshot.account.email
            copy.hosted.credits = max(0, snapshot.account.credits)
            return copy
        }
    }

    private func applyVerifySuccess(_ reply: AppleVerifyReply) {
        updateCredits(reply.credits)
        billingState = HostedBillingState(
            subscriptionEnabled: true,
            autoRenewalEnabled: false,
            environment: billingState.environment,
            autoRenewalMode: "off",
            subscriptionCredits: reply.subscriptionCredits,
            permanentCredits: reply.permanentCredits,
            subscription: reply.subscription ?? billingState.subscription,
            subscriptionPlans: billingState.subscriptionPlans,
            autoRenewal: nil,
            autoRenewalPacks: [],
            autoRenewalThresholds: []
        )
        if !reply.alreadySettled || reply.addedCredits > 0 {
            lastTopupSuccess = TopupSuccessInfo(
                addedCredits: reply.addedCredits,
                totalCredits: reply.credits,
                kind: .subscription,
                detail: "连续月卡已生效"
            )
            onNotice("订阅已生效")
        } else {
            onNotice("订阅状态已核验同步")
        }
    }

    private func clearLocalHostedSession() {
        clearPendingSettlement()
        rejectedTransactionIds.removeAll()
        accountId = ""
        appleAccountToken = ""
        billingState = HostedBillingState()
        lastTopupSuccess = nil

        settingsStore.update { current in
            var copy = current
            copy.hosted.enabled = false
            copy.hosted.sessionToken = ""
            copy.hosted.accountId = ""
            copy.hosted.appleAccountToken = ""
            copy.hosted.email = ""
            copy.hosted.credits = 0
            copy.hosted.expiresAt = nil
            return copy
        }
        onSignedInStateChanged(false)
    }

    private func startCooldown(seconds: Int) {
        cooldownTask?.cancel()
        otpCooldownSec = seconds
        cooldownTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard let self else { return }
                if self.otpCooldownSec <= 1 {
                    self.otpCooldownSec = 0
                    return
                }
                self.otpCooldownSec -= 1
            }
        }
    }
}
