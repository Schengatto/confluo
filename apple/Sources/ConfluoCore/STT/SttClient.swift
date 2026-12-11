import Foundation

public enum SttError: LocalizedError, Sendable {
    case missingURL
    case emptyAudio
    case unauthorized(Int)
    case notAvailable
    case payloadTooLarge
    case server(Int, String)
    case invalidResponse

    public var errorDescription: String? {
        switch self {
        case .missingURL:
            return "URL STT non valido: usa il server Matrix (https) o un indirizzo della rete locale"
        case .emptyAudio:
            return "Audio vuoto"
        case .unauthorized(let code):
            return "Autenticazione STT non autorizzata (\(code))"
        case .notAvailable:
            return "Servizio STT non attivo sul server"
        case .payloadTooLarge:
            return "Audio troppo grande per la trascrizione"
        case .server(let code, let detail):
            return "Errore STT (\(code)): \(detail)"
        case .invalidResponse:
            return "Risposta STT non valida"
        }
    }
}

private struct SttResponseDTO: Decodable {
    let text: String?
}

public struct SttClient: Sendable {
    private let session: URLSession

    public init(session: URLSession = .shared) {
        self.session = session
    }

    public static func resolveBaseURL(homeserverURL: String, overrideURL: String = "") -> String {
        let custom = overrideURL.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if !custom.isEmpty {
            // Every STT request carries the Matrix access token: an untrusted override yields "".
            return isTrustedOverride(homeserverURL: homeserverURL, overrideURL: custom) ? custom : ""
        }
        let hs = homeserverURL.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard !hs.isEmpty else { return "" }
        return "\(hs)/_confluo/stt"
    }

    /// A custom STT URL may receive the access token only if it is on the homeserver's host over
    /// https, or on a loopback/private/LAN address (where plain http is also accepted).
    public static func isTrustedOverride(homeserverURL: String, overrideURL: String) -> Bool {
        guard let target = URLComponents(string: overrideURL.trimmingCharacters(in: .whitespacesAndNewlines)),
              let scheme = target.scheme?.lowercased(),
              scheme == "https" || scheme == "http",
              target.user == nil, target.password == nil,
              let rawHost = target.host else {
            return false
        }
        let host = normalizeHost(rawHost)
        guard !host.isEmpty else { return false }
        if isPrivateHost(host) { return true }
        guard scheme == "https" else { return false }
        guard let hsHost = URLComponents(
            string: homeserverURL.trimmingCharacters(in: .whitespacesAndNewlines)
        )?.host else {
            return false
        }
        return normalizeHost(hsHost) == host
    }

    static func isPrivateHost(_ host: String) -> Bool {
        if host == "localhost" || host.hasSuffix(".localhost") { return true }
        let privateSuffixes = [".local", ".lan", ".internal", ".home.arpa"]
        if privateSuffixes.contains(where: { host.hasSuffix($0) }) { return true }
        let parts = host.split(separator: ".", omittingEmptySubsequences: false)
        if parts.count == 4, parts.allSatisfy({ !$0.isEmpty && $0.count <= 3 && $0.allSatisfy(\.isNumber) }) {
            let o = parts.compactMap { Int($0) }
            guard o.count == 4, o.allSatisfy({ $0 <= 255 }) else { return false }
            return o[0] == 10 || o[0] == 127
                || (o[0] == 172 && (16...31).contains(o[1]))
                || (o[0] == 192 && o[1] == 168)
                || (o[0] == 169 && o[1] == 254)
                || (o[0] == 100 && (64...127).contains(o[1]))
        }
        if host.contains(":") {
            return host == "::1" || host.hasPrefix("fc") || host.hasPrefix("fd")
                || host.hasPrefix("fe8") || host.hasPrefix("fe9") || host.hasPrefix("fea") || host.hasPrefix("feb")
        }
        return false
    }

    private static func normalizeHost(_ host: String) -> String {
        var h = host.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        while h.hasSuffix(".") { h.removeLast() }
        return h
    }

