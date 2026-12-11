use std::collections::HashMap;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};
use std::path::PathBuf;

use anyhow::{Context, Result};
use confluo_core::SessionCredentials;
use tracing::warn;

const APP_ATTR: &str = "it.farnararo.confluo";
const KIND_SESSION: &str = "matrix_session";
const KIND_RECOVERY_KEY: &str = "recovery_key";

/// Native Linux Secret Service store (via `oo7`) with a `0600` XDG data fallback
/// when no D-Bus keyring daemon is running.
pub struct SecretStore;

impl SecretStore {
    fn fallback_dir() -> Result<PathBuf> {
        let base = dirs::data_local_dir()
            .context("Unable to resolve XDG local data directory for secret fallback")?;
        Ok(base.join("confluo"))
    }

    fn fallback_path(name: &str) -> Result<PathBuf> {
        Ok(Self::fallback_dir()?.join(name))
    }

    fn write_fallback(name: &str, content: &str) -> Result<()> {
        let dir = Self::fallback_dir()?;
        fs::create_dir_all(&dir)?;
        fs::set_permissions(&dir, fs::Permissions::from_mode(0o700))?;
        let path = Self::fallback_path(name)?;
        let tmp = path.with_extension("tmp");
        let mut file = OpenOptions::new()
            .write(true)
            .create(true)
            .truncate(true)
            .mode(0o600)
            .open(&tmp)?;
        file.write_all(content.as_bytes())?;
        file.sync_all()?;
        drop(file);
        fs::rename(&tmp, &path)?;
        Ok(())
    }

    fn read_fallback(name: &str) -> Option<String> {
        let path = Self::fallback_path(name).ok()?;
        fs::read_to_string(path).ok()
    }

    fn delete_fallback(name: &str) {
        if let Ok(path) = Self::fallback_path(name) {
            if path.exists() {
                let _ = fs::remove_file(path);
            }
        }
    }

    pub async fn save_session(creds: &SessionCredentials) -> Result<()> {
        let payload = serde_json::to_string(creds)?;
        match oo7::Keyring::new().await {
            Ok(keyring) => {
                let mut attrs = HashMap::new();
                attrs.insert("application", APP_ATTR);
                attrs.insert("kind", KIND_SESSION);
                if let Err(err) = keyring
                    .create_item("Confluo Matrix Session", &attrs, payload.as_bytes(), true)
                    .await
                {
                    warn!("Keyring write failed ({err}), using 0600 fallback");
                    Self::write_fallback("session.json", &payload)?;
                } else {
                    Self::delete_fallback("session.json");
                }
            }
            Err(err) => {
                warn!("Keyring unavailable ({err}), using 0600 fallback");
                Self::write_fallback("session.json", &payload)?;
            }
        }
        Ok(())
    }

    pub async fn load_session() -> Option<SessionCredentials> {
        if let Ok(keyring) = oo7::Keyring::new().await {
            let mut attrs = HashMap::new();
            attrs.insert("application", APP_ATTR);
            attrs.insert("kind", KIND_SESSION);
            if let Ok(items) = keyring.search_items(&attrs).await {
                if let Some(item) = items.first() {
                    if let Ok(secret) = item.secret().await {
                        if let Ok(text) = std::str::from_utf8(secret.as_bytes()) {
                            if let Ok(creds) = serde_json::from_str::<SessionCredentials>(text) {
                                return Some(creds);
                            }
                        }
                    }
                }
            }
        }
        Self::read_fallback("session.json")
            .and_then(|raw| serde_json::from_str::<SessionCredentials>(&raw).ok())
    }

    pub async fn clear_session() {
        if let Ok(keyring) = oo7::Keyring::new().await {
            let mut attrs = HashMap::new();
            attrs.insert("application", APP_ATTR);
            attrs.insert("kind", KIND_SESSION);
            let _ = keyring.delete(&attrs).await;
        }
        Self::delete_fallback("session.json");
    }

    pub async fn save_recovery_key(key: &str) -> Result<()> {
        match oo7::Keyring::new().await {
            Ok(keyring) => {
                let mut attrs = HashMap::new();
                attrs.insert("application", APP_ATTR);
                attrs.insert("kind", KIND_RECOVERY_KEY);
                if let Err(err) = keyring
                    .create_item("Confluo Matrix Recovery Key", &attrs, key.as_bytes(), true)
                    .await
                {
                    warn!("Keyring recovery key write failed ({err}), using 0600 fallback");
                    Self::write_fallback("recovery.key", key)?;
                } else {
                    Self::delete_fallback("recovery.key");
                }
            }
            Err(err) => {
                warn!("Keyring unavailable ({err}), using 0600 fallback");
                Self::write_fallback("recovery.key", key)?;
            }
        }
        Ok(())
    }

    pub async fn load_recovery_key() -> Option<String> {
        if let Ok(keyring) = oo7::Keyring::new().await {
            let mut attrs = HashMap::new();
            attrs.insert("application", APP_ATTR);
            attrs.insert("kind", KIND_RECOVERY_KEY);
            if let Ok(items) = keyring.search_items(&attrs).await {
                if let Some(item) = items.first() {
                    if let Ok(secret) = item.secret().await {
                        if let Ok(text) = std::str::from_utf8(secret.as_bytes()) {
                            return Some(text.to_string());
                        }
                    }
                }
            }
        }
        Self::read_fallback("recovery.key")
    }

    pub async fn clear_recovery_key() {
        if let Ok(keyring) = oo7::Keyring::new().await {
            let mut attrs = HashMap::new();
            attrs.insert("application", APP_ATTR);
            attrs.insert("kind", KIND_RECOVERY_KEY);
            let _ = keyring.delete(&attrs).await;
        }
        Self::delete_fallback("recovery.key");
    }
}
