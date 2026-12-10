import Foundation
import Security

/// Persisted Matrix session credentials stored securely in the Apple Keychain.
public struct SessionCredentials: Codable, Equatable, Sendable {
    public let homeserverURL: String
    public let userId: String
    public let accessToken: String
    public let deviceId: String

    public init(homeserverURL: String, userId: String, accessToken: String, deviceId: String) {
        self.homeserverURL = homeserverURL
        self.userId = userId
        self.accessToken = accessToken
        self.deviceId = deviceId
    }

    /// Extracts the homeserver domain from `userId` (e.g. `@alice:example.org` -> `example.org`).
    public var homeserverDomain: String {
        if let colonIndex = userId.firstIndex(of: ":") {
            return String(userId[userId.index(after: colonIndex)...])
        }
        return URL(string: homeserverURL)?.host ?? ""
    }
}

public protocol CredentialStoreProtocol: Sendable {
    func save(_ credentials: SessionCredentials) throws
    func load() throws -> SessionCredentials?
    func clear() throws
}

public enum KeychainError: Error, LocalizedError, Equatable {
    case encodingFailed
    case decodingFailed
    case unexpectedStatus(OSStatus)

    public var errorDescription: String? {
        switch self {
        case .encodingFailed:
            return "Impossibile codificare le credenziali della sessione."
        case .decodingFailed:
            return "Impossibile decodificare le credenziali salvate."
        case .unexpectedStatus(let status):
            return "Errore Keychain (codice \(status))."
        }
    }
}

/// Native Keychain wrapper storing `SessionCredentials` as a generic password item.
public final class KeychainStore: CredentialStoreProtocol, @unchecked Sendable {
    private let service: String
    private let account: String

    public init(
        service: String = "it.farnararo.confluo.session",
        account: String = "matrix-primary-session"
    ) {
        self.service = service
        self.account = account
    }

    public func save(_ credentials: SessionCredentials) throws {
        guard let data = try? JSONEncoder().encode(credentials) else {
            throw KeychainError.encodingFailed
        }

        let baseQuery: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
        ]

        // Remove any previous item before adding the updated credentials.
        SecItemDelete(baseQuery as CFDictionary)

        var addQuery = baseQuery
        addQuery[kSecValueData as String] = data
        addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly

        let status = SecItemAdd(addQuery as CFDictionary, nil)
        guard status == errSecSuccess else {
            throw KeychainError.unexpectedStatus(status)
        }
    }

    public func load() throws -> SessionCredentials? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]

        var item: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &item)

        if status == errSecItemNotFound {
            return nil
        }
        guard status == errSecSuccess else {
            throw KeychainError.unexpectedStatus(status)
        }
        guard let data = item as? Data,
              let credentials = try? JSONDecoder().decode(SessionCredentials.self, from: data) else {
            throw KeychainError.decodingFailed
        }
        return credentials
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

/// In-memory credential store useful for unit tests and SwiftUI previews.
public final class InMemoryCredentialStore: CredentialStoreProtocol, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: SessionCredentials?

    public init(initial: SessionCredentials? = nil) {
        self.stored = initial
    }

    public func save(_ credentials: SessionCredentials) throws {
        lock.lock()
        defer { lock.unlock() }
        stored = credentials
    }

    public func load() throws -> SessionCredentials? {
        lock.lock()
        defer { lock.unlock() }
        return stored
    }

    public func clear() throws {
        lock.lock()
        defer { lock.unlock() }
        stored = nil
    }
}
