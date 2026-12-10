import Combine
import CryptoKit
import Foundation
import Network

/// 统一网络底座：复用 `URLSession`、请求追踪头、重试退避、HTTPS 安全校验、401 通知与连通性监听。
public enum VocaNet {
    public static let headerRequestId = "X-Request-Id"
    public static let headerTraceparent = "traceparent"
    public static let headerIdempotencyKey = "Idempotency-Key"

    private static let slowCallMs: Int64 = 3_000
    private static let maxRetryDelayMs: Int64 = 10_000
    private static let localCleartextHosts: Set<String> = ["127.0.0.1", "localhost", "10.0.2.2", "::1"]

    private static let handlerLock = NSLock()
    private static var unauthorizedHandler: (@Sendable (String) -> Void)?

    public static let sharedSession: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 120
        config.httpMaximumConnectionsPerHost = 12
        config.waitsForConnectivity = false
        return URLSession(configuration: config)
    }()

    public static let streamingSession: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 60
        config.timeoutIntervalForResource = 300
        config.httpMaximumConnectionsPerHost = 12
        config.waitsForConnectivity = false
        return URLSession(configuration: config)
    }()

    public static func makeSession(requestTimeout: TimeInterval = 30, resourceTimeout: TimeInterval = 90) -> URLSession {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = requestTimeout
        config.timeoutIntervalForResource = resourceTimeout
        config.httpMaximumConnectionsPerHost = 12
        config.waitsForConnectivity = false
        return URLSession(configuration: config)
    }

    public static func newRequestId() -> String {
        String(UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased().prefix(16))
    }

    public static func newIdempotencyKey() -> String {
        UUID().uuidString.lowercased()
    }

    /// W3C traceparent（版本 00，32 位 hex trace-id + 16 位 hex parent-id + sampled 标志 01）。
    public static func newTraceparent() -> String {
        let traceId = UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()
        let parentId = String(UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased().prefix(16))
        return "00-\(traceId)-\(parentId)-01"
    }

    /// 补齐托管请求所需的 `X-Request-Id` 与 `traceparent`。
    public static func decorateHostedRequest(_ request: inout URLRequest) {
        if (request.value(forHTTPHeaderField: headerRequestId) ?? "").isBlank {
            request.setValue(newRequestId(), forHTTPHeaderField: headerRequestId)
        }
        if (request.value(forHTTPHeaderField: headerTraceparent) ?? "").isBlank {
            request.setValue(newTraceparent(), forHTTPHeaderField: headerTraceparent)
        }
    }

    public static func setUnauthorizedHandler(_ handler: (@Sendable (String) -> Void)?) {
        handlerLock.lock()
        unauthorizedHandler = handler
        handlerLock.unlock()
    }

    /// 托管链路收到 401 时附带当时使用的令牌快照上报，由上层比对后决定是否登出。
    public static func notifyUnauthorized(tokenSnapshot: String) {
        let trimmed = tokenSnapshot.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let handler = handlerLock.withLock { unauthorizedHandler }
        handler?(trimmed)
    }

    /// 正式版仅允许 HTTPS；DEBUG 下放行本机回环地址便于本地调试。
    public static func isSafeEndpointUrl(
        _ rawUrl: String,
        allowLocalCleartext: Bool = defaultAllowLocalCleartext
    ) -> Bool {
        let trimmed = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              let host = url.host?.lowercased(),
              !host.isEmpty else {
            return false
        }
        switch scheme {
        case "https":
            return true
        case "http":
            return allowLocalCleartext && localCleartextHosts.contains(host)
        default:
            return false
        }
    }

    #if DEBUG
    public static let defaultAllowLocalCleartext = true
    #else
    public static let defaultAllowLocalCleartext = false
    #endif

    /// 指数退避 + 随机抖动重试；`CancellationError` 绝不重试，立即向上传播。
    public static func withRetry<T>(
        maxAttempts: Int = 2,
        initialDelayMs: Int64 = 250,
        shouldRetry: (Error) -> Bool = { isTransientNetworkError($0) },
        operation: (Int) async throws -> T
    ) async throws -> T {
        let attempts = max(1, maxAttempts)
        var delayMs = max(0, initialDelayMs)
        let delayCap = max(maxRetryDelayMs, delayMs)
        var lastError: Error?

        for attempt in 1...attempts {
            try Task.checkCancellation()
            do {
                return try await operation(attempt)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                lastError = error
                if attempt >= attempts || !shouldRetry(error) {
                    throw error
                }
                if delayMs > 0 {
                    let jitterBound = max(1, delayMs / 2)
                    let jitter = Int64.random(in: 0..<jitterBound)
                    let totalMs = delayMs + jitter
                    try await Task.sleep(nanoseconds: UInt64(totalMs) * 1_000_000)
                    delayMs = min(delayCap, delayMs * 2)
                }
            }
        }
        throw lastError ?? URLError(.unknown)
    }

    public static func isTransientNetworkError(_ error: Error) -> Bool {
        if error is CancellationError { return false }
        if let httpErr = error as? VocaHttpTransientError {
            return httpErr.statusCode == 502 || httpErr.statusCode == 503 || httpErr.statusCode == 504
        }
        if let urlErr = error as? URLError {
            switch urlErr.code {
            case .cancelled:
                return false
            case .timedOut, .cannotFindHost, .cannotConnectToHost, .networkConnectionLost,
                 .dnsLookupFailed, .notConnectedToInternet, .internationalRoamingOff,
                 .dataNotAllowed, .secureConnectionFailed:
                return true
            default:
                return true
            }
        }
        return false
    }

    /// 统一发送常规 HTTP 请求，自动注入追踪头（托管）并记录慢请求或非 2xx（仅路径与状态码，不落查询串与密钥）。
    public static func data(
        for request: URLRequest,
        session: URLSession = sharedSession,
        hosted: Bool = false
    ) async throws -> (Data, HTTPURLResponse) {
        var req = request
        if hosted {
            decorateHostedRequest(&req)
        }
        let start = Date()
        let (data, response) = try await session.data(for: req)
        guard let http = response as? HTTPURLResponse else {
            throw URLError(.badServerResponse)
        }
        let elapsedMs = Int64(Date().timeIntervalSince(start) * 1_000)
        if http.statusCode >= 400 || elapsedMs >= slowCallMs {
            let reqId = http.value(forHTTPHeaderField: headerRequestId)
                ?? req.value(forHTTPHeaderField: headerRequestId)
                ?? ""
            let host = req.url?.host ?? ""
            let path = req.url?.path ?? ""
            DiagLog.i(
                "NET",
                "\(req.httpMethod ?? "GET") \(host)\(path)",
                fields: ["status": http.statusCode, "totalMs": elapsedMs, "reqId": reqId]
            )
        }
        return (data, http)
    }

    /// 统一发起流式响应请求（SSE / 分块 PCM）。
    public static func bytes(
        for request: URLRequest,
        session: URLSession = streamingSession,
        hosted: Bool = false
    ) async throws -> (URLSession.AsyncBytes, HTTPURLResponse) {
        var req = request
        if hosted {
            decorateHostedRequest(&req)
        }
        let (stream, response) = try await session.bytes(for: req)
        guard let http = response as? HTTPURLResponse else {
            throw URLError(.badServerResponse)
        }
        if http.statusCode >= 400 {
            let reqId = http.value(forHTTPHeaderField: headerRequestId)
                ?? req.value(forHTTPHeaderField: headerRequestId)
                ?? ""
            DiagLog.i(
                "NET",
                "\(req.httpMethod ?? "GET") \(req.url?.host ?? "")\(req.url?.path ?? "")",
                fields: ["status": http.statusCode, "reqId": reqId]
            )
        }
        return (stream, http)
    }

    // MARK: - Crypto & URL helpers

    public static func hmacSha1Base64(secret: String, message: String) -> String {
        let key = SymmetricKey(data: Data(secret.utf8))
        let mac = HMAC<Insecure.SHA1>.authenticationCode(for: Data(message.utf8), using: key)
        return Data(mac).base64EncodedString()
    }

    public static func hmacSha256Base64(secret: String, message: String) -> String {
        let key = SymmetricKey(data: Data(secret.utf8))
        let mac = HMAC<SHA256>.authenticationCode(for: Data(message.utf8), using: key)
        return Data(mac).base64EncodedString()
    }

    /// RFC 3986 严格查询值编码（与 Java `URLEncoder.encode(...).replace("+", "%20")` 一致）。
    public static func rfc3986Encode(_ value: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-_.~")
        return value.addingPercentEncoding(withAllowedCharacters: allowed) ?? value
    }

    public static func parseJsonObject(_ raw: String) -> [String: Any]? {
        guard let data = raw.data(using: .utf8) else { return nil }
        return parseJsonObject(data)
    }

    public static func parseJsonObject(_ data: Data) -> [String: Any]? {
        (try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed])) as? [String: Any]
    }

    public static func encodeJson(_ object: Any) -> Data {
        (try? JSONSerialization.data(withJSONObject: object, options: [])) ?? Data()
    }

    public static func makeMultipartBody(
        boundary: String,
        fields: [(name: String, value: String)],
        files: [(name: String, filename: String, mimeType: String, data: Data)]
    ) -> Data {
        var body = Data()
        for field in fields {
            body.append(Data("--\(boundary)\r\n".utf8))
            body.append(Data("Content-Disposition: form-data; name=\"\(field.name)\"\r\n\r\n".utf8))
            body.append(Data("\(field.value)\r\n".utf8))
        }
        for file in files {
            body.append(Data("--\(boundary)\r\n".utf8))
            body.append(Data("Content-Disposition: form-data; name=\"\(file.name)\"; filename=\"\(file.filename)\"\r\n".utf8))
            body.append(Data("Content-Type: \(file.mimeType)\r\n\r\n".utf8))
            body.append(file.data)
            body.append(Data("\r\n".utf8))
        }
        body.append(Data("--\(boundary)--\r\n".utf8))
        return body
    }
}

