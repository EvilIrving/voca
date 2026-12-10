import Foundation
import os

public enum DiagLevel: String, Sendable {
    case debug = "D"
    case info = "I"
    case warn = "W"
    case error = "E"
}

/// 本机滚动诊断日志：256 KB 滚动切分（diag.log + diag.prev.log），单行 400 字上限，
/// 写入前统一过滤 API Key、Bearer 令牌与邮箱地址，不阻塞主线程。
public final class DiagLog: @unchecked Sendable {
    public static let shared = DiagLog()

    public static let defaultMaxBytes: Int = 256 * 1024
    public static let defaultReadRecentBytes: Int = 64 * 1024
    public static let logFileName = "diag.log"
    public static let prevLogFileName = "diag.prev.log"
    public static let maxLineChars = 400

    private static let jsonSecretRegex = try! NSRegularExpression(
        pattern: #"([\\]?"(?:x[-_]?api[-_]?key|api[-_]?key|api[-_]?secret|secret(?:[-_]?key|[-_]?id)?|(?:access[-_]?|refresh[-_]?|id[-_]?)?token|password|authorization)[\\]?"\s*:\s*[\\]?")(?:(Bearer\s+)[^"\\]*|[^"\\]*)([\\]?")"#,
        options: [.caseInsensitive]
    )

    private static let headerOrParamSecretRegex = try! NSRegularExpression(
        pattern: #"(?<![A-Za-z0-9_-])((?:x[-_]?api[-_]?key|api[-_]?key|api[-_]?secret|secret(?:[-_]?key|[-_]?id)?|(?:access[-_]?|refresh[-_]?|id[-_]?)?token|password|authorization)\s*[:=]\s*)(?:("(Bearer\s+)?[^"]*")|('(Bearer\s+)?[^']*')|(Bearer\s+)[^\s&;,#\]\}\)"']+|Basic\s+[^\s&;,#\]\}\)"']+|[^\s&;,#\]\}\)"']+)"#,
        options: [.caseInsensitive]
    )

    private static let bearerRegex = try! NSRegularExpression(
        pattern: #"\bBearer\s+[A-Za-z0-9._~+/=-]+"#,
        options: [.caseInsensitive]
    )

    private static let apiKeyPrefixRegex = try! NSRegularExpression(
        pattern: #"(?<![A-Za-z0-9_-])(?:sk-|AIza|AKID)[A-Za-z0-9_-]{6,}"#
    )

    private static let emailRegex = try! NSRegularExpression(
        pattern: #"(?<![A-Za-z0-9._%+-])([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*(@[A-Za-z0-9.-]+\.[A-Za-z]{2,})"#
    )

    private static let sensitiveKeyRegex = try! NSRegularExpression(
        pattern: #"^(?:x[-_]?api[-_]?key|api[-_]?key|api[-_]?secret|secret(?:[-_]?key|[-_]?id)?|(?:access[-_]?|refresh[-_]?|id[-_]?)?token|password|authorization)$"#,
        options: [.caseInsensitive]
    )

    private let queue = DispatchQueue(label: "cain.com.voca.diaglog", qos: .utility)
    private let stateLock = NSLock()
    private var logDirectory: URL
    private var maxBytesLimit: Int = DiagLog.defaultMaxBytes

    private init(directory: URL = VocaDatabase.applicationSupportDirectory()) {
        self.logDirectory = directory
    }

    public func configure(directory: URL, maxBytes: Int = defaultMaxBytes) {
        stateLock.lock()
        logDirectory = directory
        maxBytesLimit = max(256, maxBytes)
        stateLock.unlock()
    }

    public static func log(_ tag: String, _ message: String) {
        shared.i(tag, message)
    }

    public static func d(_ tag: String, _ message: String, fields: [String: Any?] = [:], error: Error? = nil) {
        shared.d(tag, message, fields: fields, error: error)
    }

    public static func i(_ tag: String, _ message: String, fields: [String: Any?] = [:], error: Error? = nil) {
        shared.i(tag, message, fields: fields, error: error)
    }

    public static func w(_ tag: String, _ message: String, fields: [String: Any?] = [:], error: Error? = nil) {
        shared.w(tag, message, fields: fields, error: error)
    }

    public static func e(_ tag: String, _ message: String, fields: [String: Any?] = [:], error: Error? = nil) {
        shared.e(tag, message, fields: fields, error: error)
    }

