import Foundation

/// 供应商报错归类（与 Android `ProviderFault.kt` 1:1 对齐）：
/// 原始协议文本与 JSON 只落诊断日志，界面只展示归类后的一句中文提示。
public enum ProviderFault {
    public static let quota = "额度已用完，请订阅"
    public static let busy = "请求太频繁，请稍后重试"
    public static let key = "apikey 无效，请在设置中检查"
    public static let region = "当前地区不可用，请检查网络"
    public static let config = "模型或音色不可用，请在设置中更换"

    public static let networkFailed = "未连通，请检查网络"
    public static let serviceFailed = "服务异常，请稍后重试"
    public static let unsafeEndpoint = "接口地址必须使用 HTTPS"

    public static let asrFailed = "语音识别失败，请稍后重试"
    public static let asrInvalidResponse = "语音识别返回异常，请重试"
    public static let asrTimeout = "语音识别超时，请稍后重试"
    public static let asrInterrupted = "语音识别连接中断，请重试"

    public static let ttsFailed = "语音合成失败，请稍后重试"
    public static let ttsNetworkFailed = "语音合成未连通，请检查网络"
    public static let ttsInvalidResponse = "语音合成返回异常，请重试"
    public static let ttsTimeout = "语音合成超时，请稍后重试"
    public static let ttsInterrupted = "语音合成连接中断，请重试"

    public static let chatFailed = "对话服务异常，请稍后重试"
    public static let chatEmpty = "对话模型返回为空，请重试"

    public static let hostedRelogin = "请重新登录托管账号"
    public static let hostedUnavailable = "托管服务暂不可用"
    public static let hostedAccountUnavailable = "托管服务暂不可用，请稍后重试"
    public static let hostedNetworkFailed = "托管服务未连通，请检查网络"
    public static let hostedFailed = "托管服务异常，请稍后重试"
    public static let hostedInvalidResponse = "托管服务返回异常，请稍后重试"
    public static let hostedSessionExpired = "登录状态已失效，请重新登录"

    /// 优先级：Key -> Quota -> Busy -> Region -> Config。
    private static let rules: [(String, [String])] = [
        (
            key,
            [
                "api key", "api_key", "apikey", "unauthenticated", "unauthorized", "forbidden",
                "permission", "401", "403", "密钥", "鉴权",
            ]
        ),
        (
            quota,
            [
                "spending cap", "quota", "resource_exhausted", "resource pack", "exhausted",
                "allowance", "insufficient_quota", "insufficient balance", "insufficient_balance",
                "billing", "credit", "balance", "payment",
                "额度", "余额", "欠费", "耗尽",
            ]
        ),
        (
            busy,
            ["rate limit", "ratelimit", "too many requests", "concurrency", "429", "并发", "限流"]
        ),
        (
            region,
            ["location", "region", "country", "地区", "区域"]
        ),
        (
            config,
            [
                "invalid_request", "invalid argument", "invalid voice", "invalid model",
                "model not found", "not found", "does not exist", "unsupported", "unknown name",
                "400", "模型", "音色",
            ]
        ),
    ]

    public static func notice(_ hints: String?...) -> String {
        messageList(hints) ?? ""
    }

    public static func message(_ hints: String?...) -> String? {
        messageList(hints)
    }

    public static func messageList(_ hints: [String?]) -> String? {
        let hay = hints.compactMap { $0 }.joined(separator: " ").lowercased()
        guard !hay.isBlank else { return nil }
        return rules.first { _, keys in
            keys.contains { hay.contains($0) }
        }?.0
    }

    public static func classifyHttp(code: Int, hints: String?...) -> String? {
        classifyHttpList(code: code, hints: hints)
    }

    public static func classifyHttpList(code: Int, hints: [String?]) -> String? {
        var combined: [String?] = []
        if code > 0 { combined.append(String(code)) }
        combined.append(contentsOf: hints)
        if let matched = messageList(combined) { return matched }
        switch code {
        case 401, 403: return key
        case 402: return quota
        case 429: return busy
        case 400, 404: return config
        default: return nil
        }
    }

    public static func stageFault(
        stage: String,
        fallback: String,
        code: Int,
        hints: String?...
    ) -> String {
        if let mapped = classifyHttpList(code: code, hints: hints) {
            return "\(stage)：\(mapped)"
        }
        return fallback
    }

    public static func hostedStageFault(
        stage: String,
        fallback: String,
        code: Int,
        hints: String?...
    ) -> String {
        switch code {
        case 402: return "\(stage)：\(quota)"
        case 401: return "\(stage)：\(hostedRelogin)"
        case 429: return "\(stage)：\(busy)"
        default:
            if let mapped = classifyHttpList(code: code, hints: hints) {
                return "\(stage)：\(mapped)"
            }
            return fallback
        }
    }

    public static func classifyException(
        _ error: Error,
        networkNotice: String = networkFailed,
        fallbackNotice: String = serviceFailed
    ) -> String {
        if error is URLError || (error as NSError).domain == NSURLErrorDomain {
            return networkNotice
        }
        return fallbackNotice
    }
}
