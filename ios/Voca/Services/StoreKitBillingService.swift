import Combine
import CryptoKit
import Foundation
import StoreKit
import UIKit

public struct AppleTransactionPayload: @unchecked Sendable {
    public let transactionId: String
    public let originalTransactionId: String
    public let productId: String
    public let jwsRepresentation: String
    public let renewalJws: String?
    public let transaction: StoreKit.Transaction

    public init(
        jwsRepresentation: String,
        renewalJws: String?,
        transaction: StoreKit.Transaction
    ) {
        self.transactionId = String(transaction.id)
        self.originalTransactionId = String(transaction.originalID)
        self.productId = transaction.productID
        self.jwsRepresentation = jwsRepresentation
        self.renewalJws = renewalJws
        self.transaction = transaction
    }
}

public enum StoreKitPurchaseResult: @unchecked Sendable {
    case purchased(AppleTransactionPayload)
    case pending
    case cancelled
    case failed(String)
}

public enum TransactionSettlementDisposition: Sendable, Equatable {
    /// 服务端已明确入账（含幂等重复），可以安全 finish。
    case settled
    /// 服务端明确永久拒绝（如跨账号归属冲突、撤销或已过期），结束当前队列避免死循环卡队列。
    case permanentRejection
    /// 暂时性网络、未登录或服务端异常，保留未完结交易等待退避恢复。
    case retryLater
}

public struct AppleEntitlementBatch: @unchecked Sendable {
    public let transactions: [String]
    public let renewals: [String: String]
    public let unfinishedTransactions: [StoreKit.Transaction]
    public let payloads: [AppleTransactionPayload]

    public init(
        transactions: [String],
        renewals: [String: String],
        unfinishedTransactions: [StoreKit.Transaction],
        payloads: [AppleTransactionPayload] = []
    ) {
        self.transactions = transactions
        self.renewals = renewals
        self.unfinishedTransactions = unfinishedTransactions
        self.payloads = payloads
    }
}

/// StoreKit 2 订阅内购引擎（iOS 仅提供按月自动续期订阅）：
/// - 由宿主控制器先挂载 `onVerifiedUpdate` 再显式调用 `startObservingTransactions()`，避免冷启竞态漏单；
/// - 目录之外的交易先 `finish()` 再跳过，防止堵住 `Transaction.updates` 队列；
/// - 有效订阅交易携带稳定 `appAccountToken` 交由 `voca-server` 验签入账后才 `finish()`。
@MainActor
public final class StoreKitBillingService: ObservableObject {
    private static let tag = "StoreKitBilling"

    @Published public private(set) var products: [Product] = []
    @Published public private(set) var productsById: [String: Product] = [:]
    @Published public private(set) var displayPrices: [String: String] = [:]
    @Published public private(set) var introEligibleProductIds: Set<String> = []
    @Published public private(set) var loadingProducts: Bool = false
    @Published public private(set) var productsLoadError: String?

    /// 后台 `Transaction.updates` 收到已验签订阅交易时的服务端认档回调。
    public var onVerifiedUpdate: (@MainActor (AppleTransactionPayload) async -> TransactionSettlementDisposition)?

    private var updatesTask: Task<Void, Never>?

    public init() {}

    deinit {
        updatesTask?.cancel()
    }

    /// 必须在绑定 `onVerifiedUpdate` 之后调用，确保冷启首批交易更新不被静默跳过。
    public func startObservingTransactions() {
        guard updatesTask == nil else { return }
        updatesTask = Task { [weak self] in
            for await verification in StoreKit.Transaction.updates {
                guard let self else { break }
                guard case .verified(let tx) = verification else { continue }
                // 先消化目录之外的商品，避免卡住后续交易更新队列。
                guard AppleIAPProductIDs.allSubscriptions.contains(tx.productID) else {
                    await tx.finish()
                    continue
                }
                let renewalJws = await self.fetchRenewalJws(for: tx)
                let payload = AppleTransactionPayload(
                    jwsRepresentation: verification.jwsRepresentation,
                    renewalJws: renewalJws,
                    transaction: tx
                )
                guard let handler = self.onVerifiedUpdate else { continue }
                let disposition = await handler(payload)
                switch disposition {
                case .settled, .permanentRejection:
                    await tx.finish()
                case .retryLater:
                    break
                }
            }
        }
    }