    public func d(_ tag: String, _ message: String, fields: [String: Any?] = [:], error: Error? = nil) {
        record(level: .debug, tag: tag, message: message, fields: fields, error: error)
    }

    public func i(_ tag: String, _ message: String, fields: [String: Any?] = [:], error: Error? = nil) {
        record(level: .info, tag: tag, message: message, fields: fields, error: error)
    }

    public func w(_ tag: String, _ message: String, fields: [String: Any?] = [:], error: Error? = nil) {
        record(level: .warn, tag: tag, message: message, fields: fields, error: error)
    }

    public func e(_ tag: String, _ message: String, fields: [String: Any?] = [:], error: Error? = nil) {
        record(level: .error, tag: tag, message: message, fields: fields, error: error)
    }

    public static func sanitizeSecrets(_ raw: String) -> String {
        redact(raw, maxChars: maxLineChars)
    }

    public static func isSensitiveKey(_ key: String) -> Bool {
        let trimmed = key.trimmingCharacters(in: .whitespacesAndNewlines)
        let ns = trimmed as NSString
        return sensitiveKeyRegex.firstMatch(in: trimmed, range: NSRange(location: 0, length: ns.length)) != nil
    }

    public static func sanitizeFieldValue(key: String, rawValue: String) -> String {
        if isSensitiveKey(key) {
            let flat = flattenWhitespace(rawValue).trimmingCharacters(in: .whitespacesAndNewlines)
            return flat.lowercased().hasPrefix("bearer ") ? "Bearer ***" : "***"
        }
        return sanitizeSecrets(rawValue)
    }

    public func readRecent(maxBytes: Int = defaultReadRecentBytes) -> String {
        guard maxBytes > 0 else { return "" }
        return queue.sync {
            let dir = currentDir()
            let logFile = dir.appendingPathComponent(Self.logFileName)
            let prevFile = dir.appendingPathComponent(Self.prevLogFileName)
            let logData = (try? Data(contentsOf: logFile)) ?? Data()
            if logData.count >= maxBytes {
                return Self.readTail(data: logData, maxBytes: maxBytes, dropIfOnlyPartial: false)
            }
            let logPart = Self.readTail(data: logData, maxBytes: maxBytes, dropIfOnlyPartial: false)
            let remaining = maxBytes - logPart.utf8.count
            guard remaining > 0, let prevData = try? Data(contentsOf: prevFile), !prevData.isEmpty else {
                return logPart
            }
            let prevPart = Self.readTail(data: prevData, maxBytes: remaining, dropIfOnlyPartial: true)
            return prevPart + logPart
        }
    }

    public func exportSnapshot(targetDir: URL? = nil) -> URL? {
        let destDir = targetDir ?? FileManager.default.temporaryDirectory
        try? FileManager.default.createDirectory(at: destDir, withIntermediateDirectories: true)
        let content = readRecent(maxBytes: Self.defaultMaxBytes * 2)
        let stamp = Self.formatExportTimestamp(Date())
        var target = destDir.appendingPathComponent("voca-diag-\(stamp).log")
        var suffix = 1
        while FileManager.default.fileExists(atPath: target.path) {
            target = destDir.appendingPathComponent("voca-diag-\(stamp)-\(suffix).log")
            suffix += 1
        }
        let version = (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) ?? "1.0.0"
        let build = (Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String) ?? "1"
        var header = "# Voca Diagnostic Snapshot\n"
        header += "# version=\(version) (\(build))\n"
        header += "# exportedAt=\(Self.formatTimestamp(Date()))\n\n"
        let full = header + content
        do {
            try full.write(to: target, atomically: true, encoding: .utf8)
            return target
        } catch {
            return nil
        }
    }

    public func flushBestEffort() {
        queue.sync {}
    }

    // MARK: - Internal pipeline

    private func record(
        level: DiagLevel,
        tag: String,
        message: String,
        fields: [String: Any?],
        error: Error?
    ) {
        let rawTag = Self.redact(tag, maxChars: 64).trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanTag = rawTag.isEmpty ? "Voca" : rawTag
        let line = Self.formatLine(level: level, tag: cleanTag, message: message, fields: fields, error: error)

        emitToOSLog(level: level, tag: cleanTag, line: line)

        let (dir, limit) = currentConfig()
        queue.async {
            Self.writeLine(dir: dir, limit: limit, line: line)
        }
    }

