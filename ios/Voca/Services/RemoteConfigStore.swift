import Combine
import Foundation

public extension RemoteConfig {
    func requiresForceUpdate(currentVersionCode: Int) -> Bool {
        minVersionCode > 0 && currentVersionCode < minVersionCode
    }

    func hasOptionalUpdate(currentVersionCode: Int) -> Bool {
        latestVersionCode > 0 && currentVersionCode < latestVersionCode && !requiresForceUpdate(currentVersionCode: currentVersionCode)
    }

    var isInMaintenance: Bool {
        !maintenanceMessage.isBlank
    }

    func isEnabled(_ flag: String, default defaultValue: Bool = false) -> Bool {
        flags[flag] ?? defaultValue
    }
}

/// 托管治理配置本机缓存：启动阶段只读本机，仅在托管显式开启并调用 `refresh`/`checkUpdate` 时请求 `GET /v1/client/config?platform=ios&version=<build>`。
@MainActor
public final class RemoteConfigStore: ObservableObject {
    public static let fileName = "remote_config.json"
    private static let updateCheckFailed = "检查更新失败，请稍后重试"
    private static let tag = "RemoteConfig"

    @Published public private(set) var config: RemoteConfig

    private let fileURL: URL
    private let session: URLSession
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    public init(
        fileURL: URL? = nil,
        session: URLSession = VocaNet.makeSession(requestTimeout: 10, resourceTimeout: 15)
    ) {
        self.fileURL = fileURL ?? VocaDatabase.applicationSupportDirectory().appendingPathComponent(Self.fileName)
        self.session = session
        self.config = Self.readFromDisk(url: self.fileURL)
    }

    nonisolated public static var currentBuildNumber: Int {
        Int((Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String) ?? "") ?? 1
    }

    nonisolated public static var currentVersionName: String {
        (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "1.0.0"
    }

    @discardableResult
    public func refresh(baseUrl: String, currentVersionCode: Int = RemoteConfigStore.currentBuildNumber) async -> RemoteConfig {
        switch await fetchLatest(baseUrl: baseUrl, currentVersionCode: currentVersionCode) {
        case .ok(let latest):
            return latest
        case .err:
            return config
        }
    }

    public func checkUpdate(
        baseUrl: String,
        currentVersionCode: Int = RemoteConfigStore.currentBuildNumber
    ) async -> UpdateCheckResult {
        switch await fetchLatest(baseUrl: baseUrl, currentVersionCode: currentVersionCode) {
        case .err(let notice):
            return .failed(notice)
        case .ok(let latest):
            if latest.isInMaintenance {
                return .failed(latest.maintenanceMessage)
            }
            if latest.requiresForceUpdate(currentVersionCode: currentVersionCode) {
                return .available(
                    versionCode: latest.latestVersionCode,
                    versionName: latest.latestVersionName,
                    updateUrl: latest.updateUrl,
                    force: true
                )
            }
            if latest.hasOptionalUpdate(currentVersionCode: currentVersionCode) {
                return .available(
                    versionCode: latest.latestVersionCode,
                    versionName: latest.latestVersionName,
                    updateUrl: latest.updateUrl,
                    force: false
                )
            }
            let versionLabel = latest.latestVersionName.isBlank ? Self.currentVersionName : latest.latestVersionName
            return .upToDate(versionLabel)
        }
    }

    private enum FetchOutcome {
        case ok(RemoteConfig)
        case err(String)
    }

    private func fetchLatest(baseUrl: String, currentVersionCode: Int) async -> FetchOutcome {
        var cleanBase = baseUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        while cleanBase.hasSuffix("/") { cleanBase.removeLast() }
        guard !cleanBase.isEmpty else {
            return .err(ProviderFault.hostedUnavailable)
        }
        guard VocaNet.isSafeEndpointUrl(cleanBase),
              let url = URL(string: "\(cleanBase)/v1/client/config?platform=ios&version=\(currentVersionCode)") else {
            return .err(ProviderFault.unsafeEndpoint)
        }
        var req = URLRequest(url: url)
        req.httpMethod = "GET"

        do {
            let (data, http) = try await VocaNet.data(for: req, session: session, hosted: true)
            guard (200...299).contains(http.statusCode) else {
                DiagLog.w(Self.tag, "refresh http failed", fields: ["status": http.statusCode, "version": currentVersionCode])
                return .err(http.statusCode == 429 ? ProviderFault.busy : Self.updateCheckFailed)
            }
            let raw = String(decoding: data, as: UTF8.self)
            guard let parsed = Self.parsePayload(raw) else {
                DiagLog.w(Self.tag, "refresh invalid payload")
                return .err(Self.updateCheckFailed)
            }
            persist(parsed)
            config = parsed
            return .ok(parsed)
        } catch is CancellationError {
            return .err(Self.updateCheckFailed)
        } catch is URLError {
            return .err(ProviderFault.networkFailed)
        } catch {
            DiagLog.w(Self.tag, "refresh failed", error: error)
            return .err(Self.updateCheckFailed)
        }
    }

    private func persist(_ cfg: RemoteConfig) {
        let dir = fileURL.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        if let data = try? encoder.encode(cfg) {
            try? data.write(to: fileURL, options: .atomic)
        }
    }

    private static func readFromDisk(url: URL) -> RemoteConfig {
        guard let data = try? Data(contentsOf: url),
              let parsed = try? JSONDecoder().decode(RemoteConfig.self, from: data) else {
            return RemoteConfig()
        }
        return parsed
    }

    public static func parsePayload(_ raw: String) -> RemoteConfig? {
        guard let root = VocaNet.parseJsonObject(raw) else { return nil }
        let minCode = max(0, root.intField("min_version_code") ?? root.intField("minVersionCode") ?? 0)
        let latestCode = max(0, root.intField("latest_version_code") ?? root.intField("latestVersionCode") ?? 0)
        let latestName = (root.stringField("latest_version_name") ?? root.stringField("latestVersionName") ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let rawUrl = (root.stringField("update_url") ?? root.stringField("updateUrl") ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let updateUrl = (rawUrl.isEmpty || VocaNet.isSafeEndpointUrl(rawUrl)) ? rawUrl : ""
        let maintenance = (root.stringField("maintenance_message") ?? root.stringField("maintenanceMessage") ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let banner = (root.stringField("notice_banner") ?? root.stringField("noticeBanner") ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        var flags: [String: Bool] = [:]
        if let flagsObj = root.objField("flags") {
            for (k, v) in flagsObj {
                let cleanKey = k.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !cleanKey.isEmpty else { continue }
                if let num = v as? NSNumber, CFGetTypeID(num) == CFBooleanGetTypeID() {
                    flags[cleanKey] = num.boolValue
                }
            }
        }
        return RemoteConfig(
            minVersionCode: minCode,
            latestVersionCode: latestCode,
            latestVersionName: latestName,
            updateUrl: updateUrl,
            maintenanceMessage: maintenance,
            noticeBanner: banner,
            flags: flags
        )
    }
}