    /// 加载全部 3 档按月自动续期订阅商品并查询首期优惠资格。
    public func loadProducts() async {
        if loadingProducts { return }
        loadingProducts = true
        productsLoadError = nil
        defer { loadingProducts = false }
        do {
            let loaded = try await Product.products(for: AppleIAPProductIDs.allSubscriptions)
            let sorted = loaded.sorted {
                AppleIAPProductIDs.sortOrder(for: $0.id) < AppleIAPProductIDs.sortOrder(for: $1.id)
            }
            var byId: [String: Product] = [:]
            var prices: [String: String] = [:]
            for product in sorted {
                byId[product.id] = product
                prices[product.id] = product.displayPrice
            }
            products = sorted
            productsById = byId
            displayPrices = prices
            if sorted.isEmpty {
                productsLoadError = "暂未获取到 App Store 订阅方案，请检查网络后重试"
            } else {
                await refreshIntroEligibility(for: sorted)
            }
            DiagLog.i(Self.tag, "loaded subscription products", fields: ["count": sorted.count])
        } catch {
            DiagLog.w(Self.tag, "load products failed", error: error)
            productsLoadError = "无法连接 App Store，请稍后重试"
        }
    }

    public func refreshIntroEligibility() async {
        await refreshIntroEligibility(for: products)
    }

    private func refreshIntroEligibility(for loaded: [Product]) async {
        var eligible = Set<String>()
        for product in loaded {
            if let sub = product.subscription,
               sub.introductoryOffer != nil,
               await sub.isEligibleForIntroOffer {
                eligible.insert(product.id)
            }
        }
        introEligibleProductIds = eligible
    }

    /// 发起订阅购买并返回已本地验签的交易载荷；上层须在服务端入账确认后调用 `transaction.finish()`。
    public func purchase(
        productId: String,
        accountId: String,
        appleAccountToken: String = ""
    ) async -> StoreKitPurchaseResult {
        if productsById[productId] == nil {
            await loadProducts()
        }
        guard let product = productsById[productId] else {
            return .failed("暂未获取到 App Store 订阅方案，请稍后重试")
        }

        var options = Set<Product.PurchaseOption>()
        if let token = Self.resolveAccountUUID(appleAccountToken: appleAccountToken, accountId: accountId) {
            options.insert(.appAccountToken(token))
        }

        do {
            let result = try await product.purchase(options: options)
            switch result {
            case .success(let verification):
                switch verification {
                case .verified(let tx):
                    let renewalJws = await fetchRenewalJws(for: tx)
                    let payload = AppleTransactionPayload(
                        jwsRepresentation: verification.jwsRepresentation,
                        renewalJws: renewalJws,
                        transaction: tx
                    )
                    return .purchased(payload)
                case .unverified(_, let verifyError):
                    DiagLog.w(Self.tag, "purchase unverified product=\(productId)", error: verifyError)
                    return .failed("App Store 交易签名校验失败")
                }
            case .pending:
                return .pending
            case .userCancelled:
                return .cancelled
            @unknown default:
                return .failed("购买未完成，请稍后重试")
            }
        } catch {
            DiagLog.w(Self.tag, "purchase failed product=\(productId)", error: error)
            return .failed("无法完成订阅，请检查 App Store 网络与账号")
        }
    }

    /// 显式恢复购买：执行 `AppStore.sync()` 后采集全部当前订阅权益与未完结交易。
    public func restoreAndCollectEntitlements() async throws -> AppleEntitlementBatch {
        try await AppStore.sync()
        return await collectCurrentEntitlements()
    }

