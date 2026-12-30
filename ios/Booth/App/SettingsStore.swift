import Foundation
import Security

enum SettingsStore {
    private struct Secrets: Codable {
        let apiKey, appKey, accessKey, enZhTerms: String
    }

    private static var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: Bundle.main.bundleIdentifier ?? "com.sakinijino.booth.ios",
         kSecAttrAccount as String: "volcengine"]
    }

    private static var file: URL {
        URL.applicationSupportDirectory.appending(path: "Preferences.json")
    }

    static func load() throws -> BoothConfig {
        let decoder = JSONDecoder()
        var config = BoothConfig()
        if FileManager.default.fileExists(atPath: file.path) {
            config = try decoder.decode(BoothConfig.self, from: Data(contentsOf: file)).preferences
        }
        var item: CFTypeRef?
        var lookup = query
        lookup[kSecReturnData as String] = true
        let status = SecItemCopyMatching(lookup as CFDictionary, &item)
        if status == errSecItemNotFound { return config }
        guard status == errSecSuccess, let data = item as? Data else {
            throw ASTError("无法读取钥匙串，请解锁设备后重试。")
        }
        let secrets = try decoder.decode(Secrets.self, from: data)
        config.apiKey = secrets.apiKey
        config.appKey = secrets.appKey
        config.accessKey = secrets.accessKey
        config.enZhTerms = secrets.enZhTerms
        return config
    }

    static func savePreferences(_ config: BoothConfig) throws {
        try FileManager.default.createDirectory(at: .applicationSupportDirectory, withIntermediateDirectories: true)
        try JSONEncoder().encode(config.preferences).write(to: file, options: [.atomic, .completeFileProtection])
    }

    static func deleteCredentials() throws {
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw ASTError("无法删除凭据和术语，请解锁设备后重试。")
        }
    }

    static func save(_ config: BoothConfig) throws {
        let secrets = Secrets(apiKey: config.apiKey, appKey: config.appKey, accessKey: config.accessKey,
                              enZhTerms: config.enZhTerms)
        let values: [String: Any] = [
            kSecValueData as String: try JSONEncoder().encode(secrets),
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        ]
        var status = SecItemUpdate(query as CFDictionary, values as CFDictionary)
        if status == errSecItemNotFound {
            status = SecItemAdd(query.merging(values) { _, new in new } as CFDictionary, nil)
        }
        guard status == errSecSuccess else { throw ASTError("无法保存凭据，请检查设备的钥匙串。") }
        try savePreferences(config)
    }
}
