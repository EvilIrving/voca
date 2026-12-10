import Foundation
import UIKit

/// 托管模式下显式触发的客户端上报通道：崩溃报告、匿名遥测、问题反馈与诊断日志直传；
/// 统一携带 `platform = "ios"`、`app_version`、`version_code`、`sdk_int`（iOS 主版本）、`device_model` 与 `install_id`。
public final class ClientReporter: @unchecked Sendable {
    private static let tag = "REPORT"
    private static let feedbackEmpty = "请输入反馈内容"
    private static let feedbackFailed = "提交失败，请稍后重试"

    private let session: URLSession

    public init(session: URLSession = VocaNet.makeSession(requestTimeout: 20, resourceTimeout: 30)) {
        self.session = session
    }

    public func uploadPendingCrash(baseUrl: String) async -> Bool {
        guard let crashText = CrashGuard.readPendingCrash(), !crashText.isBlank else {
            return false
        }
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/client/crash") else {
            DiagLog.w(Self.tag, "crash upload skipped unsafe endpoint")
            return false
        }
        var payload = clientMetaDict(installId: Telemetry.shared.installId())
        payload["report"] = crashText

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(payload)

        do {
            let (_, http) = try await VocaNet.data(for: req, session: session, hosted: true)
            guard (200...299).contains(http.statusCode) else {
                DiagLog.w(Self.tag, "crash upload http failed", fields: ["status": http.statusCode])
                return false
            }
            CrashGuard.clearPendingCrash()
            DiagLog.i(Self.tag, "crash uploaded")
            return true
        } catch {
            DiagLog.w(Self.tag, "crash upload failed", error: error)
            return false
        }
    }

    public func telemetryTransport(baseUrl: String) -> TelemetryTransport {
        ClientTelemetryTransport(reporter: self, baseUrl: baseUrl)
    }

    fileprivate func sendEvents(baseUrl: String, installId: String, events: [TelemetryEvent]) async -> Bool {
        if events.isEmpty { return true }
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/client/events") else {
            DiagLog.w(Self.tag, "telemetry upload skipped unsafe endpoint")
            return false
        }
        let cleanId = installId.isBlank ? Telemetry.shared.installId() : installId.trimmingCharacters(in: .whitespacesAndNewlines)
        var payload = clientMetaDict(installId: cleanId)
        payload["events"] = events.map { ev in
            [
                "ts_ms": ev.tsMs,
                "name": ev.name,
                "attrs": ev.attrs,
            ] as [String: Any]
        }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.httpBody = VocaNet.encodeJson(payload)

        do {
            let (_, http) = try await VocaNet.data(for: req, session: session, hosted: true)
            if !(200...299).contains(http.statusCode) {
                DiagLog.w(Self.tag, "telemetry upload http failed", fields: ["status": http.statusCode, "count": events.count])
                return false
            }
            return true
        } catch {
            DiagLog.w(Self.tag, "telemetry upload failed", fields: ["count": events.count], error: error)
            return false
        }
    }

    public func submitFeedback(
        baseUrl: String,
        message: String,
        contact: String = "",
        attachDiagLog: Bool = true,
        sessionToken: String? = nil
    ) async -> FeedbackResult {
        let cleanMessage = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanMessage.isEmpty else { return .failed(Self.feedbackEmpty) }
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/client/feedback") else {
            return .failed(ProviderFault.hostedUnavailable)
        }

        let boundary = "VocaFeedback-\(UUID().uuidString.replacingOccurrences(of: "-", with: ""))"
        var fields = metaFormFields()
        fields.append((name: "message", value: cleanMessage))
        fields.append((name: "contact", value: contact.trimmingCharacters(in: .whitespacesAndNewlines)))

        var files: [(name: String, filename: String, mimeType: String, data: Data)] = []
        if attachDiagLog {
            let logText = DiagLog.shared.readRecent()
            if !logText.isBlank {
                files.append((name: "diag_log", filename: "diag.log", mimeType: "text/plain; charset=utf-8", data: Data(logText.utf8)))
            }
        }

        let cleanToken = sessionToken?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        if !cleanToken.isEmpty { req.setBearer(cleanToken) }
        req.httpBody = VocaNet.makeMultipartBody(boundary: boundary, fields: fields, files: files)

        do {
            let (_, http) = try await VocaNet.data(for: req, session: session, hosted: true)
            if !(200...299).contains(http.statusCode) {
                if http.statusCode == 401 && !cleanToken.isEmpty {
                    VocaNet.notifyUnauthorized(tokenSnapshot: cleanToken)
                }
                DiagLog.w(Self.tag, "feedback http failed", fields: ["status": http.statusCode])
                let notice: String
                if http.statusCode == 401 && !cleanToken.isEmpty {
                    notice = ProviderFault.hostedSessionExpired
                } else if http.statusCode == 429 {
                    notice = ProviderFault.busy
                } else {
                    notice = Self.feedbackFailed
                }
                return .failed(notice)
            }
            DiagLog.i(Self.tag, "feedback submitted")
            return .sent
        } catch is URLError {
            return .failed(ProviderFault.networkFailed)
        } catch {
            DiagLog.w(Self.tag, "feedback failed", error: error)
            return .failed(Self.feedbackFailed)
        }
    }

    public func uploadDiagLog(
        baseUrl: String,
        reason: String = "manual",
        sessionToken: String? = nil
    ) async -> Bool {
        let content = DiagLog.shared.readRecent()
        guard !content.isBlank else { return false }
        guard let url = HostedHttp.endpoint(baseUrl: baseUrl, path: "/v1/client/logs") else {
            return false
        }
        let cleanReason = reason.isBlank ? "manual" : reason.trimmingCharacters(in: .whitespacesAndNewlines)
        let boundary = "VocaLogs-\(UUID().uuidString.replacingOccurrences(of: "-", with: ""))"
        var fields = metaFormFields()
        fields.append((name: "reason", value: cleanReason))
        let files = [(name: "diag_log", filename: "diag.log", mimeType: "text/plain; charset=utf-8", data: Data(content.utf8))]

        let cleanToken = sessionToken?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        if !cleanToken.isEmpty { req.setBearer(cleanToken) }
        req.httpBody = VocaNet.makeMultipartBody(boundary: boundary, fields: fields, files: files)

        do {
            let (_, http) = try await VocaNet.data(for: req, session: session, hosted: true)
            if !(200...299).contains(http.statusCode) {
                if http.statusCode == 401 && !cleanToken.isEmpty {
                    VocaNet.notifyUnauthorized(tokenSnapshot: cleanToken)
                }
                DiagLog.w(Self.tag, "diag log upload http failed", fields: ["status": http.statusCode, "reason": cleanReason])
                return false
            }
            DiagLog.i(Self.tag, "diag log uploaded", fields: ["reason": cleanReason])
            return true
        } catch {
            DiagLog.w(Self.tag, "diag log upload failed", error: error)
            return false
        }
    }

    // MARK: - Device Metadata

    private func clientMetaDict(installId: String) -> [String: Any] {
        [
            "platform": "ios",
            "app_version": Self.appVersion(),
            "version_code": Self.versionCode(),
            "sdk_int": Self.iosMajorVersion(),
            "device_model": Self.deviceModel(),
            "install_id": installId,
        ]
    }

    private func metaFormFields() -> [(name: String, value: String)] {
        [
            ("platform", "ios"),
            ("app_version", Self.appVersion()),
            ("version_code", String(Self.versionCode())),
            ("sdk_int", String(Self.iosMajorVersion())),
            ("device_model", Self.deviceModel()),
            ("install_id", Telemetry.shared.installId()),
        ]
    }

    private static func appVersion() -> String {
        (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "1.0.0"
    }

    private static func versionCode() -> Int {
        Int((Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String) ?? "") ?? 1
    }

    private static func iosMajorVersion() -> Int {
        ProcessInfo.processInfo.operatingSystemVersion.majorVersion
    }

    private static func deviceModel() -> String {
        var sysinfo = utsname()
        uname(&sysinfo)
        let machine = withUnsafePointer(to: &sysinfo.machine) { ptr in
            ptr.withMemoryRebound(to: CChar.self, capacity: Int(_SYS_NAMELEN)) {
                String(cString: $0)
            }
        }
        return machine.isBlank ? "iPhone" : machine
    }
}

private struct ClientTelemetryTransport: TelemetryTransport {
    let reporter: ClientReporter
    let baseUrl: String

    func send(installId: String, events: [TelemetryEvent]) async -> Bool {
        await reporter.sendEvents(baseUrl: baseUrl, installId: installId, events: events)
    }
}