    private func emitToOSLog(level: DiagLevel, tag: String, line: String) {
        #if !DEBUG
        if level == .debug { return }
        #endif
        let logger = Logger(subsystem: "cain.com.voca", category: tag)
        switch level {
        case .debug: logger.debug("\(line, privacy: .public)")
        case .info: logger.info("\(line, privacy: .public)")
        case .warn: logger.warning("\(line, privacy: .public)")
        case .error: logger.error("\(line, privacy: .public)")
        }
    }

    private func currentDir() -> URL {
        stateLock.lock()
        defer { stateLock.unlock() }
        return logDirectory
    }

    private func currentConfig() -> (URL, Int) {
        stateLock.lock()
        defer { stateLock.unlock() }
        return (logDirectory, maxBytesLimit)
    }

    private static func writeLine(dir: URL, limit: Int, line: String) {
        let fm = FileManager.default
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        let logFile = dir.appendingPathComponent(logFileName)
        let prevFile = dir.appendingPathComponent(prevLogFileName)
        let payload = Data((line + "\n").utf8)

        let currentSize = (try? fm.attributesOfItem(atPath: logFile.path)[.size] as? NSNumber)?.intValue ?? 0
        if currentSize > 0 && (currentSize >= limit || currentSize + payload.count > limit) {
            try? fm.removeItem(at: prevFile)
            if fm.fileExists(atPath: logFile.path) {
                try? fm.moveItem(at: logFile, to: prevFile)
            }
        }

        if fm.fileExists(atPath: logFile.path) {
            if let handle = try? FileHandle(forWritingTo: logFile) {
                defer { try? handle.close() }
                _ = try? handle.seekToEnd()
                try? handle.write(contentsOf: payload)
            }
        } else {
            try? payload.write(to: logFile, options: .atomic)
        }
    }

    private static func formatLine(
        level: DiagLevel,
        tag: String,
        message: String,
        fields: [String: Any?],
        error: Error?
    ) -> String {
        let stamp = formatTimestamp(Date())
        var parts: [String] = []
        let cleanMsg = applyRedactions(flattenWhitespace(message)).trimmingCharacters(in: .whitespacesAndNewlines)
        if !cleanMsg.isEmpty { parts.append(cleanMsg) }

        if !fields.isEmpty {
            let sortedKeys = fields.keys.sorted()
            for rawKey in sortedKeys {
                guard let rawVal = fields[rawKey], let unwrapped = rawVal else { continue }
                let key = flattenWhitespace(rawKey).trimmingCharacters(in: .whitespacesAndNewlines)
                let text = String(describing: unwrapped)
                if key.isEmpty || text.isBlank { continue }
                let sanitized = sanitizeFieldValue(key: key, rawValue: text).trimmingCharacters(in: .whitespacesAndNewlines)
                if !sanitized.isEmpty {
                    parts.append("\(key)=\(sanitized)")
                }
            }
        }

        if let error {
            let typeName = String(describing: type(of: error))
            let errMsg = applyRedactions(flattenWhitespace(error.localizedDescription))
                .trimmingCharacters(in: .whitespacesAndNewlines)
            parts.append(errMsg.isEmpty ? "err=\(typeName)" : "err=\(typeName):\(errMsg)")
        }

        let body = parts.joined(separator: " ")
        let assembled = body.isEmpty
            ? "\(stamp) \(level.rawValue) [\(tag)]"
            : "\(stamp) \(level.rawValue) [\(tag)] \(body)"
        return truncate(applyRedactions(flattenWhitespace(assembled)), maxChars: maxLineChars)
    }

    private static func redact(_ raw: String, maxChars: Int) -> String {
        truncate(applyRedactions(flattenWhitespace(raw)), maxChars: maxChars)
    }

