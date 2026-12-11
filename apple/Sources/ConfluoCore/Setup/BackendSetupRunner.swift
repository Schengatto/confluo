import Foundation

public enum BackendAccessMode: String, CaseIterable, Sendable {
    case relay
    case tailscale
    case domain
}

public enum BackendSetupTarget: Equatable, Sendable {
    case localDocker(scriptPath: String)
    case sshRemote(destination: String, remoteScript: String)
}

public struct BackendSetupRequest: Equatable, Sendable {
    public let target: BackendSetupTarget
    public let accessMode: BackendAccessMode
    public let domain: String
    public let adminUser: String
    public let adminPassword: String
    public let profiles: [String]
    public let relayUrl: String

    public init(
        target: BackendSetupTarget,
        accessMode: BackendAccessMode = .relay,
        domain: String = "",
        adminUser: String = "lorenzo",
        adminPassword: String = "",
        profiles: [String] = ["whatsapp", "telegram", "push"],
        relayUrl: String = "https://relay.getconfluo.it"
    ) {
        self.target = target
        self.accessMode = accessMode
        self.domain = domain
        self.adminUser = adminUser
        self.adminPassword = adminPassword
        self.profiles = profiles
        self.relayUrl = relayUrl
    }
}

public struct BackendSetupEvent: Decodable, Equatable, Sendable {
    public let event: String
    public let step: Int?
    public let total: Int?
    public let id: String?
    public let message: String?
    public let homeserver: String?
    public let username: String?
    public let adminPassword: String?
    public let pairingUri: String?
    public let relayTrialExpires: String?

    enum CodingKeys: String, CodingKey {
        case event, step, total, id, message, homeserver, username
        case adminPassword = "admin_password"
        case pairingUri = "pairing_uri"
        case relayTrialExpires = "relay_trial_expires"
    }
}

public enum BackendSetupRunner {
    public static func buildCommand(for req: BackendSetupRequest) -> (executable: String, arguments: [String]) {
        var pyArgs: [String] = [
            "--non-interactive",
            "--json-events",
            "--access-mode", req.accessMode.rawValue,
            "--admin-user", req.adminUser.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "lorenzo" : req.adminUser,
        ]
        if !req.domain.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            pyArgs += ["--domain", req.domain.trimmingCharacters(in: .whitespacesAndNewlines)]
        }
        if !req.adminPassword.isEmpty {
            pyArgs += ["--admin-password", req.adminPassword]
        }
        if !req.profiles.isEmpty {
            pyArgs += ["--profiles", req.profiles.joined(separator: ",")]
        }
        if req.accessMode == .relay && !req.relayUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            pyArgs += ["--relay-url", req.relayUrl.trimmingCharacters(in: .whitespacesAndNewlines)]
        }

        switch req.target {
        case .localDocker(let scriptPath):
            return ("/usr/bin/env", ["python3", scriptPath] + pyArgs)
        case .sshRemote(let destination, let remoteScript):
            let scriptArg = remoteScript.hasPrefix("~/")
                ? "\"$HOME/\"\(shellQuote(String(remoteScript.dropFirst(2))))"
                : shellQuote(remoteScript)
            let quoted = (["python3", scriptArg] + pyArgs.map(shellQuote)).joined(separator: " ")
            return ("/usr/bin/ssh", ["-o", "BatchMode=yes", "--", destination, quoted])
        }
    }

    public static func parseEventLine(_ line: String) -> BackendSetupEvent? {
        let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("{"), let data = trimmed.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode(BackendSetupEvent.self, from: data)
    }

    private static func shellQuote(_ value: String) -> String {
        "'" + value.replacingOccurrences(of: "'", with: "'\"'\"'") + "'"
    }
}
