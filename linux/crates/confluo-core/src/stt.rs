use std::time::Duration;

use reqwest::multipart::{Form, Part};
use serde::Deserialize;
use thiserror::Error;

#[derive(Debug, Error)]
pub enum SttError {
    #[error("URL STT non valido: usa il server Matrix (https) o un indirizzo della rete locale")]
    MissingUrl,
    #[error("Audio vuoto")]
    EmptyAudio,
    #[error("Errore di rete STT: {0}")]
    Http(#[from] reqwest::Error),
    #[error("Servizio STT non attivo sul server")]
    NotAvailable,
    #[error("Autenticazione STT non autorizzata ({0})")]
    Unauthorized(u16),
    #[error("Audio troppo grande per la trascrizione")]
    PayloadTooLarge,
    #[error("Errore STT ({status}): {detail}")]
    Server { status: u16, detail: String },
}

#[derive(Debug, Deserialize)]
struct SttResponse {
    #[serde(default)]
    text: String,
}

/// Resolves the STT service base URL from the Matrix homeserver URL and an optional user override.
pub fn resolve_stt_base_url(homeserver_url: &str, override_url: &str) -> String {
    let custom = override_url.trim().trim_end_matches('/');
    if !custom.is_empty() {
        // Every STT request carries the Matrix access token: an untrusted override yields "".
        return if is_trusted_stt_override(homeserver_url, custom) {
            custom.to_string()
        } else {
            String::new()
        };
    }
    let hs = homeserver_url.trim().trim_end_matches('/');
    if hs.is_empty() {
        return String::new();
    }
    format!("{hs}/_confluo/stt")
}

/// A custom STT URL may receive the access token only if it is on the homeserver's host over
/// https, or on a loopback/private/LAN address (where plain http is also accepted).
pub fn is_trusted_stt_override(homeserver_url: &str, override_url: &str) -> bool {
    let Ok(target) = url::Url::parse(override_url.trim()) else {
        return false;
    };
    let scheme = target.scheme();
    if scheme != "https" && scheme != "http" {
        return false;
    }
    if !target.username().is_empty() || target.password().is_some() {
        return false;
    }
    let Some(host) = target.host() else {
        return false;
    };
    if is_private_host(&host) {
        return true;
    }
    if scheme != "https" {
        return false;
    }
    let Ok(hs) = url::Url::parse(homeserver_url.trim()) else {
        return false;
    };
    match (hs.host_str(), target.host_str()) {
        (Some(a), Some(b)) => a
            .trim_end_matches('.')
            .eq_ignore_ascii_case(b.trim_end_matches('.')),
        _ => false,
    }
}

fn is_private_host(host: &url::Host<&str>) -> bool {
    match host {
        url::Host::Domain(name) => {
            let name = name.trim_end_matches('.').to_ascii_lowercase();
            name == "localhost"
                || [".localhost", ".local", ".lan", ".internal", ".home.arpa"]
                    .iter()
                    .any(|suffix| name.ends_with(suffix))
        }
        url::Host::Ipv4(ip) => {
            let o = ip.octets();
            ip.is_loopback()
                || ip.is_private()
                || ip.is_link_local()
                || (o[0] == 100 && (64..=127).contains(&o[1]))
        }
        url::Host::Ipv6(ip) => {
            let first = ip.segments()[0];
            ip.is_loopback() || (first & 0xfe00) == 0xfc00 || (first & 0xffc0) == 0xfe80
        }
    }
}

#[derive(Debug, Clone)]
pub struct SttClient {
    client: reqwest::Client,
}

impl Default for SttClient {
    fn default() -> Self {
        Self::new()
    }
}

impl SttClient {
    pub fn new() -> Self {
        let client = reqwest::Client::builder()
            .timeout(Duration::from_secs(120))
            .connect_timeout(Duration::from_secs(15))
            .build()
            .expect("failed to build STT reqwest client");
        Self { client }
    }

