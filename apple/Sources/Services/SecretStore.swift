import Foundation
import Security

/// Names of the secrets the app keeps.
enum SecretKey: String, CaseIterable {
    case huggingFace = "huggingface_token"
    case hayula = "hayula_token"
    case providerBearer = "provider_bearer_token"
}

/// Small wrapper over the Keychain (generic passwords), shared by iOS, iPadOS and macOS.
/// Items are readable only after first unlock and never sync to other devices.
struct KeychainSecretStore {
    var service: String = "com.localaistudio.apple"

    func get(_ key: SecretKey) -> String {
        var query = baseQuery(key)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &out) == errSecSuccess,
              let data = out as? Data,
              let value = String(data: data, encoding: .utf8) else { return "" }
        return value
    }

    /// Stores `value`; a blank value removes the item. Returns false if the Keychain refused it.
    @discardableResult
    func set(_ key: SecretKey, _ value: String) -> Bool {
        let clean = value.trimmingCharacters(in: .whitespacesAndNewlines)
        if clean.isEmpty {
            let status = SecItemDelete(baseQuery(key) as CFDictionary)
            return status == errSecSuccess || status == errSecItemNotFound
        }
        let data = Data(clean.utf8)
        let attrs: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        let update = SecItemUpdate(baseQuery(key) as CFDictionary, attrs as CFDictionary)
        if update == errSecSuccess { return true }
        guard update == errSecItemNotFound else { return false }
        var add = baseQuery(key)
        add.merge(attrs) { _, new in new }
        return SecItemAdd(add as CFDictionary, nil) == errSecSuccess
    }

    private func baseQuery(_ key: SecretKey) -> [String: Any] {
        [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: key.rawValue,
        ]
    }
}

/// Non-secret agent connection settings, remembered between launches.
struct AgentSettings: Codable, Equatable {
    var utaDaemonUrl: String = "http://127.0.0.1:8765"
    var hayulaUrl: String = "http://127.0.0.1:5050"
    var providerPort: Int = 8080
    var providerAllowLan: Bool = false

    private static let defaultsKey = "agentSettings.v1"

    static func load(from defaults: UserDefaults = .standard) -> AgentSettings {
        guard let data = defaults.data(forKey: defaultsKey),
              let decoded = try? JSONDecoder().decode(AgentSettings.self, from: data) else { return AgentSettings() }
        return decoded
    }

    func save(to defaults: UserDefaults = .standard) {
        if let data = try? JSONEncoder().encode(self) { defaults.set(data, forKey: Self.defaultsKey) }
    }
}
