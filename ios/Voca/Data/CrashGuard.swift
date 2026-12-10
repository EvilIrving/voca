import Foundation

/// 进程级未捕获异常留痕：幂等挂接 `NSSetUncaughtExceptionHandler`，
/// 同步将脱敏后的异常信息与调用栈落盘到本地文件后再交回前序处理器。
public enum CrashGuard {
    public static let lastCrashFileName = "last_crash.txt"
    private static let maxStackLines = 80
    private static let maxReportChars = 16 * 1024

    private static let lock = NSLock()
    private static var installed = false
    private static var storageDir: URL = VocaDatabase.applicationSupportDirectory()
    private static var previousHandler: (@convention(c) (NSException) -> Void)?

    public static func install(directory: URL = VocaDatabase.applicationSupportDirectory()) {
        lock.lock()
        storageDir = directory
        if installed {
            lock.unlock()
            return
        }
        installed = true
        previousHandler = NSGetUncaughtExceptionHandler()
        lock.unlock()

        NSSetUncaughtExceptionHandler { exception in
            CrashGuard.handleUncaughtException(exception)
        }
    }

    public static func readPendingCrash(directory: URL? = nil) -> String? {
        let dir = directory ?? currentDirectory()
        let file = dir.appendingPathComponent(lastCrashFileName)
        guard let text = try? String(contentsOf: file, encoding: .utf8), !text.isBlank else {
            return nil
        }
        return text
    }

    public static func clearPendingCrash(directory: URL? = nil) {
        let dir = directory ?? currentDirectory()
        let file = dir.appendingPathComponent(lastCrashFileName)
        try? FileManager.default.removeItem(at: file)
    }

    public static func formatCrashReport(
        name: String,
        reason: String?,
        callStack: [String],
        timestamp: Date = Date()
    ) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd HH:mm:ss.SSS"

        let version = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "1.0.0"
        let build = (Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String) ?? "1"
        let safeName = DiagLog.sanitizeSecrets(name)
        let safeReason = reason.map(DiagLog.sanitizeSecrets) ?? ""

        let truncatedStack = callStack.prefix(maxStackLines).map { DiagLog.sanitizeSecrets($0) }
        var report = "time=\(formatter.string(from: timestamp))\n"
        report += "version=\(version) (\(build))\n"
        report += "exception=\(safeName)\n"
        if !safeReason.isEmpty {
            report += "reason=\(safeReason)\n"
        }
        report += truncatedStack.joined(separator: "\n")
        if callStack.count > maxStackLines {
            report += "\n... truncated"
        }
        report += "\n"

        if report.count > maxReportChars {
            return String(report.prefix(maxReportChars - 1)) + "…"
        }
        return report
    }

    private static func handleUncaughtException(_ exception: NSException) {
        let dir = currentDirectory()
        let report = formatCrashReport(
            name: exception.name.rawValue,
            reason: exception.reason,
            callStack: exception.callStackSymbols
        )
        writeCrashSync(directory: dir, report: report)
        DiagLog.e(
            "CrashGuard",
            "uncaught",
            fields: [
                "exception": exception.name.rawValue,
                "reason": exception.reason,
            ]
        )
        DiagLog.shared.flushBestEffort()

        lock.lock()
        let prev = previousHandler
        lock.unlock()
        prev?(exception)
    }

    private static func writeCrashSync(directory: URL, report: String) {
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appendingPathComponent(lastCrashFileName)
        try? report.write(to: file, atomically: true, encoding: .utf8)
    }

    private static func currentDirectory() -> URL {
        lock.lock()
        defer { lock.unlock() }
        return storageDir
    }
}
