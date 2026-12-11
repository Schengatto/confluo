use url::Url;

use crate::models::BridgeNetwork;

const EBAY_DOMAINS: &[&str] = &[
    "ebay.com", "ebay.it", "ebay.de", "ebay.fr", "ebay.es", "ebay.co.uk", "ebay.ie", "ebay.at",
    "ebay.ch", "ebay.be", "ebay.nl", "ebay.pl", "ebay.ca", "ebay.com.au", "ebay.com.hk",
    "ebay.com.sg", "ebay.com.my", "ebay.ph", "ebay.in", "ebay.co.jp", "ebay.cn",
];

const SUBITO_DOMAINS: &[&str] = &["subito.it"];

const WALLAPOP_DOMAINS: &[&str] = &["wallapop.com"];

const WALLAPOP_WEB_HOSTS: &[&str] = &[
    "wallapop.com",
    "www.wallapop.com",
    "it.wallapop.com",
    "es.wallapop.com",
    "fr.wallapop.com",
    "pt.wallapop.com",
    "uk.wallapop.com",
];

const VINTED_DOMAINS: &[&str] = &[
    "vinted.it", "vinted.fr", "vinted.de", "vinted.es", "vinted.co.uk", "vinted.com",
    "vinted.nl", "vinted.be", "vinted.pt", "vinted.pl", "vinted.at", "vinted.cz",
    "vinted.sk", "vinted.hu", "vinted.ro", "vinted.se", "vinted.dk", "vinted.fi",
    "vinted.lt", "vinted.lu", "vinted.gr", "vinted.hr", "vinted.ie",
];

const AIRBNB_DOMAINS: &[&str] = &[
    "airbnb.com", "airbnb.it", "airbnb.co.uk", "airbnb.fr", "airbnb.de", "airbnb.es",
    "airbnb.pt", "airbnb.nl", "airbnb.be", "airbnb.ch", "airbnb.at", "airbnb.ie",
    "airbnb.pl", "airbnb.se", "airbnb.dk", "airbnb.no", "airbnb.fi", "airbnb.gr",
    "airbnb.cz", "airbnb.hu", "airbnb.ro", "airbnb.hr", "airbnb.ca", "airbnb.com.au",
    "airbnb.co.jp", "airbnb.com.br", "airbnb.mx", "airbnb.co.in", "airbnb.co.nz",
    "airbnb.com.sg", "airbnb.com.hk", "airbnb.com.tw", "airbnb.co.kr", "airbnb.ae",
    "airbnb.co.za",
];

const MARKETPLACE_SSO_DOMAINS: &[&str] = &[
    "google.com", "google.it", "gstatic.com", "googleusercontent.com",
    "apple.com",
    "facebook.com", "facebook.net",
    "captcha-delivery.com",
    "challenges.cloudflare.com",
    "hcaptcha.com",
    "recaptcha.net",
];