    private static func applyRedactions(_ input: String) -> String {
        guard !input.isEmpty else { return input }
        var text = replaceRegex(jsonSecretRegex, in: input) { ns, match in
            let prefix = ns.substring(with: match.range(at: 1))
            let bearerRange = match.range(at: 2)
            let hasBearer = bearerRange.location != NSNotFound && bearerRange.length > 0
            let suffix = ns.substring(with: match.range(at: 3))
            return "\(prefix)\(hasBearer ? "Bearer ***" : "***")\(suffix)"
        }
        text = replaceRegex(headerOrParamSecretRegex, in: text) { ns, match in
            let prefix = ns.substring(with: match.range(at: 1))
            let hasDbl = match.range(at: 2).location != NSNotFound && match.range(at: 2).length > 0
            let hasDblBearer = match.range(at: 3).location != NSNotFound && match.range(at: 3).length > 0
            let hasSgl = match.range(at: 4).location != NSNotFound && match.range(at: 4).length > 0
            let hasSglBearer = match.range(at: 5).location != NSNotFound && match.range(at: 5).length > 0
            let hasBareBearer = match.range(at: 6).location != NSNotFound && match.range(at: 6).length > 0
            let masked: String
            if hasDbl {
                masked = hasDblBearer ? "\"Bearer ***\"" : "\"***\""
            } else if hasSgl {
                masked = hasSglBearer ? "'Bearer ***'" : "'***'"
            } else if hasBareBearer {
                masked = "Bearer ***"
            } else {
                masked = "***"
            }
            return "\(prefix)\(masked)"
        }
        text = replaceRegex(bearerRegex, in: text) { _, _ in "Bearer ***" }
        text = replaceRegex(apiKeyPrefixRegex, in: text) { _, _ in "***" }
        text = replaceRegex(emailRegex, in: text) { ns, match in
            let first = ns.substring(with: match.range(at: 1))
            let domain = ns.substring(with: match.range(at: 2))
            return "\(first)***\(domain)"
        }
        return text
    }

    private static func replaceRegex(
        _ regex: NSRegularExpression,
        in input: String,
        transform: (NSString, NSTextCheckingResult) -> String
    ) -> String {
        let ns = input as NSString
        let matches = regex.matches(in: input, range: NSRange(location: 0, length: ns.length))
        guard !matches.isEmpty else { return input }
        var out = ""
        var cursor = 0
        for match in matches {
            if match.range.location > cursor {
                out += ns.substring(with: NSRange(location: cursor, length: match.range.location - cursor))
            }
            out += transform(ns, match)
            cursor = match.range.location + match.range.length
        }
        if cursor < ns.length {
            out += ns.substring(from: cursor)
        }
        return out
    }

    private static func flattenWhitespace(_ value: String) -> String {
        guard value.contains("\n") || value.contains("\r") else { return value }
        return value
            .replacingOccurrences(of: "\r\n", with: " ")
            .replacingOccurrences(of: "\r", with: " ")
            .replacingOccurrences(of: "\n", with: " ")
    }

    private static func truncate(_ value: String, maxChars: Int) -> String {
        guard maxChars > 0, value.count > maxChars else { return value }
        if maxChars == 1 { return "…" }
        return String(value.prefix(maxChars - 1)) + "…"
    }

    private static func readTail(data: Data, maxBytes: Int, dropIfOnlyPartial: Bool) -> String {
        guard maxBytes > 0, !data.isEmpty else { return "" }
        let slice: Data
        let truncated: Bool
        if data.count > maxBytes {
            slice = data.suffix(maxBytes)
            truncated = true
        } else {
            slice = data
            truncated = false
        }
        let bytes = Array(slice)
        var start = 0
        if truncated {
            if let nl = bytes.firstIndex(of: 0x0A) {
                if nl < bytes.count - 1 {
                    start = nl + 1
                } else if dropIfOnlyPartial {
                    return ""
                } else {
                    start = skipUtf8Continuation(bytes, from: 0)
                }
            } else {
                if dropIfOnlyPartial { return "" }
                start = skipUtf8Continuation(bytes, from: 0)
            }
        }
        return String(decoding: bytes[start...], as: UTF8.self)
    }

    private static func skipUtf8Continuation(_ bytes: [UInt8], from: Int) -> Int {
        var idx = from
        while idx < bytes.count && (bytes[idx] & 0xC0) == 0x80 {
            idx += 1
        }
        return idx
    }

    private static func formatTimestamp(_ date: Date) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd HH:mm:ss.SSS"
        return f.string(from: date)
    }

    private static func formatExportTimestamp(_ date: Date) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyyMMdd-HHmmss-SSS"
        return f.string(from: date)
    }
}
