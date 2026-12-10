import Foundation

public enum HostedHttp {
    public static let headerCredits = "X-Voca-Credits"
    public static let headerAutoRenewed = "X-Voca-Auto-Renewed"
    public static let headerTurnId = "X-Voca-Turn-Id"

    public static let session: URLSession = VocaNet.makeSession(requestTimeout: 45, resourceTimeout: 120)

    public static func endpoint(baseUrl: String, path: String) -> URL? {
        var clean = baseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        while clean.hasSuffix("/") { clean.removeLast() }
        guard !clean.isEmpty else { return nil }
        let target = "\(clean)\(path)"
        guard VocaNet.isSafeEndpointUrl(target) else { return nil }
        return URL(string: target)
    }
}

public enum HostedResult<T: Sendable>: Sendable {
    case ok(T)
    case failed(code: String, notice: String, httpStatus: Int = 0)
}

public struct HostedAccount: Hashable, Sendable {
    public let id: String
    public let appleAccountToken: String
    public let email: String
    public let credits: Int64
    public let estimatedTurns: Int64
    public let estimatedMinutes: Int64
    public let subscriptionCredits: Int64
    public let permanentCredits: Int64

    public init(
        id: String,
        appleAccountToken: String = "",
        email: String,
        credits: Int64,
        estimatedTurns: Int64,
        estimatedMinutes: Int64,
        subscriptionCredits: Int64 = 0,
        permanentCredits: Int64? = nil
    ) {
        self.id = id
        self.appleAccountToken = appleAccountToken
        self.email = email
        self.credits = credits
        self.estimatedTurns = estimatedTurns
        self.estimatedMinutes = estimatedMinutes
        self.subscriptionCredits = subscriptionCredits
        self.permanentCredits = permanentCredits ?? credits
    }
}

public struct SendOtpReply: Hashable, Sendable {
    public let cooldownSec: Int
    public let devCode: String?

    public init(cooldownSec: Int, devCode: String? = nil) {
        self.cooldownSec = cooldownSec
        self.devCode = devCode
    }
}

public struct AuthReply: Hashable, Sendable {
    public let token: String
    public let expiresAt: Int64
    public let isNew: Bool
    public let account: HostedAccount

    public init(token: String, expiresAt: Int64, isNew: Bool, account: HostedAccount) {
        self.token = token
        self.expiresAt = expiresAt
        self.isNew = isNew
        self.account = account
    }
}

public struct AccountSnapshot: Hashable, Sendable {
    public let account: HostedAccount
    public let voices: [VoiceOption]
    public let billingProvider: String
    public let billing: HostedBillingState

    public init(
        account: HostedAccount,
        voices: [VoiceOption],
        billingProvider: String = "apple_iap",
        billing: HostedBillingState = HostedBillingState()
    ) {
        self.account = account
        self.voices = voices
        self.billingProvider = billingProvider
        self.billing = billing
    }
}

public struct AppleVerifyReply: Hashable, Sendable {
    public let ok: Bool
    public let alreadySettled: Bool
    public let kind: String // "subscription"
    public let productId: String
    public let transactionId: String
    public let addedCredits: Int64
    public let credits: Int64
    public let subscriptionCredits: Int64
    public let permanentCredits: Int64
    public let subscription: ActiveSubscription?
}

public struct AppleSyncReply: Hashable, Sendable {
    public let ok: Bool
    public let settledCount: Int
    public let alreadySettledCount: Int
    public let skippedCount: Int
    public let conflictCount: Int
    public let rejectedTransactionIds: [String]
    public let addedCredits: Int64
    public let credits: Int64
    public let subscriptionCredits: Int64
    public let permanentCredits: Int64
    public let subscription: ActiveSubscription?
}

/// 托管账号与 Apple 订阅核验客户端：覆盖邮箱验证码、Sign in with Apple、账号快照、StoreKit 2 订阅核验/同步、登出与删号。
public final class HostedAccountClient: @unchecked Sendable {
    private static let tag = "HostedAccountClient"
    private let session: URLSession

    public init(session: URLSession = HostedHttp.session) {
        self.session = session
    }

