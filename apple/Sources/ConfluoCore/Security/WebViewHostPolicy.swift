import Foundation

/// Pure host and URL checks used by marketplace login WebViews.
/// Hosts are compared on label boundaries: "ebay.it" and "www.ebay.it" match,
/// whereas "ebay.evil.com" or "notebay.it" do not.
public enum WebViewHostPolicy {
    private static let ebayDomains: [String] = [
        "ebay.com", "ebay.it", "ebay.de", "ebay.fr", "ebay.es", "ebay.co.uk", "ebay.ie", "ebay.at",
        "ebay.ch", "ebay.be", "ebay.nl", "ebay.pl", "ebay.ca", "ebay.com.au", "ebay.com.hk",
        "ebay.com.sg", "ebay.com.my", "ebay.ph", "ebay.in", "ebay.co.jp", "ebay.cn",
    ]

    private static let subitoDomains: [String] = ["subito.it"]

    private static let wallapopDomains: [String] = ["wallapop.com"]

    private static let wallapopWebHosts: Set<String> = [
        "wallapop.com",
        "www.wallapop.com",
        "it.wallapop.com",
        "es.wallapop.com",
        "fr.wallapop.com",
        "pt.wallapop.com",
        "uk.wallapop.com",
    ]

    private static let vintedDomains: [String] = [
        "vinted.it", "vinted.fr", "vinted.de", "vinted.es", "vinted.co.uk", "vinted.com",
        "vinted.nl", "vinted.be", "vinted.pt", "vinted.pl", "vinted.at", "vinted.cz",
        "vinted.sk", "vinted.hu", "vinted.ro", "vinted.se", "vinted.dk", "vinted.fi",
        "vinted.lt", "vinted.lu", "vinted.gr", "vinted.hr", "vinted.ie",
    ]

    private static let airbnbDomains: [String] = [
        "airbnb.com", "airbnb.it", "airbnb.co.uk", "airbnb.fr", "airbnb.de", "airbnb.es",
        "airbnb.pt", "airbnb.nl", "airbnb.be", "airbnb.ch", "airbnb.at", "airbnb.ie",
        "airbnb.pl", "airbnb.se", "airbnb.dk", "airbnb.no", "airbnb.fi", "airbnb.gr",
        "airbnb.cz", "airbnb.hu", "airbnb.ro", "airbnb.hr", "airbnb.ca", "airbnb.com.au",
        "airbnb.co.jp", "airbnb.com.br", "airbnb.mx", "airbnb.co.in", "airbnb.co.nz",
        "airbnb.com.sg", "airbnb.com.hk", "airbnb.com.tw", "airbnb.co.kr", "airbnb.ae",
        "airbnb.co.za",
    ]

    private static let marketplaceSSODomains: [String] = [
        "google.com", "google.it", "gstatic.com", "googleusercontent.com",
        "apple.com",
        "facebook.com", "facebook.net",
        "captcha-delivery.com",
        "challenges.cloudflare.com",
        "hcaptcha.com",
        "recaptcha.net",
    ]

    private static let subitoSSODomains: [String] = marketplaceSSODomains + [
        "adevinta.com", "adevinta.it",
    ]

    private static let airbnbSSODomains: [String] = marketplaceSSODomains + [
        "arkoselabs.com", "funcaptcha.com",
    ]

    public struct URLParts: Hashable, Sendable {
        public let scheme: String?
        public let host: String?
        public let port: Int
        public let path: String?
        public let state: String?

        public init(scheme: String?, host: String?, port: Int = -1, path: String?, state: String? = nil) {
            self.scheme = scheme
            self.host = host
            self.port = port
            self.path = path
            self.state = state
        }

        public init(url: URL) {
            let components = URLComponents(url: url, resolvingAgainstBaseURL: false)
            self.scheme = components?.scheme
            self.host = components?.host
            self.port = components?.port ?? -1
            self.path = components?.path
            self.state = components?.queryItems?.first(where: { $0.name == "state" })?.value
        }
    }

    public static func hostMatchesDomain(_ host: String?, domain: String) -> Bool {
        guard let host else { return false }
        let normalized = trimTrailingDots(host.lowercased())
        guard !normalized.isEmpty else { return false }
        return normalized == domain || normalized.hasSuffix(".\(domain)")
    }

    public static func isEbayHost(_ host: String?) -> Bool {
        ebayDomains.contains { hostMatchesDomain(host, domain: $0) }
    }

    public static func isSubitoHost(_ host: String?) -> Bool {
        subitoDomains.contains { hostMatchesDomain(host, domain: $0) }
    }

    public static func isVintedHost(_ host: String?) -> Bool {
        vintedDomains.contains { hostMatchesDomain(host, domain: $0) }
    }

    public static func isAirbnbHost(_ host: String?) -> Bool {
        airbnbDomains.contains { hostMatchesDomain(host, domain: $0) }
    }

    public static func isWallapopHost(_ host: String?) -> Bool {
        wallapopDomains.contains { hostMatchesDomain(host, domain: $0) }
    }

    public static func isWallapopWebHost(_ host: String?) -> Bool {
        guard let host else { return false }
        return wallapopWebHosts.contains(trimTrailingDots(host.lowercased()))
    }

    public static func isAllowedWallapopNavigationHost(_ host: String?) -> Bool {
        isWallapopHost(host) || marketplaceSSODomains.contains { hostMatchesDomain(host, domain: $0) }
    }

