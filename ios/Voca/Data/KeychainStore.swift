import Foundation
import Security

public protocol SecretStorage: Sendable {
    func get(_ key: String) -> String
    func set(_ key: String, value: String)
    func remove(_ key: String)
    func clearAll()
}

/// iOS Keychain 密钥存储：所有第三方 API Key 与托管 sessionToken 仅留在本机硬件加密区域，不同步 iCloud。
public final class KeychainStore: SecretStorage, @unchecked Sendable {
    public static let defaultService = "cain.com.voca.secrets"

    private let service: String
    private let lock = NSLock()

    public init(service: String = defaultService) {
        self.service = service
    }

    public func get(_ key: String) -> String {
        lock.lock()
        defer { lock.unlock() }

        let query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: key,
            kSecReturnData: true,
            kSecMatchLimit: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        guard status == errSecSuccess, let data = item as? Data else {
            return ""
        }
        return String(data: data, encoding: .utf8) ?? ""
    }

    public func set(_ key: String, value: String) {
        if value.isEmpty {
            remove(key)
            return
        }
        guard let data = value.data(using: .utf8) else { return }

        lock.lock()
        defer { lock.unlock() }

        let baseQuery: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: key,
        ]
        let attributes: [CFString: Any] = [
            kSecValueData: data,
            kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]

        let updateStatus = SecItemUpdate(baseQuery as CFDictionary, attributes as CFDictionary)
        if updateStatus != errSecSuccess {
            if updateStatus != errSecItemNotFound {
                _ = SecItemDelete(baseQuery as CFDictionary)
            }
            var addQuery = baseQuery
            addQuery[kSecValueData] = data
            addQuery[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            _ = SecItemAdd(addQuery as CFDictionary, nil)
        }
    }

    public func remove(_ key: String) {
        lock.lock()
        defer { lock.unlock() }

        let query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: key,
        ]
        _ = SecItemDelete(query as CFDictionary)
    }

    public func clearAll() {
        lock.lock()
        defer { lock.unlock() }

        let query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
        ]
        _ = SecItemDelete(query as CFDictionary)
    }
}

/// 内存密钥替身：供单测脱离 Keychain 权限验证 SettingsStore 读写行为。
public final class InMemorySecretStore: SecretStorage, @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: String] = [:]

    public init() {}

    public func get(_ key: String) -> String {
        lock.lock()
        defer { lock.unlock() }
        return values[key] ?? ""
    }

    public func set(_ key: String, value: String) {
        lock.lock()
        defer { lock.unlock() }
        if value.isEmpty {
            values.removeValue(forKey: key)
        } else {
            values[key] = value
        }
    }

    public func remove(_ key: String) {
        lock.lock()
        defer { lock.unlock() }
        values.removeValue(forKey: key)
    }

    public func clearAll() {
        lock.lock()
        defer { lock.unlock() }
        values.removeAll()
    }
}
