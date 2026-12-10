import Foundation
import SwiftUI

/// 路由的空间呈现方式，与顶栏返回/关闭语义一一对应：
/// - `horizontal`：带返回键的层级子页，右侧滑入、右侧滑出，下层向左 28% 视差避让并压暗；
/// - `vertical`：带关闭键或独立任务/庆祝态的全屏模态层，底部升起、向下收起，下层居中缩退至 0.96。
public enum RoutePresentation: Hashable, Sendable {
    case horizontal
    case vertical
}

public enum VocaRoute: Hashable, Sendable {
    case onboarding
    case chat
    case vocab
    case vocabDetail(word: String)
    case blindTest
    case profile
    case topup
    case topupSuccess(
        addedCredits: Int64,
        totalCredits: Int64,
        kind: TopupSuccessKind = .pack,
        detail: String = ""
    )
    case settings
    case providerDetail(group: ProviderGroup)
    case textEditor(kind: NightEditorKind)

    public var key: String {
        switch self {
        case .onboarding: return "onboarding"
        case .chat: return "chat"
        case .vocab: return "vocab"
        case .vocabDetail(let word): return "vocab_detail:\(word)"
        case .blindTest: return "blind_test"
        case .profile: return "profile"
        case .topup: return "topup"
        case .topupSuccess(let added, let total, let kind, let detail):
            if kind == .pack && detail.isEmpty {
                return "topup_success:\(added):\(total)"
            }
            return "topup_success:\(added):\(total):\(kind.rawValue):\(detail)"
        case .settings: return "settings"
        case .providerDetail(let group): return "provider_detail:\(group.rawValue)"
        case .textEditor(let kind): return "editor:\(kind.rawValue)"
        }
    }

    public var presentation: RoutePresentation {
        switch self {
        case .chat, .profile, .settings, .topup, .vocab, .vocabDetail, .providerDetail, .textEditor:
            return .horizontal
        case .blindTest, .onboarding, .topupSuccess:
            return .vertical
        }
    }

    public static func fromKey(_ key: String) -> VocaRoute? {
        let raw = key.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = raw.lowercased()
        switch lower {
        case "onboarding": return .onboarding
        case "chat": return .chat
        case "vocab": return .vocab
        case "blind_test": return .blindTest
        case "profile": return .profile
        case "topup": return .topup
        case "settings": return .settings
        default: break
        }
        if raw.hasPrefix("vocab_detail:") {
            let word = String(raw.dropFirst("vocab_detail:".count))
            return word.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : .vocabDetail(word: word)
        }
        if raw.hasPrefix("topup_success:") {
            let rest = String(raw.dropFirst("topup_success:".count))
            let parts = rest.split(separator: ":", maxSplits: 3, omittingEmptySubsequences: false).map(String.init)
            guard parts.count >= 2,
                  let added = Int64(parts[0]),
                  let total = Int64(parts[1]) else {
                return nil
            }
            let kind = (parts.count >= 3 ? TopupSuccessKind(rawValue: parts[2]) : nil) ?? .pack
            let detail = parts.count >= 4 ? parts[3] : ""
            return .topupSuccess(addedCredits: added, totalCredits: total, kind: kind, detail: detail)
        }
        if lower.hasPrefix("provider_detail:") {
            let gName = String(lower.dropFirst("provider_detail:".count))
            return ProviderGroup.allCases.first { $0.rawValue == gName }.map { .providerDetail(group: $0) }
        }
        if lower.hasPrefix("editor:") {
            let eName = String(lower.dropFirst("editor:".count))
            return NightEditorKind(rawValue: eName).map { .textEditor(kind: $0) }
        }
        return nil
    }

    public static func fromDeepLink(_ uri: String) -> VocaRoute? {
        let trimmed = uri.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let sep = trimmed.range(of: "://") else { return nil }
        let scheme = String(trimmed[..<sep.lowerBound])
        guard scheme.caseInsensitiveCompare("voca") == .orderedSame else { return nil }
        let remainder = String(trimmed[sep.upperBound...])
        let stopChars = CharacterSet(charactersIn: "/?#")
        let hostEnd = remainder.rangeOfCharacter(from: stopChars)?.lowerBound ?? remainder.endIndex
        let host = String(remainder[..<hostEnd])
        guard !host.isEmpty else { return nil }

        let queryStart = remainder.rangeOfCharacter(from: CharacterSet(charactersIn: "?#"))?.lowerBound ?? remainder.endIndex
        let path = String(remainder[hostEnd..<queryStart]).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard path.isEmpty else { return nil }

        switch host.lowercased() {
        case "chat": return .chat
        case "vocab": return .vocab
        case "settings": return .settings
        case "profile": return .profile
        case "topup": return .topup
        default: return nil
        }
    }
}

/// 声明式路由栈：以 `.chat` 为不可弹出的根页面，顶层页面去重且回退无循环。
@MainActor
public final class VocaRouter: ObservableObject {
    @Published public private(set) var stack: [VocaRoute]
    public var routeGuard: ((VocaRoute) -> VocaRoute?)?

    public init(
        initialStack: [VocaRoute] = [.chat],
        routeGuard: ((VocaRoute) -> VocaRoute?)? = nil
    ) {
        self.routeGuard = routeGuard
        self.stack = Self.normalizeStack(initialStack)
    }

    public var current: VocaRoute {
        stack.last ?? .chat
    }

    public var canPop: Bool {
        stack.count > 1
    }

    public func navigate(_ route: VocaRoute) {
        _ = navigateInternal(route)
    }

    @discardableResult
    public func pop() -> Bool {
        guard stack.count > 1 else { return false }
        stack.removeLast()
        return true
    }

    public func popToRoot() {
        if stack.first != .chat {
            stack = [.chat]
        } else if stack.count > 1 {
            stack = [.chat]
        }
    }

    @discardableResult
    public func handleDeepLink(_ uri: String) -> Bool {
        guard let route = VocaRoute.fromDeepLink(uri) else { return false }
        return navigateInternal(route)
    }

    @discardableResult
    public func handleDeepLink(_ url: URL) -> Bool {
        handleDeepLink(url.absoluteString)
    }

    public func encodeState() -> [String] {
        stack.map(\.key)
    }

    public static func restore(
        keys: [String],
        routeGuard: ((VocaRoute) -> VocaRoute?)? = nil
    ) -> VocaRouter {
        let routes = keys.compactMap(VocaRoute.fromKey)
        return VocaRouter(initialStack: normalizeStack(routes), routeGuard: routeGuard)
    }

    private func navigateInternal(_ route: VocaRoute) -> Bool {
        let target: VocaRoute
        if let routeGuard {
            guard let resolved = routeGuard(route) else { return false }
            target = resolved
        } else {
            target = route
        }
        if let existingIndex = stack.firstIndex(of: target) {
            if stack.count > existingIndex + 1 {
                stack = Array(stack.prefix(existingIndex + 1))
            }
            return true
        }
        stack.append(target)
        return true
    }

    private static func normalizeStack(_ routes: [VocaRoute]) -> [VocaRoute] {
        var normalized: [VocaRoute] = [.chat]
        for route in routes {
            if let existing = normalized.firstIndex(of: route) {
                normalized = Array(normalized.prefix(existing + 1))
            } else {
                normalized.append(route)
            }
        }
        return normalized
    }
}
