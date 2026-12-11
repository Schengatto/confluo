import Foundation

public struct CountryDialPrefix: Identifiable, Hashable, Sendable {
    public let iso: String
    public let name: String
    public let dialCode: String

    public var id: String { iso }

    public init(iso: String, name: String, dialCode: String) {
        self.iso = iso
        self.name = name
        self.dialCode = dialCode
    }

    public static let common: [CountryDialPrefix] = [
        .init(iso: "IT", name: "Italia", dialCode: "+39"),
        .init(iso: "CH", name: "Svizzera", dialCode: "+41"),
        .init(iso: "FR", name: "Francia", dialCode: "+33"),
        .init(iso: "DE", name: "Germania", dialCode: "+49"),
        .init(iso: "ES", name: "Spagna", dialCode: "+34"),
        .init(iso: "GB", name: "Regno Unito", dialCode: "+44"),
        .init(iso: "US", name: "Stati Uniti", dialCode: "+1"),
        .init(iso: "AT", name: "Austria", dialCode: "+43"),
        .init(iso: "BE", name: "Belgio", dialCode: "+32"),
        .init(iso: "NL", name: "Paesi Bassi", dialCode: "+31"),
        .init(iso: "PT", name: "Portogallo", dialCode: "+351"),
        .init(iso: "PL", name: "Polonia", dialCode: "+48"),
        .init(iso: "RO", name: "Romania", dialCode: "+40"),
        .init(iso: "GR", name: "Grecia", dialCode: "+30"),
        .init(iso: "BR", name: "Brasile", dialCode: "+55"),
    ]
}

public struct SourceLogoutEntry: Identifiable, Hashable, Sendable {
    public let id: String
    public let label: String

    public init(id: String, label: String) {
        self.id = id
        self.label = label
    }
}

public enum SourceWizardPrompt: Hashable, Sendable {
    case pairingCode(code: String, instruction: String)
    case phoneInput(instruction: String)
    case verificationCode(instruction: String, fieldLabel: String)
    case emailOrUsername(instruction: String)
    case password(instruction: String, isTwoFactor: Bool)
    case browserFallbackChoice
    case messengerFlowChoice(options: [String])
    case webLogin(authorizeURL: URL?, preferMessengerDomain: Bool)
    case genericInput(instruction: String, fieldLabel: String)
}

public enum SourceWizardStep: Hashable, Sendable {
    case manageConnected
    case selectLogoutLogin([SourceLogoutEntry])
    case choosingMethod
    case connecting
    case waitingReply
    case showingQR(Data)
    case prompt(SourceWizardPrompt)
    case success(accountLabel: String?)
    case disconnectSuccess
    case error(String)
}

public struct SourceWizardState: Identifiable, Hashable, Sendable {
    public var id: String { network.rawValue }
    public let network: BridgeNetwork
    public var roomId: String?
    public var step: SourceWizardStep
    public var startedMs: Int64
    public var lastCommand: String?

    public init(
        network: BridgeNetwork,
        roomId: String? = nil,
        step: SourceWizardStep,
        startedMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        lastCommand: String? = nil
    ) {
        self.network = network
        self.roomId = roomId
        self.step = step
        self.startedMs = startedMs
        self.lastCommand = lastCommand
    }
}

public enum SourceWizardReplyAction: Hashable, Sendable {
    case ignore
    case managementRoomReady
    case needsManagementRoom
    case cancelConfirmed
    case ongoingLogin(cancelCommand: String)
    case loginSuccess(accountLabel: String?)
    case logoutSuccess
    case selectLogoutLogin([SourceLogoutEntry])
    case showQR(mxcUrl: String)
    case prompt(SourceWizardPrompt)
}

public enum SourceWizardParser {
    private static let ignoredTokens: Set<String> = [
        "login", "login-qr", "login_qr", "cancel", "logout", "list-logins",
    ]

    public static func supportsQRAndPhone(_ network: BridgeNetwork) -> Bool {
        switch network {
        case .whatsapp, .telegram, .signal, .googleMessages:
            return true
        default:
            return false
        }
    }

    public static func supportsWebLogin(_ network: BridgeNetwork) -> Bool {
        switch network {
        case .linkedin, .messenger, .ebay, .subito, .vinted, .airbnb, .wallapop:
            return true
        default:
            return false
        }
    }

    public static func bridgeCommandPrefix(for network: BridgeNetwork) -> String? {
        switch network {
        case .whatsapp: return "!wa"
        case .telegram: return "!tg"
        case .signal: return "!signal"
        case .messenger: return "!meta"
        case .instagram: return "!ig"
        case .googleMessages: return "!gm"
        case .discord: return "!discord"
        case .slack: return "!slack"
        case .linkedin: return "!linkedin"
        case .subito: return "!subito"
        case .vinted: return "!vinted"
        case .ebay: return "!ebay"
        case .airbnb: return "!airbnb"
        case .wallapop: return "!wallapop"
        default: return nil
        }
    }

