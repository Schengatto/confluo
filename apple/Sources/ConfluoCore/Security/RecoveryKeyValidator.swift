import Foundation
import Security

/// Validates Matrix Secret Storage (SSSS) Recovery Keys and stores them securely in the Apple Keychain.
public enum RecoveryKeyValidator {
    private static let base58Alphabet = Set("123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz")

    /// Strips whitespace and validates that the key matches Matrix Base58 SSSS Recovery Key format (`Es...`).
    public static func normalizeAndValidate(_ rawInput: String) -> String? {
        let stripped = rawInput.filter { !$0.isWhitespace }
        guard stripped.count >= 48, stripped.count <= 60 else { return nil }
        guard stripped.hasPrefix("Es") else { return nil }
        guard stripped.allSatisfy({ base58Alphabet.contains($0) }) else { return nil }
        return stripped
    }

    /// Formats a normalized recovery key into 4-character groups for display.
    public static func formatGrouped(_ normalized: String) -> String {
        stride(from: 0, to: normalized.count, by: 4).map { idx in
            let start = normalized.index(normalized.startIndex, offsetBy: idx)
            let end = normalized.index(start, offsetBy: min(4, normalized.count - idx))
            return String(normalized[start..<end])
        }.joined(separator: " ")
    }
}

/// Keychain-backed storage for the user's Matrix E2EE Recovery Key.
public final class KeychainRecoveryKeyStore: @unchecked Sendable {
    private let service: String
    private let account: String

    public init(
        service: String = "it.farnararo.confluo.recovery",
        account: String = "matrix-recovery-key"
    ) {
        self.service = service
        self.account = account
    }

    public func save(_ normalizedKey: String) throws {
        guard let data = normalizedKey.data(using: .utf8) else {
            throw KeychainError.encodingFailed
        }
        let baseQuery: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        SecItemDelete(baseQuery as CFDictionary)

        var addQuery = baseQuery
        addQuery[kSecValueData as String] = data
        addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly

        let status = SecItemAdd(addQuery as CFDictionary, nil)
        guard status == errSecSuccess else {
            throw KeychainError.unexpectedStatus(status)
        }
    }

    public func load() throws -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess else {
            throw KeychainError.unexpectedStatus(status)
        }
        guard let data = item as? Data, let value = String(data: data, encoding: .utf8) else {
            throw KeychainError.decodingFailed
        }
        return value
    }

    public func clear() throws {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw KeychainError.unexpectedStatus(status)
        }
    }
}