    pub async fn get_cached(
        &self,
        base_url: &str,
        access_token: &str,
        event_id: &str,
    ) -> Option<String> {
        let base = base_url.trim().trim_end_matches('/');
        if base.is_empty() || access_token.is_empty() || event_id.is_empty() {
            return None;
        }
        let encoded = encode_path_segment(event_id);
        let url = format!("{base}/transcriptions/{encoded}");
        let resp = self
            .client
            .get(&url)
            .header("Authorization", format!("Bearer {access_token}"))
            .timeout(Duration::from_secs(15))
            .send()
            .await
            .ok()?;
        if !resp.status().is_success() {
            return None;
        }
        let parsed: SttResponse = resp.json().await.ok()?;
        let trimmed = parsed.text.trim();
        if trimmed.is_empty() {
            None
        } else {
            Some(trimmed.to_string())
        }
    }

    pub async fn transcribe(
        &self,
        base_url: &str,
        access_token: &str,
        audio_bytes: Vec<u8>,
        filename: &str,
        mime_type: Option<&str>,
        event_id: Option<&str>,
    ) -> Result<String, SttError> {
        let base = base_url.trim().trim_end_matches('/');
        if base.is_empty() {
            return Err(SttError::MissingUrl);
        }
        if audio_bytes.is_empty() {
            return Err(SttError::EmptyAudio);
        }

        let safe_name = if filename.trim().is_empty() {
            "voice.ogg".to_string()
        } else {
            filename.trim().to_string()
        };
        let file_part = match mime_type.filter(|m| !m.trim().is_empty()) {
            Some(mime) => match Part::bytes(audio_bytes.clone())
                .file_name(safe_name.clone())
                .mime_str(mime)
            {
                Ok(p) => p,
                Err(_) => Part::bytes(audio_bytes).file_name(safe_name),
            },
            None => Part::bytes(audio_bytes).file_name(safe_name),
        };

        let mut form = Form::new().part("file", file_part);
        if let Some(eid) = event_id.filter(|e| !e.trim().is_empty()) {
            form = form.text("event_id", eid.to_string());
        }

        let url = format!("{base}/transcribe");
        let resp = self
            .client
            .post(&url)
            .header("Authorization", format!("Bearer {access_token}"))
            .multipart(form)
            .send()
            .await?;

        let status = resp.status().as_u16();
        if !resp.status().is_success() {
            let detail = resp.text().await.unwrap_or_default();
            return match status {
                401 | 403 => Err(SttError::Unauthorized(status)),
                404 => Err(SttError::NotAvailable),
                413 => Err(SttError::PayloadTooLarge),
                _ => Err(SttError::Server {
                    status,
                    detail: detail.chars().take(160).collect(),
                }),
            };
        }

        let parsed: SttResponse = resp.json().await?;
        let trimmed = parsed.text.trim();
        if trimmed.is_empty() {
            Ok("(nessun parlato rilevato)".to_string())
        } else {
            Ok(trimmed.to_string())
        }
    }
}

fn encode_path_segment(input: &str) -> String {
    url::form_urlencoded::byte_serialize(input.as_bytes()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolves_default_and_override_base_url() {
        assert_eq!(
            resolve_stt_base_url("https://matrix.example.com/", ""),
            "https://matrix.example.com/_confluo/stt"
        );
        assert_eq!(
            resolve_stt_base_url("https://matrix.example.com", "http://192.168.1.10:8092/"),
            "http://192.168.1.10:8092"
        );
    }

    #[test]
    fn rejects_overrides_that_would_leak_the_access_token() {
        let hs = "https://matrix.example.com";
        for bad in [
            "https://stt.thirdparty.com",
            "http://matrix.example.com/_confluo/stt",
            "https://user@matrix.example.com",
            "ftp://192.168.1.10",
            "http://8.8.8.8:8092",
            "https://matrix.example.com.evil.com",
            "https://box.tail1234.ts.net",
        ] {
            assert_eq!(resolve_stt_base_url(hs, bad), "", "{bad} must be rejected");
        }
    }

    #[test]
    fn accepts_homeserver_host_and_local_network() {
        let hs = "https://matrix.example.com";
        for good in [
            "https://matrix.example.com:8443/stt",
            "http://10.0.0.5:8092",
            "http://100.100.1.2:8092",
            "http://localhost:8092",
            "http://[fd00::1]:8092",
        ] {
            assert_eq!(
                resolve_stt_base_url(hs, good),
                good,
                "{good} must be accepted"
            );
        }
    }

    #[test]
    fn encodes_event_id_segment() {
        assert_eq!(encode_path_segment("$abc+1/2"), "%24abc%2B1%2F2");
    }
}