public struct VocaHttpTransientError: Error, Sendable {
    public let statusCode: Int
    public let notice: String

    public init(statusCode: Int, notice: String) {
        self.statusCode = statusCode
        self.notice = notice
    }
}

/// URLRequest 便捷扩展。
public extension URLRequest {
    mutating func setBearer(_ token: String) {
        setValue("Bearer \(token.trimmingCharacters(in: .whitespacesAndNewlines))", forHTTPHeaderField: "Authorization")
    }
}

/// 宽松 JSON 字段读取扩展（与 Android `VocaNet.kt` JSON 扩展一一对齐）。
public extension Dictionary where Key == String, Value == Any {
    func objField(_ key: String) -> [String: Any]? {
        self[key] as? [String: Any]
    }

    func arrayField(_ key: String) -> [Any]? {
        self[key] as? [Any]
    }

    func stringField(_ key: String) -> String? {
        if let s = self[key] as? String { return s }
        if let num = self[key] as? NSNumber {
            if CFGetTypeID(num) == CFBooleanGetTypeID() { return num.boolValue ? "true" : "false" }
            return num.stringValue
        }
        return nil
    }

    func nonBlankStringField(_ key: String) -> String? {
        guard let s = stringField(key)?.trimmingCharacters(in: .whitespacesAndNewlines), !s.isEmpty else {
            return nil
        }
        return s
    }

