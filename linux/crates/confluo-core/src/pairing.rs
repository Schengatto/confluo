use std::time::{SystemTime, UNIX_EPOCH};
use thiserror::Error;
use url::Url;

pub const DEFAULT_PAIRING_TTL_SECS: u64 = 300;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PairingPayload {
    pub homeserver: String,
    pub username: String,
    pub login_token: Option<String>,
    pub push_url: Option<String>,
    pub recovery_key: Option<String>,
    pub expires_at: Option<u64>,
}

#[derive(Debug, Error, PartialEq, Eq)]
pub enum PairingError {
    #[error("URI di pairing non valido (atteso confluo://pair?...)")]
    InvalidScheme,
    #[error("Versione pairing non supportata: {0}")]
    UnsupportedVersion(String),
    #[error("URI di pairing incompleto: mancano homeserver o username")]
    MissingFields,
    #[error("Homeserver non sicuro nel pairing URI (richiesto https://)")]
    InsecureHomeserver,
    #[error("Timestamp di scadenza non valido")]
    InvalidExpiry,
    #[error("QR/link di pairing scaduto: generane uno nuovo dal client desktop")]
    Expired,
}

fn current_unix_ts() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn is_allowed_homeserver(raw: &str) -> bool {
    let Ok(parsed) = Url::parse(raw) else {
        return false;
    };
    if parsed.scheme() == "https" && parsed.host_str().is_some() {
        return true;
    }
    parsed.scheme() == "http"
        && matches!(parsed.host_str(), Some("127.0.0.1") | Some("localhost"))
}

pub fn build_pairing_uri(
    homeserver: &str,
    username: &str,
    login_token: Option<&str>,
    push_url: Option<&str>,
    recovery_key: Option<&str>,
    ttl_secs: u64,
) -> Result<String, PairingError> {
    build_pairing_uri_at(
        homeserver,
        username,
        login_token,
        push_url,
        recovery_key,
        ttl_secs,
        current_unix_ts(),
    )
}

pub fn build_pairing_uri_at(
    homeserver: &str,
    username: &str,
    login_token: Option<&str>,
    push_url: Option<&str>,
    recovery_key: Option<&str>,
    ttl_secs: u64,
    now_ts: u64,
) -> Result<String, PairingError> {
    let hs = homeserver.trim().trim_end_matches('/');
    let user = username.trim();
    if hs.is_empty() || user.is_empty() {
        return Err(PairingError::MissingFields);
    }
    if !is_allowed_homeserver(hs) {
        return Err(PairingError::InsecureHomeserver);
    }

    let mut url = Url::parse("confluo://pair").expect("static pairing url");
    {
        let mut qp = url.query_pairs_mut();
        qp.append_pair("v", "1");
        qp.append_pair("hs", hs);
        qp.append_pair("u", user);
        if let Some(t) = login_token.map(str::trim).filter(|s| !s.is_empty()) {
            qp.append_pair("t", t);
        }
        if let Some(p) = push_url
            .map(|s| s.trim().trim_end_matches('/'))
            .filter(|s| !s.is_empty())
        {
            qp.append_pair("p", p);
        }
        if let Some(rk) = recovery_key.map(str::trim).filter(|s| !s.is_empty()) {
            qp.append_pair("rk", rk);
        }
        if ttl_secs > 0 {
            qp.append_pair("exp", &(now_ts.saturating_add(ttl_secs)).to_string());
        }
    }
    Ok(url.to_string())
}

pub fn parse_pairing_uri(raw: &str) -> Result<PairingPayload, PairingError> {
    parse_pairing_uri_at(raw, current_unix_ts())
}

pub fn parse_pairing_uri_at(raw: &str, now_ts: u64) -> Result<PairingPayload, PairingError> {
    let parsed = Url::parse(raw.trim()).map_err(|_| PairingError::InvalidScheme)?;
    if parsed.scheme() != "confluo" || parsed.host_str() != Some("pair") {
        return Err(PairingError::InvalidScheme);
    }

    let mut version = "1".to_string();
    let mut hs = String::new();
    let mut user = String::new();
    let mut login_token = None;
    let mut push_url = None;
    let mut recovery_key = None;
    let mut expires_at = None;

    for (k, v) in parsed.query_pairs() {
        match k.as_ref() {
            "v" => version = v.into_owned(),
            "hs" => hs = v.trim().trim_end_matches('/').to_string(),
            "u" => user = v.trim().to_string(),
            "t" if !v.trim().is_empty() => login_token = Some(v.trim().to_string()),
            "p" if !v.trim().is_empty() => {
                push_url = Some(v.trim().trim_end_matches('/').to_string())
            }
            "rk" if !v.trim().is_empty() => recovery_key = Some(v.trim().to_string()),
            "exp" => {
                let ts = v
                    .trim()
                    .parse::<u64>()
                    .map_err(|_| PairingError::InvalidExpiry)?;
                expires_at = Some(ts);
            }
            _ => {}
        }
    }

    if version != "1" {
        return Err(PairingError::UnsupportedVersion(version));
    }
    if hs.is_empty() || user.is_empty() {
        return Err(PairingError::MissingFields);
    }
    if !is_allowed_homeserver(&hs) {
        return Err(PairingError::InsecureHomeserver);
    }
    if let Some(exp) = expires_at {
        if now_ts > exp {
            return Err(PairingError::Expired);
        }
    }

    Ok(PairingPayload {
        homeserver: hs,
        username: user,
        login_token,
        push_url,
        recovery_key,
        expires_at,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip_and_expiry() {
        let uri = build_pairing_uri_at(
            "https://u-123.relay.confluo.app/",
            "lorenzo",
            Some("tok_abc"),
            Some("https://u-123.relay.confluo.app/_confluo/push/"),
            None,
            300,
            1_700_000_000,
        )
        .unwrap();
        assert!(uri.starts_with("confluo://pair?"));

        let parsed = parse_pairing_uri_at(&uri, 1_700_000_120).unwrap();
        assert_eq!(parsed.homeserver, "https://u-123.relay.confluo.app");
        assert_eq!(parsed.username, "lorenzo");
        assert_eq!(parsed.login_token.as_deref(), Some("tok_abc"));
        assert_eq!(
            parsed.push_url.as_deref(),
            Some("https://u-123.relay.confluo.app/_confluo/push")
        );

        assert_eq!(
            parse_pairing_uri_at(&uri, 1_700_000_400),
            Err(PairingError::Expired)
        );
    }

    #[test]
    fn rejects_insecure_homeserver() {
        assert_eq!(
            build_pairing_uri_at("http://evil.example.com", "lorenzo", None, None, None, 300, 10),
            Err(PairingError::InsecureHomeserver)
        );
    }
}
