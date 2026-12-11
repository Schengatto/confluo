import Foundation

/// Persisted push notification preferences for Apple clients.
public struct PushPreferences: Codable, Equatable, Sendable {
    public var notificationsEnabled: Bool
    public var pushGatewayURL: String

    public init(notificationsEnabled: Bool = true, pushGatewayURL: String = "") {
        self.notificationsEnabled = notificationsEnabled
        self.pushGatewayURL = pushGatewayURL
    }
}

/// Manages APNs Matrix HTTP pusher registration (`/_matrix/client/v3/pushers/set`)
/// for self-hosted Sygnal or compatible Matrix push gateways.
public actor APNsPushRegistrar {
    private let session: URLSession
    private let appId: String
    private let appDisplayName: String
    private let deviceDisplayName: String

    public init(
        session: URLSession = .shared,
        appId: String = "it.farnararo.confluo.ios",
        appDisplayName: String = "Confluo",
        deviceDisplayName: String = "Confluo Apple"
    ) {
        self.session = session
        self.appId = appId
        self.appDisplayName = appDisplayName
        self.deviceDisplayName = deviceDisplayName
    }

    /// Builds the Matrix `/_matrix/client/v3/pushers/set` JSON payload for APNs via a push gateway.
    public static func buildRegisterPayload(
        deviceToken: Data,
        gatewayURL: String,
        appId: String,
        appDisplayName: String,
        deviceDisplayName: String,
        lang: String = "it"
    ) throws -> [String: Any] {
        guard !deviceToken.isEmpty else {
            throw MatrixError.invalidURL("Token APNs vuoto")
        }
        let trimmedGateway = gatewayURL.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let url = URL(string: trimmedGateway), url.scheme?.lowercased() == "https", url.host != nil else {
            throw MatrixError.invalidURL("URL push gateway non valido (richiesto HTTPS): \(gatewayURL)")
        }

        let notifyURL = trimmedGateway.hasSuffix("/_matrix/push/v1/notify")
            ? trimmedGateway
            : "\(trimmedGateway)/_matrix/push/v1/notify"

        return [
            "pushkey": deviceToken.base64EncodedString(),
            "kind": "http",
            "app_id": appId,
            "app_display_name": appDisplayName,
            "device_display_name": deviceDisplayName,
            "lang": lang,
            "append": false,
            "data": [
                "url": notifyURL,
                "format": "event_id_only",
            ],
        ]
    }

    /// Registers an APNs device token with the user's Matrix homeserver.
    public func register(
        deviceToken: Data,
        credentials: SessionCredentials,
        gatewayURL: String
    ) async throws {
        let payload = try Self.buildRegisterPayload(
            deviceToken: deviceToken,
            gatewayURL: gatewayURL,
            appId: appId,
            appDisplayName: appDisplayName,
            deviceDisplayName: deviceDisplayName
        )
        try await sendPusherRequest(payload: payload, credentials: credentials)
    }

    /// Unregisters an APNs device token from the user's Matrix homeserver (`kind: null`).
    public func unregister(deviceToken: Data, credentials: SessionCredentials) async throws {
        guard !deviceToken.isEmpty else { return }
        let payload: [String: Any] = [
            "pushkey": deviceToken.base64EncodedString(),
            "kind": NSNull(),
            "app_id": appId,
            "app_display_name": appDisplayName,
            "device_display_name": deviceDisplayName,
            "lang": "it",
            "data": [String: Any](),
        ]
        try await sendPusherRequest(payload: payload, credentials: credentials)
    }

    private func sendPusherRequest(payload: [String: Any], credentials: SessionCredentials) async throws {
        let base = credentials.homeserverURL.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard let endpoint = URL(string: "\(base)/_matrix/client/v3/pushers/set") else {
            throw MatrixError.invalidURL(credentials.homeserverURL)
        }
        var request = URLRequest(url: endpoint)
        request.httpMethod = "POST"
        request.setValue("Bearer \(credentials.accessToken)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: payload, options: [])

        let (_, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            let status = (response as? HTTPURLResponse)?.statusCode ?? -1
            throw MatrixError.httpError(statusCode: status, message: "Registrazione pusher APNs fallita")
        }
    }
}