    func intField(_ key: String) -> Int? {
        if let num = self[key] as? NSNumber, CFGetTypeID(num) != CFBooleanGetTypeID() {
            return num.intValue
        }
        if let s = self[key] as? String {
            return Int(s.trimmingCharacters(in: .whitespacesAndNewlines))
        }
        return nil
    }

    func int64Field(_ key: String) -> Int64? {
        if let num = self[key] as? NSNumber, CFGetTypeID(num) != CFBooleanGetTypeID() {
            return num.int64Value
        }
        if let s = self[key] as? String {
            return Int64(s.trimmingCharacters(in: .whitespacesAndNewlines))
        }
        return nil
    }

    func doubleField(_ key: String) -> Double? {
        if let num = self[key] as? NSNumber, CFGetTypeID(num) != CFBooleanGetTypeID() {
            return num.doubleValue
        }
        if let s = self[key] as? String {
            return Double(s.trimmingCharacters(in: .whitespacesAndNewlines))
        }
        return nil
    }

    func boolField(_ key: String) -> Bool? {
        if let num = self[key] as? NSNumber, CFGetTypeID(num) == CFBooleanGetTypeID() {
            return num.boolValue
        }
        if let s = self[key] as? String {
            switch s.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
            case "true", "1", "yes": return true
            case "false", "0", "no": return false
            default: return nil
            }
        }
        return nil
    }
}

/// 实时网络连通性监听（`NWPathMonitor`），供输入条与设置页提示离线态。
@MainActor
public final class NetworkMonitor: ObservableObject {
    @Published public private(set) var isOnline: Bool = true

    private let monitor = NWPathMonitor()
    private let queue = DispatchQueue(label: "cain.com.voca.netmonitor", qos: .utility)

    public init() {
        monitor.pathUpdateHandler = { [weak self] path in
            let online = (path.status == .satisfied)
            Task { @MainActor [weak self] in
                guard let self else { return }
                if self.isOnline != online {
                    self.isOnline = online
                }
            }
        }
        monitor.start(queue: queue)
    }

    deinit {
        monitor.cancel()
    }
}