    public static func immediateStartCommand(for network: BridgeNetwork, preferQR: Bool) -> String? {
        if supportsQRAndPhone(network) {
            return preferQR ? "login qr" : nil
        }
        switch network {
        case .instagram:
            return nil
        case .linkedin:
            return "login cookies"
        default:
            return "login"
        }
    }

    public static func composePhoneNumber(dialCode: String, rawInput: String) -> String {
        let trimmed = rawInput.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "" }
        if trimmed.hasPrefix("+") {
            let digits = trimmed.filter(\.isNumber)
            return digits.isEmpty ? "" : "+\(digits)"
        }
        if trimmed.hasPrefix("00") {
            let digits = String(trimmed.dropFirst(2)).filter(\.isNumber)
            return digits.isEmpty ? "" : "+\(digits)"
        }
        let digits = trimmed.filter(\.isNumber)
        guard !digits.isEmpty else { return "" }
        let prefix = dialCode.trimmingCharacters(in: .whitespacesAndNewlines)
        return prefix.hasPrefix("+") ? "\(prefix)\(digits)" : "+\(prefix)\(digits)"
    }

    public static func extractPairingCode(from message: String) -> String? {
        let trimmed = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        // 1. Hyphenated 4-4 alphanumeric code (e.g. ABCD-1234)
        let hyphenPattern = #"\b([A-Z0-9]{4}-[A-Z0-9]{4})\b"#
        if let range = trimmed.range(of: hyphenPattern, options: .regularExpression) {
            return String(trimmed[range])
        }

        // 2. Backtick-quoted token
        let backtickPattern = #"`([A-Za-z0-9_-]{6,32})`"#
        if let regex = try? NSRegularExpression(pattern: backtickPattern) {
            let ns = trimmed as NSString
            let matches = regex.matches(in: trimmed, range: NSRange(location: 0, length: ns.length))
            for m in matches where m.numberOfRanges > 1 {
                let candidate = ns.substring(with: m.range(at: 1))
                if !candidate.hasPrefix("!"), !ignoredTokens.contains(candidate.lowercased()) {
                    return candidate
                }
            }
        }
        return nil
    }

    public static func extractConnectedAccountLabel(from message: String) -> String? {
        let lower = message.lowercased()
        guard let range = lower.range(of: "logged in as ") else { return nil }
        let startIdx = message.index(message.startIndex, offsetBy: lower.distance(from: lower.startIndex, to: range.upperBound))
        let tail = String(message[startIdx...])
        let firstLine = tail.components(separatedBy: .newlines).first ?? tail
        let beforeParen = firstLine.components(separatedBy: "(").first ?? firstLine
        let cleaned = beforeParen
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: ".!,;"))
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if cleaned.isEmpty || cleaned.count > 64 || cleaned.hasPrefix("@") {
            return nil
        }
        return cleaned
    }

    public static func parseBridgeLogins(from message: String) -> [SourceLogoutEntry] {
        var result: [SourceLogoutEntry] = []
        for rawLine in message.components(separatedBy: .newlines) {
            let line = rawLine.trimmingCharacters(in: CharacterSet(charactersIn: "*-• \t"))
            guard let firstTick = line.firstIndex(of: "`") else { continue }
            let afterFirst = line.index(after: firstTick)
            guard let secondTick = line[afterFirst...].firstIndex(of: "`") else { continue }
            let id = String(line[afterFirst..<secondTick]).trimmingCharacters(in: .whitespaces)
            guard !id.isEmpty, !id.contains(" ") else { continue }
            let afterSecond = line.index(after: secondTick)
            let rest = String(line[afterSecond...])
                .trimmingCharacters(in: CharacterSet(charactersIn: " (:-)\t"))
            result.append(SourceLogoutEntry(id: id, label: rest.isEmpty ? id : rest))
        }
        return result
    }

    public static func parsePrompt(network: BridgeNetwork, rawMessage: String) -> SourceWizardPrompt {
        let text = rawMessage.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = text.lowercased()

        if lower.contains("continue in browser") {
            return .browserFallbackChoice
        }

        if network == .messenger, lower.contains("specify a login flow") {
            let options = ["facebook", "messenger"].filter { lower.contains($0) }
            if !options.isEmpty {
                return .messengerFlowChoice(options: options)
            }
        }

        if network == .ebay, let url = extractEbayAuthURL(from: text) {
            return .webLogin(authorizeURL: url, preferMessengerDomain: false)
        }

        let isCookiePrompt = !lower.contains("specify a login flow") && (
            lower.contains("cookie") ||
            lower.contains("li_at") ||
            lower.contains("jsessionid") ||
            lower.contains("curl") ||
            lower.contains("json")
        )
        if isCookiePrompt, supportsWebLogin(network) {
            return .webLogin(authorizeURL: nil, preferMessengerDomain: lower.contains("messenger.com"))
        }

        if let code = extractPairingCode(from: text) {
            let instruction: String
            switch network {
            case .whatsapp:
                instruction = "Apri WhatsApp sul telefono → Dispositivi collegati → Collega un dispositivo → tocca «Collega con numero di telefono» e inserisci questo codice."
            case .signal:
                instruction = "Apri Signal sul telefono → Impostazioni → Dispositivi collegati e inserisci questo codice."
            default:
                instruction = "Apri \(network.displayName) sul telefono e inserisci questo codice per completare il collegamento."
            }
            return .pairingCode(code: code, instruction: instruction)
        }

        if !isCookiePrompt, lower.contains("email") || lower.contains("username") {
            return .emailOrUsername(
                instruction: "Inserisci l'email o il nome utente del tuo account \(network.displayName)."
            )
        }

        if !isCookiePrompt,
           lower.contains("phone number") || lower.contains("numero di telefono") || lower.contains("international format") || lower.contains("e.164") {
            return .phoneInput(
                instruction: "Inserisci il numero di telefono associato al tuo account \(network.displayName)."
            )
        }

        if !isCookiePrompt,
           lower.contains("password") || lower.contains("2fa") || lower.contains("two-factor") {
            let is2FA = lower.contains("2fa") || lower.contains("two-factor")
            let instruction = is2FA
                ? "Inserisci la password di verifica in due passaggi (2FA) del tuo account \(network.displayName)."
                : "Inserisci la password del tuo account \(network.displayName)."
            return .password(instruction: instruction, isTwoFactor: is2FA)
        }

        if !isCookiePrompt,
           lower.contains("verification code") || lower.contains("login code") || lower.contains("enter the code") || lower.contains("codice di verifica") || lower.contains("otp") {
            if network == .telegram {
                return .verificationCode(
                    instruction: "Apri Telegram sul telefono: troverai un messaggio di servizio con il codice di accesso. Inseriscilo qui sotto.",
                    fieldLabel: "Codice Telegram"
                )
            }
            return .verificationCode(
                instruction: "Inserisci il codice di verifica che hai ricevuto da \(network.displayName).",
                fieldLabel: "Codice di verifica"
            )
        }

        if network == .linkedin || network == .messenger {
            return .webLogin(authorizeURL: nil, preferMessengerDomain: lower.contains("messenger.com"))
        }

        return .genericInput(
            instruction: "Inserisci il dato richiesto per completare l'accesso a \(network.displayName).",
            fieldLabel: "Codice o token di accesso"
        )
    }

    public static func classifyBotMessage(
        network: BridgeNetwork,
        message: ChatMessage,
        lastCommand: String?,
        awaitingManagementRoom: Bool,
        awaitingCancel: Bool
    ) -> SourceWizardReplyAction {
        guard !message.isOwn else { return .ignore }
        let body = message.body.trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = body.lowercased()
        if lower.hasPrefix("hello, i'm a ") {
            return .ignore
        }

        if awaitingManagementRoom {
            if lower.contains("management room updated")
                || (lower.contains("management room") && !lower.contains("not your management room")) {
                return .managementRoomReady
            }
            return .ignore
        }

        if lower.contains("not your management room") {
            return .needsManagementRoom
        }

        if awaitingCancel {
            if lower.contains("cancelled") || lower.contains("canceled") || lower.contains("no login")
                || lower.contains("no ongoing") || lower.contains("aborted") {
                return .cancelConfirmed
            }
            return .ignore
        }

        if lower.contains("already have a login in progress")
            || lower.contains("login already in progress")
            || lower.contains("another login is already in progress") {
            return .ongoingLogin(cancelCommand: "cancel")
        }

        let isLogoutCmd = lastCommand?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().hasPrefix("logout") == true
        let isLogoutConfirmed = lower.contains("successfully logged out")
            || lower.contains("you have been logged out")
            || lower.contains("logout successful")
            || (isLogoutCmd && (
                lower.contains("logged out") || lower.contains("not logged in")
                || lower.contains("no logins") || lower.contains("no active logins")
                || lower.contains("don't have any logins") || lower.contains("have no logins")
                || lower.contains("deleted login") || lower.contains("removed login")
                || lower.contains("scollegat")
            ))
        if isLogoutConfirmed {
            return .logoutSuccess
        }

        if isLogoutCmd, lower.contains("your logins:") || lower.contains("logout <login id>") {
            let logins = parseBridgeLogins(from: body)
            if !logins.isEmpty {
                return .selectLogoutLogin(logins)
            }
            return .logoutSuccess
        }

        if lower.contains("successfully logged in")
            || lower.contains("logged in as")
            || lower.contains("already logged in") {
            return .loginSuccess(accountLabel: extractConnectedAccountLabel(from: body))
        }

        if message.kind == .image, let mxc = message.mediaMxcUrl, !mxc.isEmpty {
            return .showQR(mxcUrl: mxc)
        }

        return .prompt(parsePrompt(network: network, rawMessage: body))
    }

    private static func extractEbayAuthURL(from text: String) -> URL? {
        for token in text.split(whereSeparator: \.isWhitespace) {
            let clean = String(token).trimmingCharacters(in: CharacterSet(charactersIn: ".,;)]"))
            if clean.hasPrefix("https://auth.ebay.com/oauth2/authorize?")
                || clean.hasPrefix("https://auth.sandbox.ebay.com/oauth2/authorize?"),
               let url = URL(string: clean) {
                return url
            }
        }
        return nil
    }
}