    public static func isWallapopAuthPath(_ path: String?) -> Bool {
        let lower = path?.lowercased() ?? ""
        return lower.contains("/login")
            || lower.contains("/signup")
            || lower.contains("/register")
            || lower.contains("/auth")
            || lower.contains("/signin")
            || lower.contains("/oauth")
            || lower.contains("/welcome")
    }

    public static func isAllowedSubitoNavigationHost(_ host: String?) -> Bool {
        isSubitoHost(host) || subitoSSODomains.contains { hostMatchesDomain(host, domain: $0) }
    }

    public static func isAllowedVintedNavigationHost(_ host: String?) -> Bool {
        isVintedHost(host) || marketplaceSSODomains.contains { hostMatchesDomain(host, domain: $0) }
    }

    public static func isAllowedAirbnbNavigationHost(_ host: String?) -> Bool {
        isAirbnbHost(host) || airbnbSSODomains.contains { hostMatchesDomain(host, domain: $0) }
    }

    public static func isAllowedEbayNavigationHost(_ host: String?, oauthRedirectHost: String? = nil) -> Bool {
        if isEbayHost(host) || marketplaceSSODomains.contains(where: { hostMatchesDomain(host, domain: $0) }) {
            return true
        }
        if let oauthRedirectHost, !oauthRedirectHost.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
           let host, host.caseInsensitiveCompare(oauthRedirectHost) == .orderedSame {
            return true
        }
        return false
    }

    /// Unified main-frame allow check for a given marketplace `BridgeNetwork`.
    public static func isAllowedNavigation(url: URL, for network: BridgeNetwork, oauthRedirectHost: String? = nil) -> Bool {
        guard let scheme = url.scheme?.lowercased(), scheme == "https" else {
            return false
        }
        let host = url.host
        switch network {
        case .linkedin:
            return ["linkedin.com", "licdn.com"].contains { hostMatchesDomain(host, domain: $0) }
        case .messenger:
            return ["facebook.com", "messenger.com", "fbcdn.net", "meta.com"].contains { hostMatchesDomain(host, domain: $0) }
        case .subito:
            return isAllowedSubitoNavigationHost(host)
        case .vinted:
            return isAllowedVintedNavigationHost(host)
        case .ebay:
            return isAllowedEbayNavigationHost(host, oauthRedirectHost: oauthRedirectHost)
        case .airbnb:
            return isAllowedAirbnbNavigationHost(host)
        case .wallapop:
            return isAllowedWallapopNavigationHost(host)
        default:
            return false
        }
    }

    public static func isEbayAuthOrErrorURL(host: String?, path: String?) -> Bool {
        let h = trimTrailingDots(host?.lowercased() ?? "")
        let p = path?.lowercased() ?? ""
        if h.hasPrefix("signin.") || h.hasPrefix("auth.") || h.hasPrefix("auth2.") || h.hasPrefix("accounts.") {
            return true
        }
        return p.contains("/signin")
            || p.contains("/splashui")
            || p.contains("/n/error")
            || p.contains("/challenge")
            || p.contains("/captcha")
            || p.contains("/ws/ebayisapi.dll")
    }

    public static func isEbayInboxOrAccountPath(_ path: String?) -> Bool {
        let p = path?.lowercased() ?? ""
        return p.hasPrefix("/cnt/viewmessage")
            || p.hasPrefix("/cnt/")
            || p.hasPrefix("/mye/")
            || p.hasPrefix("/mesg")
    }

    public static func isAirbnbAuthOrErrorURL(host: String?, path: String?) -> Bool {
        let h = trimTrailingDots(host?.lowercased() ?? "")
        let p = path?.lowercased() ?? ""
        if h.hasPrefix("auth.") || h.hasPrefix("accounts.") {
            return true
        }
        return p.contains("/login")
            || p.contains("/signup")
            || p.contains("/authenticate")
            || p.contains("/oauth")
            || p.contains("/challenge")
            || p.contains("/captcha")
            || p.contains("/error")
    }

    public static func isAirbnbInboxOrAccountPath(_ path: String?) -> Bool {
        let p = path?.lowercased() ?? ""
        return p.hasPrefix("/guest/messages")
            || p.hasPrefix("/guest/inbox")
            || p.hasPrefix("/hosting/inbox")
            || p.hasPrefix("/hosting/messages")
            || p.hasPrefix("/messages")
            || p.hasPrefix("/inbox")
            || p.hasPrefix("/account-settings")
    }

    public static func isAcceptedOAuthCallback(
        callback: URLParts,
        expectedState: String?,
        redirect: URLParts?
    ) -> Bool {
        if let expectedState, !expectedState.isEmpty, callback.state != expectedState {
            return false
        }
        guard let redirect else {
            return callback.scheme?.caseInsensitiveCompare("https") == .orderedSame
        }
        return caseInsensitiveEqual(callback.scheme, redirect.scheme)
            && caseInsensitiveEqual(callback.host, redirect.host)
            && callback.port == redirect.port
            && normalizePath(callback.path) == normalizePath(redirect.path)
    }

    private static func trimTrailingDots(_ value: String) -> String {
        var result = value
        while result.hasSuffix(".") {
            result.removeLast()
        }
        return result
    }

    private static func normalizePath(_ path: String?) -> String {
        var result = path ?? ""
        while result.hasSuffix("/") {
            result.removeLast()
        }
        return result
    }

    private static func caseInsensitiveEqual(_ lhs: String?, _ rhs: String?) -> Bool {
        switch (lhs, rhs) {
        case (nil, nil):
            return true
        case let (l?, r?):
            return l.caseInsensitiveCompare(r) == .orderedSame
        default:
            return false
        }
    }
}
