import Foundation

public struct PairingPayload: Equatable, Sendable {
    public let homeserver: String
    public let username: String
    public let loginToken: String?
    public let pushUrl: String?
    public let recoveryKey: String?
    public let expiresAt: Int64?

    public init(
        homeserver: String,
        username: String,
        loginToken: String? = nil,
        pushUrl: String? = nil,
        recoveryKey: String? = nil,
        expiresAt: Int64? = nil
    ) {
        self.homeserver = homeserver
        self.username = username
        self.loginToken = loginToken
        self.pushUrl = pushUrl
        self.recoveryKey = recoveryKey
        self.expiresAt = expiresAt
    }
}

public enum PairingError: LocalizedError, Equatable, Sendable {
    case invalidScheme
    case unsupportedVersion(String)
    case missingFields
    case insecureHomeserver
    case invalidExpiry
    case expired

    public var errorDescription: String? {
        switch self {
        case .invalidScheme:
            return "URI di pairing non valido (atteso confluo://pair?...)."
        case .unsupportedVersion(let v):
            return "Versione pairing non supportata: \(v)."
        case .missingFields:
            return "URI di pairing incompleto: mancano homeserver o username."
        case .insecureHomeserver:
            return "Homeserver non sicuro nel pairing URI (richiesto https://)."
        case .invalidExpiry:
            return "Timestamp di scadenza non valido."
        case .expired:
            return "Link di pairing scaduto: generane uno nuovo dal client desktop."
        }
    }
}

public enum PairingUri {
    public static let defaultTTLSeconds: Int64 = 300

    public static func build(
        homeserver: String,
        username: String,
        loginToken: String? = nil,
        pushUrl: String? = nil,
        recoveryKey: String? = nil,
        ttlSeconds: Int64 = defaultTTLSeconds,
        nowEpochSec: Int64 = Int64(Date().timeIntervalSince1970)
    ) throws -> String {
        let hs = homeserver.trimmingCharacters(in: .whitespacesAndNewlines).trimmingSuffix("/")
        let user = username.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !hs.isEmpty, !user.isEmpty else {
            throw PairingError.missingFields
        }
        guard isAllowedHomeserver(hs) else {
            throw PairingError.insecureHomeserver
        }

        var items: [URLQueryItem] = [
            URLQueryItem(name: "v", value: "1"),
            URLQueryItem(name: "hs", value: hs),
            URLQueryItem(name: "u", value: user),
        ]
        if let t = loginToken?.trimmingCharacters(in: .whitespacesAndNewlines), !t.isEmpty {
            items.append(URLQueryItem(name: "t", value: t))
        }
        if let p = pushUrl?.trimmingCharacters(in: .whitespacesAndNewlines).trimmingSuffix("/"), !p.isEmpty {
            items.append(URLQueryItem(name: "p", value: p))
        }
        if let rk = recoveryKey?.trimmingCharacters(in: .whitespacesAndNewlines), !rk.isEmpty {
            items.append(URLQueryItem(name: "rk", value: rk))
        }
        if ttlSeconds > 0 {
            items.append(URLQueryItem(name: "exp", value: String(nowEpochSec + ttlSeconds)))
        }

        var comps = URLComponents()
        comps.scheme = "confluo"
        comps.host = "pair"
        comps.queryItems = items
        guard let urlString = comps.string else {
            throw PairingError.invalidScheme
        }
        return urlString
    }

    public static func parse(
        _ raw: String,
        nowEpochSec: Int64 = Int64(Date().timeIntervalSince1970)
    ) throws -> PairingPayload {
        guard let comps = URLComponents(string: raw.trimmingCharacters(in: .whitespacesAndNewlines)),
              comps.scheme == "confluo",
              comps.host == "pair"
        else {
            throw PairingError.invalidScheme
        }

        var dict: [String: String] = [:]
        for item in comps.queryItems ?? [] {
            if let value = item.value {
                dict[item.name] = value
            }
        }

        let version = dict["v"] ?? "1"
        guard version == "1" else {
            throw PairingError.unsupportedVersion(version)
        }
        let hs = (dict["hs"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines).trimmingSuffix("/")
        let user = (dict["u"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !hs.isEmpty, !user.isEmpty else {
            throw PairingError.missingFields
        }
        guard isAllowedHomeserver(hs) else {
            throw PairingError.insecureHomeserver
        }

        var expValue: Int64?
        if let rawExp = dict["exp"], !rawExp.isEmpty {
            guard let parsed = Int64(rawExp) else {
                throw PairingError.invalidExpiry
            }
            if nowEpochSec > parsed {
                throw PairingError.expired
            }
            expValue = parsed
        }

        return PairingPayload(
            homeserver: hs,
            username: user,
            loginToken: dict["t"]?.nilIfEmpty,
            pushUrl: dict["p"]?.trimmingSuffix("/").nilIfEmpty,
            recoveryKey: dict["rk"]?.nilIfEmpty,
            expiresAt: expValue
        )
    }

    private static func isAllowedHomeserver(_ raw: String) -> Bool {
        guard let url = URL(string: raw),
              let scheme = url.scheme?.lowercased(),
              let host = url.host?.lowercased()
        else {
            return false
        }
        if scheme == "https" { return true }
        return scheme == "http" && (host == "127.0.0.1" || host == "localhost")
    }
}

private extension String {
    func trimmingSuffix(_ suffix: String) -> String {
        var result = self
        while result.hasSuffix(suffix) {
            result.removeLast(suffix.count)
        }
        return result
    }

    var nilIfEmpty: String? {
        let trimmed = trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}