    public func sendEmailOtp(baseUrl: String, email: String) async -> HostedResult<SendOtpReply> {
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/auth/email/send") else {
            return .failed(code: "invalid_url", notice: ProviderFault.hostedAccountUnavailable)
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(["email": email.trimmingCharacters(in: .whitespacesAndNewlines)])
        return await executeJson(req) { root in
            SendOtpReply(
                cooldownSec: root.intField("cooldown_sec") ?? 60,
                devCode: root.nonBlankStringField("dev_code")
            )
        }
    }

    public func verifyEmailOtp(baseUrl: String, email: String, code: String) async -> HostedResult<AuthReply> {
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/auth/email/verify") else {
            return .failed(code: "invalid_url", notice: ProviderFault.hostedAccountUnavailable)
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson([
            "email": email.trimmingCharacters(in: .whitespacesAndNewlines),
            "code": code.trimmingCharacters(in: .whitespacesAndNewlines),
        ])
        return await executeJson(req) { root in
            Self.parseAuthReply(root)
        }
    }

    public func signInWithApple(baseUrl: String, identityToken: String) async -> HostedResult<AuthReply> {
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/auth/apple") else {
            return .failed(code: "invalid_url", notice: ProviderFault.hostedAccountUnavailable)
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(["identity_token": identityToken.trimmingCharacters(in: .whitespacesAndNewlines)])
        return await executeJson(req) { root in
            Self.parseAuthReply(root)
        }
    }

