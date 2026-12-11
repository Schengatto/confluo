use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

const AUTOSTART_DESKTOP_FILENAME: &str = "it.farnararo.confluo.desktop";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ThemeMode {
    #[default]
    System,
    Light,
    Dark,
}

impl ThemeMode {
    pub const ALL: [ThemeMode; 3] = [ThemeMode::System, ThemeMode::Light, ThemeMode::Dark];

    pub fn label(self) -> &'static str {
        match self {
            ThemeMode::System => "Sistema",
            ThemeMode::Light => "Chiaro",
            ThemeMode::Dark => "Scuro",
        }
    }

    pub fn from_index(index: u32) -> Self {
        match index {
            1 => ThemeMode::Light,
            2 => ThemeMode::Dark,
            _ => ThemeMode::System,
        }
    }

    pub fn to_index(self) -> u32 {
        match self {
            ThemeMode::System => 0,
            ThemeMode::Light => 1,
            ThemeMode::Dark => 2,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct UserSettings {
    pub notifications_enabled: bool,
    pub start_on_login: bool,
    pub minimize_to_tray: bool,
    #[serde(default)]
    pub theme_mode: ThemeMode,
    #[serde(default)]
    pub auto_transcribe_audio: bool,
    #[serde(default)]
    pub stt_base_url: String,
}

impl Default for UserSettings {
    fn default() -> Self {
        Self {
            notifications_enabled: true,
            start_on_login: false,
            minimize_to_tray: true,
            theme_mode: ThemeMode::System,
            auto_transcribe_audio: false,
            stt_base_url: String::new(),
        }
    }
}

impl UserSettings {
    /// Returns `$XDG_CONFIG_HOME/confluo/settings.json`.
    pub fn config_path() -> PathBuf {
        let base = dirs::config_dir().unwrap_or_else(|| PathBuf::from("."));
        base.join("confluo").join("settings.json")
    }

    /// Returns `$XDG_CONFIG_HOME/autostart/it.farnararo.confluo.desktop`.
    pub fn autostart_path() -> PathBuf {
        let base = dirs::config_dir().unwrap_or_else(|| PathBuf::from("."));
        base.join("autostart").join(AUTOSTART_DESKTOP_FILENAME)
    }

    pub fn load() -> Self {
        Self::load_from(&Self::config_path())
    }

    pub fn load_from(path: &Path) -> Self {
        match fs::read_to_string(path) {
            Ok(raw) => serde_json::from_str(&raw).unwrap_or_default(),
            Err(_) => Self::default(),
        }
    }

    /// Atomically persists settings via a temporary file + rename.
    pub fn save(&self) -> io::Result<()> {
        self.save_to(&Self::config_path())
    }

    pub fn save_to(&self, path: &Path) -> io::Result<()> {
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)?;
        }
        let json = serde_json::to_string_pretty(self)
            .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
        let tmp_path = path.with_extension("json.tmp");
        fs::write(&tmp_path, json)?;
        fs::rename(&tmp_path, path)?;
        Ok(())
    }

    /// Creates or removes the XDG autostart `.desktop` entry according to `start_on_login`.
    pub fn sync_autostart_entry(&self) -> io::Result<()> {
        self.sync_autostart_entry_at(&Self::autostart_path(), "confluo")
    }

    pub fn sync_autostart_entry_at(&self, path: &Path, exec_cmd: &str) -> io::Result<()> {
        if self.start_on_login {
            if let Some(parent) = path.parent() {
                fs::create_dir_all(parent)?;
            }
            let content = format!(
                "[Desktop Entry]\n\
                 Type=Application\n\
                 Name=Confluo\n\
                 Comment=Unified Matrix and Mautrix bridges desktop client\n\
                 Exec={exec_cmd}\n\
                 Icon=it.farnararo.confluo\n\
                 Terminal=false\n\
                 X-GNOME-Autostart-enabled=true\n"
            );
            fs::write(path, content)?;
        } else if path.exists() {
            fs::remove_file(path)?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn atomic_save_load_and_autostart_toggle() {
        let dir = std::env::temp_dir().join(format!("confluo-settings-test-{}", uuid::Uuid::new_v4()));
        let settings_path = dir.join("settings.json");
        let autostart_path = dir.join("autostart").join(AUTOSTART_DESKTOP_FILENAME);

        let mut settings = UserSettings {
            notifications_enabled: false,
            start_on_login: true,
            minimize_to_tray: false,
            theme_mode: ThemeMode::Light,
            auto_transcribe_audio: true,
            stt_base_url: "http://192.0.2.10:8092".into(),
        };
        settings.save_to(&settings_path).unwrap();
        assert_eq!(UserSettings::load_from(&settings_path), settings);

        // Legacy settings.json without theme_mode must default to System
        fs::write(
            &settings_path,
            r#"{"notifications_enabled":true,"start_on_login":false,"minimize_to_tray":true}"#,
        )
        .unwrap();
        assert_eq!(UserSettings::load_from(&settings_path).theme_mode, ThemeMode::System);

        settings.sync_autostart_entry_at(&autostart_path, "confluo").unwrap();
        assert!(autostart_path.exists());

        settings.start_on_login = false;
        settings.sync_autostart_entry_at(&autostart_path, "confluo").unwrap();
        assert!(!autostart_path.exists());

        let _ = fs::remove_dir_all(&dir);
    }
}
