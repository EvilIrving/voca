import AuthenticationServices
import Foundation
import UIKit

public enum AppleSignInOutcome: Hashable, Sendable {
    case success(identityToken: String)
    case cancelled
    case failed(String)
}

/// Sign in with Apple 原生异步封装：仅申请 `.email` 作用域并返回 UTF-8 `identityToken` JWT；
/// 用户主动取消静默返回 `.cancelled`，不弹出报错提示。
@MainActor
public final class AppleSignInService: NSObject {
    nonisolated private static let tag = "AppleSignInService"

    private var continuation: CheckedContinuation<AppleSignInOutcome, Never>?
    private var activeController: ASAuthorizationController?

    public override init() {
        super.init()
    }

    public func signIn() async -> AppleSignInOutcome {
        if let existing = continuation {
            continuation = nil
            existing.resume(returning: .cancelled)
        }
        return await withCheckedContinuation { cont in
            self.continuation = cont
            let provider = ASAuthorizationAppleIDProvider()
            let request = provider.createRequest()
            request.requestedScopes = [.email]

            let controller = ASAuthorizationController(authorizationRequests: [request])
            controller.delegate = self
            controller.presentationContextProvider = self
            self.activeController = controller
            controller.performRequests()
        }
    }

    private func finish(with outcome: AppleSignInOutcome) {
        activeController = nil
        guard let cont = continuation else { return }
        continuation = nil
        cont.resume(returning: outcome)
    }
}

extension AppleSignInService: ASAuthorizationControllerDelegate {
    nonisolated public func authorizationController(
        controller: ASAuthorizationController,
        didCompleteWithAuthorization authorization: ASAuthorization
    ) {
        let outcome: AppleSignInOutcome
        if let credential = authorization.credential as? ASAuthorizationAppleIDCredential,
           let tokenData = credential.identityToken,
           let token = String(data: tokenData, encoding: .utf8),
           !token.isBlank {
            outcome = .success(identityToken: token)
        } else {
            outcome = .failed("未获取到 Apple 登录凭证，请重试")
        }
        Task { @MainActor [weak self] in
            self?.finish(with: outcome)
        }
    }

    nonisolated public func authorizationController(
        controller: ASAuthorizationController,
        didCompleteWithError error: Error
    ) {
        let outcome: AppleSignInOutcome
        if let authErr = error as? ASAuthorizationError, authErr.code == .canceled {
            outcome = .cancelled
        } else {
            DiagLog.w(Self.tag, "apple sign-in failed", error: error)
            outcome = .failed("Apple 登录失败，请重试")
        }
        Task { @MainActor [weak self] in
            self?.finish(with: outcome)
        }
    }
}

extension AppleSignInService: ASAuthorizationControllerPresentationContextProviding {
    public func presentationAnchor(for controller: ASAuthorizationController) -> ASPresentationAnchor {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let activeScene = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
        if let keyWindow = activeScene?.windows.first(where: \.isKeyWindow) {
            return keyWindow
        }
        if let firstWindow = activeScene?.windows.first {
            return firstWindow
        }
        return ASPresentationAnchor()
    }
}