    public func fetchAccount(baseUrl: String, token: String) async -> HostedResult<AccountSnapshot> {
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/account/me?platform=ios") else {
            return .failed(code: "invalid_url", notice: ProviderFault.hostedAccountUnavailable)
        }
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.setBearer(token)
        req.setValue("ios", forHTTPHeaderField: "X-Voca-Platform")
        return await executeJson(req, authToken: token, retryOnNetwork: true) { root in
            guard let accountObj = root.objField("account"),
                  let account = Self.parseAccount(accountObj) else {
                return nil
            }
            let parsedVoices = Self.parseVoices(root.arrayField("voices"))
            let voices = parsedVoices.isEmpty ? HostedVoiceCatalog.voices : parsedVoices
            let billingObj = root.objField("billing")
            let billing = Self.parseBillingState(billingObj, account: account)
            let provider = billingObj?.nonBlankStringField("provider") ?? "apple_iap"
            return AccountSnapshot(
                account: account,
                voices: voices,
                billingProvider: provider,
                billing: billing
            )
        }
    }

    /// 核验单笔 StoreKit 2 订阅交易；服务端按 transactionId 严格幂等，允许弱网自动重试，并同时携带 transaction_id 供服务端查单兜底。
    public func verifyAppleTransaction(
        baseUrl: String,
        token: String,
        signedTransactionInfo: String,
        transactionId: String? = nil,
        signedRenewalInfo: String? = nil
    ) async -> HostedResult<AppleVerifyReply> {
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/billing/apple/verify") else {
            return .failed(code: "invalid_url", notice: ProviderFault.hostedAccountUnavailable)
        }
        var payload: [String: Any] = [
            "signed_transaction_info": signedTransactionInfo.trimmingCharacters(in: .whitespacesAndNewlines),
        ]
        if let txId = transactionId?.trimmingCharacters(in: .whitespacesAndNewlines), !txId.isEmpty {
            payload["transaction_id"] = txId
        }
        if let renewal = signedRenewalInfo?.trimmingCharacters(in: .whitespacesAndNewlines), !renewal.isEmpty {
            payload["signed_renewal_info"] = renewal
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setBearer(token)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(payload)
        return await executeJson(req, authToken: token, retryOnNetwork: true) { root in
            let credits = max(0, root.int64Field("credits") ?? 0)
            let subCredits = max(0, root.int64Field("subscription_credits") ?? 0)
            let permCredits = max(0, root.int64Field("permanent_credits") ?? (credits - subCredits))
            return AppleVerifyReply(
                ok: root.boolField("ok") ?? true,
                alreadySettled: root.boolField("already_settled") ?? false,
                kind: root.stringField("kind") ?? "subscription",
                productId: root.stringField("product_id") ?? "",
                transactionId: root.stringField("transaction_id") ?? "",
                addedCredits: max(0, root.int64Field("added_credits") ?? 0),
                credits: credits,
                subscriptionCredits: subCredits,
                permanentCredits: permCredits,
                subscription: root.objField("subscription").flatMap(Self.parseActiveSubscription)
            )
        }
    }

    public func syncAppleTransactions(
        baseUrl: String,
        token: String,
        transactions: [String],
        renewals: [String: String] = [:]
    ) async -> HostedResult<AppleSyncReply> {
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/billing/apple/sync") else {
            return .failed(code: "invalid_url", notice: ProviderFault.hostedAccountUnavailable)
        }
        let payload: [String: Any] = [
            "transactions": transactions,
            "renewals": renewals,
        ]
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setBearer(token)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(payload)
        return await executeJson(req, authToken: token, retryOnNetwork: true) { root in
            let credits = max(0, root.int64Field("credits") ?? 0)
            let subCredits = max(0, root.int64Field("subscription_credits") ?? 0)
            let permCredits = max(0, root.int64Field("permanent_credits") ?? (credits - subCredits))
            let rejected = (root.arrayField("rejected_transaction_ids") ?? []).compactMap { $0 as? String }
            return AppleSyncReply(
                ok: root.boolField("ok") ?? true,
                settledCount: max(0, root.intField("settled_count") ?? 0),
                alreadySettledCount: max(0, root.intField("already_settled_count") ?? 0),
                skippedCount: max(0, root.intField("skipped_count") ?? 0),
                conflictCount: max(0, root.intField("conflict_count") ?? 0),
                rejectedTransactionIds: rejected,
                addedCredits: max(0, root.int64Field("added_credits") ?? 0),
                credits: credits,
                subscriptionCredits: subCredits,
                permanentCredits: permCredits,
                subscription: root.objField("subscription").flatMap(Self.parseActiveSubscription)
            )
        }
    }

    public func logout(baseUrl: String, token: String) async -> HostedResult<VoidResult> {
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/auth/logout") else {
            return .failed(code: "invalid_url", notice: ProviderFault.hostedAccountUnavailable)
        }
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setBearer(token)
        return await executeJson(req, authToken: token) { _ in VoidResult() }
    }

    public func deleteAccount(baseUrl: String, token: String) async -> HostedResult<VoidResult> {
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/account") else {
            return .failed(code: "invalid_url", notice: ProviderFault.hostedAccountUnavailable)
        }
        var req = URLRequest(url: url)
        req.httpMethod = "DELETE"
        req.setBearer(token)
        return await executeJson(req, authToken: token) { _ in VoidResult() }
    }

    // MARK: - Execution & Parsing

    private func executeJson<T: Sendable>(
        _ request: URLRequest,
        authToken: String? = nil,
        retryOnNetwork: Bool = false,
        parse: @escaping @Sendable ([String: Any]) -> T?
    ) async -> HostedResult<T> {
        let runOnce: () async throws -> HostedResult<T> = { [session] in
            let (data, http) = try await VocaNet.data(for: request, session: session, hosted: true)
            let raw = String(decoding: data, as: UTF8.self)
            if !(200...299).contains(http.statusCode) {
                if http.statusCode == 401, let authToken, !authToken.isBlank {
                    VocaNet.notifyUnauthorized(tokenSnapshot: authToken)
                }
                let (errCode, errMsg) = Self.parseServerError(raw)
                DiagLog.i(
                    Self.tag,
                    "\(request.httpMethod ?? "GET") \(request.url?.path ?? "") \(http.statusCode) (\(errCode)): \(String((errMsg ?? raw).prefix(240)))"
                )
                return .failed(
                    code: errCode.isBlank ? "http_\(http.statusCode)" : errCode,
                    notice: Self.classifyAccountFault(status: http.statusCode, code: errCode),
                    httpStatus: http.statusCode
                )
            }
            guard let root = VocaNet.parseJsonObject(raw), let parsed = parse(root) else {
                DiagLog.i(Self.tag, "\(request.httpMethod ?? "GET") \(request.url?.path ?? "") invalid json: \(String(raw.prefix(240)))")
                return .failed(
                    code: "invalid_response",
                    notice: ProviderFault.hostedInvalidResponse,
                    httpStatus: http.statusCode
                )
            }
            return .ok(parsed)
        }

        do {
            if retryOnNetwork {
                return try await VocaNet.withRetry(
                    maxAttempts: 2,
                    initialDelayMs: 250,
                    shouldRetry: { VocaNet.isTransientNetworkError($0) }
                ) { _ in
                    try await runOnce()
                }
            } else {
                return try await runOnce()
            }
        } catch is CancellationError {
            return .failed(code: "cancelled", notice: "")
        } catch is URLError {
            DiagLog.i(Self.tag, "\(request.httpMethod ?? "GET") \(request.url?.path ?? "") network error")
            return .failed(code: "network", notice: ProviderFault.hostedNetworkFailed)
        } catch {
            DiagLog.i(Self.tag, "\(request.httpMethod ?? "GET") \(request.url?.path ?? "") err: \(error.localizedDescription)")
            return .failed(code: "internal", notice: ProviderFault.hostedFailed)
        }
    }

    private static func parseAuthReply(_ root: [String: Any]) -> AuthReply? {
        guard let token = root.nonBlankStringField("token"),
              let accountObj = root.objField("account"),
              let account = parseAccount(accountObj) else {
            return nil
        }
        return AuthReply(
            token: token,
            expiresAt: root.int64Field("expires_at") ?? 0,
            isNew: root.boolField("is_new") ?? false,
            account: account
        )
    }

    private static func parseAccount(_ obj: [String: Any]) -> HostedAccount? {
        guard let rawCredits = obj.int64Field("credits") else { return nil }
        let credits = max(0, rawCredits)
        let subCredits = max(0, obj.int64Field("subscription_credits") ?? 0)
        let permCredits = max(0, obj.int64Field("permanent_credits") ?? (credits - subCredits))
        return HostedAccount(
            id: obj.stringField("id") ?? "",
            appleAccountToken: obj.stringField("apple_account_token") ?? "",
            email: obj.stringField("email") ?? "",
            credits: credits,
            estimatedTurns: max(0, obj.int64Field("estimated_turns") ?? HostedSettings.estimateTurns(credits)),
            estimatedMinutes: max(0, obj.int64Field("estimated_minutes") ?? HostedSettings.estimateMinutes(credits)),
            subscriptionCredits: subCredits,
            permanentCredits: permCredits
        )
    }

    private static func parseVoices(_ array: [Any]?) -> [VoiceOption] {
        (array ?? []).compactMap { elem in
            guard let obj = elem as? [String: Any],
                  let id = obj.nonBlankStringField("id") else { return nil }
            return VoiceOption(
                id: id,
                style: obj.stringField("style") ?? "",
                name: obj.nonBlankStringField("name") ?? id
            )
        }
    }

    private static func parseBillingState(_ obj: [String: Any]?, account: HostedAccount) -> HostedBillingState {
        guard let obj else {
            return HostedBillingState(
                subscriptionCredits: account.subscriptionCredits,
                permanentCredits: account.permanentCredits
            )
        }
        let parsedPlans: [SubscriptionPlanOption] = (obj.arrayField("subscription_plans") ?? []).compactMap { elem in
            guard let p = elem as? [String: Any],
                  let id = p.nonBlankStringField("id") else { return nil }
            let credits = max(0, p.int64Field("credits_per_cycle") ?? 0)
            let usd = p.nonBlankStringField("price_usd").map { $0.hasPrefix("$") ? $0 : "$\($0)" } ?? ""
            let fallbackPlan = HostedBillingState.defaultSubscriptionPlans.first { $0.id == id }
            return SubscriptionPlanOption(
                id: id,
                name: p.nonBlankStringField("name") ?? id,
                creditsPerCycle: credits,
                unitAmountCents: max(0, p.int64Field("unit_amount_cents") ?? 0),
                priceYuan: p.stringField("price_yuan") ?? "",
                appleProductId: p.nonBlankStringField("apple_product_id") ?? AppleIAPProductIDs.productId(forSubscriptionPlanId: id),
                defaultUsdPrice: usd.isEmpty ? (fallbackPlan?.defaultUsdPrice ?? "") : usd,
                tag: p.nonBlankStringField("tag") ?? fallbackPlan?.tag,
                estimatedMinutes: max(0, p.int64Field("estimated_minutes") ?? HostedSettings.estimateMinutes(credits))
            )
        }
        let plans = parsedPlans.isEmpty ? HostedBillingState.defaultSubscriptionPlans : parsedPlans

        return HostedBillingState(
            subscriptionEnabled: obj.boolField("subscription_enabled") ?? false,
            autoRenewalEnabled: false,
            environment: obj.nonBlankStringField("environment") ?? "off",
            autoRenewalMode: "off",
            subscriptionCredits: account.subscriptionCredits,
            permanentCredits: account.permanentCredits,
            subscription: obj.objField("subscription").flatMap(parseActiveSubscription),
            subscriptionPlans: plans,
            autoRenewal: nil,
            autoRenewalPacks: [],
            autoRenewalThresholds: []
        )
    }

    private static func parseActiveSubscription(_ obj: [String: Any]) -> ActiveSubscription? {
        guard let subId = obj.nonBlankStringField("subscription_id") else { return nil }
        return ActiveSubscription(
            subscriptionId: subId,
            planId: obj.stringField("plan_id") ?? "",
            planName: obj.stringField("plan_name") ?? "",
            priceYuan: obj.stringField("price_yuan") ?? "",
            status: (obj.stringField("status") ?? "").uppercased(),
            periodCredits: max(0, obj.int64Field("period_credits") ?? 0),
            remainingCredits: max(0, obj.int64Field("remaining_credits") ?? 0),
            currentPeriodStartSec: max(0, obj.int64Field("current_period_start") ?? 0),
            currentPeriodEndSec: max(0, obj.int64Field("current_period_end") ?? 0),
            cancelAtPeriodEnd: obj.boolField("cancel_at_period_end") ?? false,
            pendingPlanId: obj.stringField("pending_plan_id") ?? "",
            pendingPlanName: obj.stringField("pending_plan_name") ?? ""
        )
    }

    public static func parseServerError(_ raw: String) -> (String, String?) {
        guard let root = VocaNet.parseJsonObject(raw),
              let err = root.objField("error") else {
            return ("", nil)
        }
        return (err.stringField("code") ?? "", err.stringField("message"))
    }

    public static func classifyAccountFault(status: Int, code: String) -> String {
        switch code {
        case "invalid_email": return "请输入有效的邮箱地址"
        case "invalid_input": return "请输入邮箱与验证码"
        case "otp_invalid": return "验证码无效或已过期"
        case "mailer_unavailable": return "验证码发送失败，请稍后重试"
        case "apple_auth_failed": return "Apple 登录校验失败，请重试"
        case "account_suspended": return "该账号已停用"
        case "apple_iap_unconfigured": return "Apple 订阅通道暂未开启"
        case "apple_api_unavailable": return "App Store 查单暂未连通，请稍后重试"
        case "invalid_jws": return "Apple 交易凭证格式无效"
        case "invalid_signature": return "Apple 交易签名校验失败"
        case "bundle_id_mismatch": return "应用标识不匹配"
        case "invalid_environment": return "当前环境不支持该凭证"
        case "transaction_revoked": return "该笔订阅已撤销或退款"
        case "subscription_expired": return "该订阅周期已过期"
        case "unknown_product": return "未知的订阅方案"
        case "transaction_conflict": return "该笔订阅已绑定其他账号"
        case "too_many_transactions": return "单次同步交易数量超出限制"
        case "subscription_unconfigured": return "连续订阅通道暂未开启"
        case "subscription_unavailable", "subscription_sync_failed", "subscription_modify_failed":
            return "订阅服务暂时不可用，请稍后重试"
        case "invalid_plan", "invalid_transition": return "当前方案不支持该操作"
        case "no_active_subscription": return "当前没有生效中的订阅"
        case "quota_exhausted": return ProviderFault.quota
        case "rate_limited": return "请求过于频繁，请稍后重试"
        case "unauthorized": return ProviderFault.hostedSessionExpired
        default:
            switch status {
            case 401: return ProviderFault.hostedSessionExpired
            case 402: return ProviderFault.quota
            case 404: return ProviderFault.hostedAccountUnavailable
            case 409: return "该订阅已绑定其他账号或状态冲突"
            case 429: return "请求过于频繁，请稍后重试"
            case 400: return "请检查输入内容"
            default: return ProviderFault.hostedFailed
            }
        }
    }
}

public struct VoidResult: Hashable, Sendable {
    public init() {}
}