    /// 前台/冷启/网络恢复静默对账：不弹 Apple ID 鉴权框，仅采集当前订阅权益与未完结交易。
    public func collectCurrentEntitlements() async -> AppleEntitlementBatch {
        var jwsByTxId: [UInt64: String] = [:]
        var orderedTxIds: [UInt64] = []
        var unfinished: [StoreKit.Transaction] = []
        var payloads: [AppleTransactionPayload] = []
        var renewalsByOrigId: [String: String] = [:]

        for await verification in StoreKit.Transaction.currentEntitlements {
            guard case .verified(let tx) = verification else { continue }
            guard AppleIAPProductIDs.allSubscriptions.contains(tx.productID) else { continue }
            let renewalJws = await fetchRenewalJws(for: tx)
            if let renewalJws {
                renewalsByOrigId[String(tx.originalID)] = renewalJws
            }
            if jwsByTxId[tx.id] == nil {
                jwsByTxId[tx.id] = verification.jwsRepresentation
                orderedTxIds.append(tx.id)
                payloads.append(AppleTransactionPayload(
                    jwsRepresentation: verification.jwsRepresentation,
                    renewalJws: renewalJws,
                    transaction: tx
                ))
            }
        }

        for await verification in StoreKit.Transaction.unfinished {
            guard case .verified(let tx) = verification else { continue }
            guard AppleIAPProductIDs.allSubscriptions.contains(tx.productID) else {
                await tx.finish()
                continue
            }
            unfinished.append(tx)
            let renewalJws: String?
            if let existing = renewalsByOrigId[String(tx.originalID)] {
                renewalJws = existing
            } else {
                let fetched = await fetchRenewalJws(for: tx)
                if let fetched { renewalsByOrigId[String(tx.originalID)] = fetched }
                renewalJws = fetched
            }
            if jwsByTxId[tx.id] == nil {
                jwsByTxId[tx.id] = verification.jwsRepresentation
                orderedTxIds.append(tx.id)
                payloads.append(AppleTransactionPayload(
                    jwsRepresentation: verification.jwsRepresentation,
                    renewalJws: renewalJws,
                    transaction: tx
                ))
            }
        }

        let jwsList = orderedTxIds.compactMap { jwsByTxId[$0] }
        return AppleEntitlementBatch(
            transactions: jwsList,
            renewals: renewalsByOrigId,
            unfinishedTransactions: unfinished,
            payloads: payloads
        )
    }

    public static func resolveAccountUUID(appleAccountToken: String, accountId: String) -> UUID? {
        let cleanToken = appleAccountToken.trimmingCharacters(in: .whitespacesAndNewlines)
        if let parsed = UUID(uuidString: cleanToken) {
            return parsed
        }
        return deterministicAccountUUID(from: accountId)
    }

    /// 按账号稳定 ID 派生确定性 UUID（与服务端 `store.DeterministicAppleAccountToken` 字节级一致）。
    public static func deterministicAccountUUID(from accountId: String) -> UUID? {
        let clean = accountId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return nil }
        if let direct = UUID(uuidString: clean) { return direct }
        let digest = Array(SHA256.hash(data: Data("voca.account:\(clean)".utf8)))
        var bytes = Array(digest.prefix(16))
        bytes[6] = (bytes[6] & 0x0F) | 0x50 // version 5
        bytes[8] = (bytes[8] & 0x3F) | 0x80 // RFC 4122 variant
        let tuple: uuid_t = (
            bytes[0], bytes[1], bytes[2], bytes[3],
            bytes[4], bytes[5], bytes[6], bytes[7],
            bytes[8], bytes[9], bytes[10], bytes[11],
            bytes[12], bytes[13], bytes[14], bytes[15]
        )
        return UUID(uuid: tuple)
    }

    // MARK: - Private helpers

    private func fetchRenewalJws(for tx: StoreKit.Transaction) async -> String? {
        guard tx.productType == .autoRenewable else { return nil }
        let product: Product?
        if let cached = productsById[tx.productID] {
            product = cached
        } else {
            product = try? await Product.products(for: [tx.productID]).first
        }
        guard let subInfo = product?.subscription,
              let statuses = try? await subInfo.status else {
            return nil
        }
        for status in statuses {
            if case .verified(let statusTx) = status.transaction,
               statusTx.originalID == tx.originalID {
                return status.renewalInfo.jwsRepresentation
            }
        }
        return statuses.first?.renewalInfo.jwsRepresentation
    }
}