const SUBITO_EXTRA_SSO_DOMAINS: &[&str] = &["adevinta.com", "adevinta.it"];
const AIRBNB_EXTRA_SSO_DOMAINS: &[&str] = &["arkoselabs.com", "funcaptcha.com"];
const LINKEDIN_DOMAINS: &[&str] = &["linkedin.com", "licdn.com"];
const LINKEDIN_EXTRA_SSO_DOMAINS: &[&str] = &[
    "arkoselabs.com",
    "funcaptcha.com",
    "cdn-apple.com",
    "microsoftonline.com",
    "live.com",
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UrlParts {
    pub scheme: Option<String>,
    pub host: Option<String>,
    pub port: i32,
    pub path: Option<String>,
    pub state: Option<String>,
}

impl UrlParts {
    pub fn parse(raw_url: &str) -> Option<Self> {
        let parsed = Url::parse(raw_url).ok()?;
        let state = parsed
            .query_pairs()
            .find(|(k, _)| k == "state")
            .map(|(_, v)| v.into_owned());
        Some(Self {
            scheme: Some(parsed.scheme().to_string()),
            host: parsed.host_str().map(|s| s.to_string()),
            port: parsed.port().map(i32::from).unwrap_or(-1),
            path: Some(parsed.path().to_string()),
            state,
        })
    }
}

/// Strict host and URL navigation policy for embedded bridge login WebViews.
pub struct WebViewHostPolicy;

impl WebViewHostPolicy {
    /// Strict DNS label-boundary matching: "ebay.it" and "www.ebay.it" match "ebay.it",
    /// while "ebay.evil.com" or "notebay.it" do not.
    pub fn host_matches_domain(host: Option<&str>, domain: &str) -> bool {
        let Some(h) = host else {
            return false;
        };
        let normalized = h.to_lowercase();
        let trimmed = normalized.trim_end_matches('.');
        if trimmed.is_empty() {
            return false;
        }
        trimmed == domain || trimmed.ends_with(&format!(".{domain}"))
    }

    pub fn is_ebay_host(host: Option<&str>) -> bool {
        EBAY_DOMAINS.iter().any(|d| Self::host_matches_domain(host, d))
    }

    pub fn is_subito_host(host: Option<&str>) -> bool {
        SUBITO_DOMAINS.iter().any(|d| Self::host_matches_domain(host, d))
    }

    pub fn is_vinted_host(host: Option<&str>) -> bool {
        VINTED_DOMAINS.iter().any(|d| Self::host_matches_domain(host, d))
    }

    pub fn is_airbnb_host(host: Option<&str>) -> bool {
        AIRBNB_DOMAINS.iter().any(|d| Self::host_matches_domain(host, d))
    }

    pub fn is_wallapop_host(host: Option<&str>) -> bool {
        WALLAPOP_DOMAINS.iter().any(|d| Self::host_matches_domain(host, d))
    }

    pub fn is_wallapop_web_host(host: Option<&str>) -> bool {
        let Some(h) = host else {
            return false;
        };
        let normalized = h.to_lowercase();
        let trimmed = normalized.trim_end_matches('.');
        WALLAPOP_WEB_HOSTS.contains(&trimmed)
    }

    pub fn is_allowed_wallapop_navigation_host(host: Option<&str>) -> bool {
        Self::is_wallapop_host(host)
            || MARKETPLACE_SSO_DOMAINS
                .iter()
                .any(|d| Self::host_matches_domain(host, d))
    }

    pub fn is_wallapop_auth_path(path: Option<&str>) -> bool {
        let lower = path.unwrap_or("").to_lowercase();
        [
            "/login", "/signup", "/register", "/auth", "/signin", "/oauth", "/welcome",
        ]
        .iter()
        .any(|p| lower.contains(p))
    }

    pub fn is_allowed_subito_navigation_host(host: Option<&str>) -> bool {
        Self::is_subito_host(host)
            || MARKETPLACE_SSO_DOMAINS
                .iter()
                .chain(SUBITO_EXTRA_SSO_DOMAINS.iter())
                .any(|d| Self::host_matches_domain(host, d))
    }

    pub fn is_allowed_vinted_navigation_host(host: Option<&str>) -> bool {
        Self::is_vinted_host(host)
            || MARKETPLACE_SSO_DOMAINS
                .iter()
                .any(|d| Self::host_matches_domain(host, d))
    }

    pub fn is_allowed_airbnb_navigation_host(host: Option<&str>) -> bool {
        Self::is_airbnb_host(host)
            || MARKETPLACE_SSO_DOMAINS
                .iter()
                .chain(AIRBNB_EXTRA_SSO_DOMAINS.iter())
                .any(|d| Self::host_matches_domain(host, d))
    }

    pub fn is_linkedin_host(host: Option<&str>) -> bool {
        LINKEDIN_DOMAINS
            .iter()
            .any(|d| Self::host_matches_domain(host, d))
    }

    pub fn is_allowed_linkedin_navigation_host(host: Option<&str>) -> bool {
        Self::is_linkedin_host(host)
            || MARKETPLACE_SSO_DOMAINS
                .iter()
                .chain(LINKEDIN_EXTRA_SSO_DOMAINS.iter())
                .any(|d| Self::host_matches_domain(host, d))
    }

    pub fn is_allowed_ebay_navigation_host(
        host: Option<&str>,
        oauth_redirect_host: Option<&str>,
    ) -> bool {
        if Self::is_ebay_host(host)
            || MARKETPLACE_SSO_DOMAINS
                .iter()
                .any(|d| Self::host_matches_domain(host, d))
        {
            return true;
        }
        if let (Some(h), Some(redir)) = (host, oauth_redirect_host) {
            if !redir.trim().is_empty() && h.eq_ignore_ascii_case(redir.trim()) {
                return true;
            }
        }
        false
    }

    pub fn is_ebay_auth_or_error_url(host: Option<&str>, path: Option<&str>) -> bool {
        let h = host.unwrap_or("").to_lowercase();
        let h = h.trim_end_matches('.');
        let p = path.unwrap_or("").to_lowercase();
        if h.starts_with("signin.")
            || h.starts_with("auth.")
            || h.starts_with("auth2.")
            || h.starts_with("accounts.")
        {
            return true;
        }
        [
            "/signin",
            "/splashui",
            "/n/error",
            "/challenge",
            "/captcha",
            "/ws/ebayisapi.dll",
        ]
        .iter()
        .any(|needle| p.contains(needle))
    }

    pub fn is_ebay_inbox_or_account_path(path: Option<&str>) -> bool {
        let p = path.unwrap_or("").to_lowercase();
        ["/cnt/viewmessage", "/cnt/", "/mye/", "/mesg"]
            .iter()
            .any(|prefix| p.starts_with(prefix))
    }

    pub fn is_airbnb_auth_or_error_url(host: Option<&str>, path: Option<&str>) -> bool {
        let h = host.unwrap_or("").to_lowercase();
        let h = h.trim_end_matches('.');
        let p = path.unwrap_or("").to_lowercase();
        if h.starts_with("auth.") || h.starts_with("accounts.") {
            return true;
        }
        [
            "/login",
            "/signup",
            "/authenticate",
            "/oauth",
            "/challenge",
            "/captcha",
            "/error",
        ]
        .iter()
        .any(|needle| p.contains(needle))
    }

    pub fn is_airbnb_inbox_or_account_path(path: Option<&str>) -> bool {
        let p = path.unwrap_or("").to_lowercase();
        [
            "/guest/messages",
            "/guest/inbox",
            "/hosting/inbox",
            "/hosting/messages",
            "/messages",
            "/inbox",
            "/account-settings",
        ]
        .iter()
        .any(|prefix| p.starts_with(prefix))
    }

    /// HTTPS-only main-frame navigation check for a given marketplace bridge network.
    pub fn is_allowed_navigation_url(
        network: BridgeNetwork,
        raw_url: &str,
        oauth_redirect_host: Option<&str>,
    ) -> bool {
        let Ok(parsed) = Url::parse(raw_url) else {
            return false;
        };
        if !parsed.scheme().eq_ignore_ascii_case("https") {
            return false;
        }
        let host = parsed.host_str();
        match network {
            BridgeNetwork::LinkedIn => Self::is_allowed_linkedin_navigation_host(host),
            BridgeNetwork::Messenger => ["facebook.com", "messenger.com", "fbcdn.net", "meta.com"]
                .iter()
                .any(|d| Self::host_matches_domain(host, d)),
            BridgeNetwork::Subito => Self::is_allowed_subito_navigation_host(host),
            BridgeNetwork::Vinted => Self::is_allowed_vinted_navigation_host(host),
            BridgeNetwork::Ebay => Self::is_allowed_ebay_navigation_host(host, oauth_redirect_host),
            BridgeNetwork::Airbnb => Self::is_allowed_airbnb_navigation_host(host),
            BridgeNetwork::Wallapop => Self::is_allowed_wallapop_navigation_host(host),
            _ => false,
        }
    }

    pub fn is_accepted_oauth_callback(
        callback: &UrlParts,
        expected_state: Option<&str>,
        redirect: Option<&UrlParts>,
    ) -> bool {
        if let Some(expected) = expected_state {
            if !expected.is_empty() && callback.state.as_deref() != Some(expected) {
                return false;
            }
        }
        let Some(redir) = redirect else {
            return callback
                .scheme
                .as_deref()
                .is_some_and(|s| s.eq_ignore_ascii_case("https"));
        };
        let scheme_ok = match (&callback.scheme, &redir.scheme) {
            (Some(a), Some(b)) => a.eq_ignore_ascii_case(b),
            (None, None) => true,
            _ => false,
        };
        let host_ok = match (&callback.host, &redir.host) {
            (Some(a), Some(b)) => a.eq_ignore_ascii_case(b),
            (None, None) => true,
            _ => false,
        };
        scheme_ok
            && host_ok
            && callback.port == redir.port
            && normalize_path(callback.path.as_deref()) == normalize_path(redir.path.as_deref())
    }
}

fn normalize_path(path: Option<&str>) -> &str {
    path.unwrap_or("").trim_end_matches('/')
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn label_boundary_matching_blocks_lookalikes() {
        assert!(WebViewHostPolicy::host_matches_domain(Some("ebay.it"), "ebay.it"));
        assert!(WebViewHostPolicy::host_matches_domain(Some("www.ebay.it."), "ebay.it"));
        assert!(!WebViewHostPolicy::host_matches_domain(Some("notebay.it"), "ebay.it"));
        assert!(!WebViewHostPolicy::host_matches_domain(Some("ebay.it.evil.com"), "ebay.it"));
    }

    #[test]
    fn enforces_https_only_and_network_allowlist() {
        assert!(WebViewHostPolicy::is_allowed_navigation_url(
            BridgeNetwork::Subito,
            "https://areariservata.subito.it/login",
            None
        ));
        assert!(WebViewHostPolicy::is_allowed_navigation_url(
            BridgeNetwork::Subito,
            "https://auth.adevinta.it/oauth",
            None
        ));
        assert!(!WebViewHostPolicy::is_allowed_navigation_url(
            BridgeNetwork::Subito,
            "http://areariservata.subito.it/login",
            None
        ));
        assert!(!WebViewHostPolicy::is_allowed_navigation_url(
            BridgeNetwork::Subito,
            "javascript:alert(1)",
            None
        ));
        assert!(!WebViewHostPolicy::is_allowed_navigation_url(
            BridgeNetwork::Vinted,
            "https://evil.example.com/vinted.it",
            None
        ));
        assert!(WebViewHostPolicy::is_allowed_navigation_url(
            BridgeNetwork::Ebay,
            "https://bridge.example.org/callback",
            Some("bridge.example.org")
        ));
    }

    #[test]
    fn linkedin_allows_sso_and_captcha_domains_but_blocks_untrusted() {
        for allowed in [
            "https://www.linkedin.com/login",
            "https://static.licdn.com/aero-v1/sc/h/test",
            "https://accounts.google.com/gsi/button",
            "https://appleid.apple.com/auth/authorize",
            "https://appleid.cdn-apple.com/appleauth/static/jsapi/appleid.auth.js",
            "https://linkedin-api.arkoselabs.com/fc/gc/",
            "https://client-api.funcaptcha.com/fc/gc/",
            "https://login.microsoftonline.com/common/oauth2/authorize",
            "https://login.live.com/oauth20_authorize.srf",
        ] {
            assert!(
                WebViewHostPolicy::is_allowed_navigation_url(BridgeNetwork::LinkedIn, allowed, None),
                "expected allowed: {allowed}"
            );
        }
        for blocked in [
            "http://www.linkedin.com/login",
            "https://linkedin.com.evil.com/login",
            "https://notlinkedin.com/login",
            "https://tracker.example.org/pixel",
        ] {
            assert!(
                !WebViewHostPolicy::is_allowed_navigation_url(BridgeNetwork::LinkedIn, blocked, None),
                "expected blocked: {blocked}"
            );
        }
    }

    #[test]
    fn oauth_callback_validation() {
        let cb = UrlParts::parse("https://bridge.example.org/oauth/cb/?state=abc123&code=xyz").unwrap();
        let redir = UrlParts::parse("https://bridge.example.org/oauth/cb").unwrap();
        assert!(WebViewHostPolicy::is_accepted_oauth_callback(&cb, Some("abc123"), Some(&redir)));
        assert!(!WebViewHostPolicy::is_accepted_oauth_callback(&cb, Some("wrong"), Some(&redir)));
        let http_cb = UrlParts::parse("http://bridge.example.org/oauth/cb?state=abc123").unwrap();
        assert!(!WebViewHostPolicy::is_accepted_oauth_callback(&http_cb, Some("abc123"), None));
    }
}