    public func getCached(
        baseURL: String,
        accessToken: String,
        eventId: String
    ) async -> String? {
        let base = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard !base.isEmpty, !accessToken.isEmpty, !eventId.isEmpty else { return nil }
        guard let encoded = Self.encodePathSegment(eventId),
              let url = URL(string: "\(base)/transcriptions/\(encoded)") else {
            return nil
        }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.timeoutInterval = 15
        request.setValue("Bearer \(accessToken)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")

        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
                return nil
            }
            let dto = try JSONDecoder().decode(SttResponseDTO.self, from: data)
            let trimmed = (dto.text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? nil : trimmed
        } catch {
            return nil
        }
    }

    public func transcribe(
        baseURL: String,
        accessToken: String,
        audioData: Data,
        filename: String = "voice.m4a",
        mimeType: String? = nil,
        eventId: String? = nil
    ) async throws -> String {
        let base = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard !base.isEmpty, let url = URL(string: "\(base)/transcribe") else {
            throw SttError.missingURL
        }
        guard !audioData.isEmpty else {
            throw SttError.emptyAudio
        }

        let boundary = "----ConfluoStt\(UUID().uuidString.replacingOccurrences(of: "-", with: ""))"
        let body = Self.buildMultipartBody(
            boundary: boundary,
            audioData: audioData,
            filename: filename.isEmpty ? "voice.m4a" : filename,
            mimeType: (mimeType?.isEmpty == false ? mimeType! : "application/octet-stream"),
            eventId: eventId
        )

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = 120
        request.setValue("Bearer \(accessToken)", forHTTPHeaderField: "Authorization")
        request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.httpBody = body

        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw SttError.invalidResponse
        }
        guard (200..<300).contains(http.statusCode) else {
            let detail = String(data: data, encoding: .utf8).map { String($0.prefix(160)) } ?? ""
            switch http.statusCode {
            case 401, 403:
                throw SttError.unauthorized(http.statusCode)
            case 404:
                throw SttError.notAvailable
            case 413:
                throw SttError.payloadTooLarge
            default:
                throw SttError.server(http.statusCode, detail)
            }
        }

        let dto = try JSONDecoder().decode(SttResponseDTO.self, from: data)
        let trimmed = (dto.text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? "(nessun parlato rilevato)" : trimmed
    }

    public static func buildMultipartBody(
        boundary: String,
        audioData: Data,
        filename: String,
        mimeType: String,
        eventId: String?
    ) -> Data {
        var data = Data()
        func append(_ string: String) {
            if let bytes = string.data(using: .utf8) {
                data.append(bytes)
            }
        }

        if let eventId, !eventId.isEmpty {
            let safeEventId = sanitizeHeaderValue(eventId)
            append("--\(boundary)\r\n")
            append("Content-Disposition: form-data; name=\"event_id\"\r\n\r\n")
            append("\(safeEventId)\r\n")
        }
        let safeFilename = sanitizeHeaderValue(filename).replacingOccurrences(of: "\"", with: "_")
        let safeMime = sanitizeMimeType(mimeType)
        append("--\(boundary)\r\n")
        append("Content-Disposition: form-data; name=\"file\"; filename=\"\(safeFilename)\"\r\n")
        append("Content-Type: \(safeMime)\r\n\r\n")
        data.append(audioData)
        append("\r\n--\(boundary)--\r\n")
        return data
    }

    private static let pathSegmentAllowed: CharacterSet = {
        var set = CharacterSet.alphanumerics
        set.insert(charactersIn: "-._~")
        return set
    }()

    private static func encodePathSegment(_ value: String) -> String? {
        value.addingPercentEncoding(withAllowedCharacters: pathSegmentAllowed)
    }

    private static func sanitizeHeaderValue(_ value: String) -> String {
        value.replacingOccurrences(of: "\r", with: "")
            .replacingOccurrences(of: "\n", with: "")
    }

    private static func sanitizeMimeType(_ value: String) -> String {
        let cleaned = sanitizeHeaderValue(value).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty, cleaned.contains("/"), !cleaned.contains(";") else {
            return "application/octet-stream"
        }
        return cleaned
    }
}
