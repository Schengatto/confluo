use crate::models::BridgeNetwork;
use serde::Deserialize;
use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AccessMode {
    Relay,
    Tailscale,
    Domain,
}

impl AccessMode {
    pub fn as_cli_value(&self) -> &'static str {
        match self {
            AccessMode::Relay => "relay",
            AccessMode::Tailscale => "tailscale",
            AccessMode::Domain => "domain",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SetupTarget {
    LocalDocker { script_path: PathBuf },
    SshRemote { destination: String, remote_script: String },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackendSetupRequest {
    pub target: SetupTarget,
    pub access_mode: AccessMode,
    pub domain: String,
    pub admin_user: String,
    pub admin_password: String,
    pub profiles: Vec<String>,
    pub relay_url: String,
}

#[derive(Debug, Clone, Deserialize, PartialEq, Eq)]
#[serde(tag = "event", rename_all = "snake_case")]
pub enum SetupEvent {
    Step {
        step: u32,
        total: u32,
        id: String,
        message: String,
    },
    Log {
        message: String,
    },
    Ready {
        homeserver: String,
        username: String,
        #[serde(default)]
        admin_password: String,
        #[serde(default)]
        access_mode: String,
        #[serde(default)]
        sliding_sync: bool,
        #[serde(default)]
        push_url: String,
        #[serde(default)]
        pairing_uri: String,
        #[serde(default)]
        relay_trial_expires: String,
    },
    Error {
        message: String,
    },
}

pub fn parse_setup_event_line(line: &str) -> Option<SetupEvent> {
    let trimmed = line.trim();
    if !trimmed.starts_with('{') {
        return None;
    }
    serde_json::from_str::<SetupEvent>(trimmed).ok()
}

pub fn build_setup_argv(req: &BackendSetupRequest) -> (String, Vec<String>) {
    let mut py_args = vec![
        "--non-interactive".to_string(),
        "--json-events".to_string(),
        "--access-mode".to_string(),
        req.access_mode.as_cli_value().to_string(),
        "--admin-user".to_string(),
        if req.admin_user.trim().is_empty() {
            "lorenzo".to_string()
        } else {
            req.admin_user.trim().to_string()
        },
    ];
    if !req.domain.trim().is_empty() {
        py_args.push("--domain".to_string());
        py_args.push(req.domain.trim().to_string());
    }
    if !req.admin_password.is_empty() {
        py_args.push("--admin-password-stdin".to_string());
    }
    if !req.profiles.is_empty() {
        py_args.push("--profiles".to_string());
        py_args.push(req.profiles.join(","));
    }
    if req.access_mode == AccessMode::Relay && !req.relay_url.trim().is_empty() {
        py_args.push("--relay-url".to_string());
        py_args.push(req.relay_url.trim().to_string());
    }

    match &req.target {
        SetupTarget::LocalDocker { script_path } => {
            let mut argv = vec![script_path.to_string_lossy().into_owned()];
            argv.extend(py_args);
            ("python3".to_string(), argv)
        }
        SetupTarget::SshRemote {
            destination,
            remote_script,
        } => {
            let script_arg = if let Some(rest) = remote_script.strip_prefix("~/") {
                format!("\"$HOME/\"{}", shell_quote(rest))
            } else {
                shell_quote(remote_script)
            };
            let mut remote_parts = vec!["python3".to_string(), script_arg];
            remote_parts.extend(py_args.into_iter().map(|a| shell_quote(&a)));
            (
                "ssh".to_string(),
                vec![
                    "-o".to_string(),
                    "BatchMode=yes".to_string(),
                    "--".to_string(),
                    destination.trim().to_string(),
                    remote_parts.join(" "),
                ],
            )
        }
    }
}

fn shell_quote(s: &str) -> String {
    format!("'{}'", s.replace('\'', "'\"'\"'"))
}

pub fn locate_local_setup_script() -> Option<PathBuf> {
    let candidates = [
        PathBuf::from("backend/confluo_setup.py"),
        PathBuf::from("../backend/confluo_setup.py"),
        PathBuf::from("/usr/share/confluo/backend/confluo_setup.py"),
    ];
    for c in candidates {
        if c.is_file() {
            return Some(c);
        }
    }
    None
}

pub fn docker_profile_for(network: BridgeNetwork) -> Option<&'static str> {
    match network {
        BridgeNetwork::WhatsApp => Some("whatsapp"),
        BridgeNetwork::Telegram => Some("telegram"),
        BridgeNetwork::Signal => Some("signal"),
        BridgeNetwork::Messenger => Some("meta"),
        BridgeNetwork::Instagram => Some("instagram"),
        BridgeNetwork::Discord => Some("discord"),
        BridgeNetwork::LinkedIn => Some("linkedin"),
        BridgeNetwork::GoogleMessages => Some("gmessages"),
        BridgeNetwork::Slack => Some("slack"),
        BridgeNetwork::Subito
        | BridgeNetwork::Vinted
        | BridgeNetwork::Ebay
        | BridgeNetwork::Wallapop
        | BridgeNetwork::Airbnb => Some("custom"),
        BridgeNetwork::Claude
        | BridgeNetwork::ChatGpt
        | BridgeNetwork::Grok
        | BridgeNetwork::Muse => Some("ai"),
        _ => None,
    }
}

pub fn is_local_backend_configured(script_path: &Path) -> bool {
    let Some(dir) = script_path.parent() else {
        return false;
    };
    dir.join(".env").is_file() && dir.join("data").join("synapse").join("homeserver.yaml").is_file()
}

pub fn build_add_profile_argv(target: &SetupTarget, profile: &str) -> (String, Vec<String>) {
    build_add_profile_argv_with_telegram(target, profile, None, None)
}

pub fn build_add_profile_argv_with_telegram(
    target: &SetupTarget,
    profile: &str,
    telegram_api_id: Option<&str>,
    telegram_api_hash: Option<&str>,
) -> (String, Vec<String>) {
    let mut py_args = vec![
        "--add-profile".to_string(),
        profile.trim().to_ascii_lowercase(),
        "--json-events".to_string(),
    ];
    if let Some(id) = telegram_api_id.map(str::trim).filter(|s| !s.is_empty()) {
        py_args.push("--telegram-api-id".to_string());
        py_args.push(id.to_string());
    }
    if let Some(hash) = telegram_api_hash.map(str::trim).filter(|s| !s.is_empty()) {
        py_args.push("--telegram-api-hash".to_string());
        py_args.push(hash.to_string());
    }
    match target {
        SetupTarget::LocalDocker { script_path } => {
            let mut argv = vec![script_path.to_string_lossy().into_owned()];
            argv.extend(py_args);
            ("python3".to_string(), argv)
        }
        SetupTarget::SshRemote {
            destination,
            remote_script,
        } => {
            let script_arg = if let Some(rest) = remote_script.strip_prefix("~/") {
                format!("\"$HOME/\"{}", shell_quote(rest))
            } else {
                shell_quote(remote_script)
            };
            let mut remote_parts = vec!["python3".to_string(), script_arg];
            remote_parts.extend(py_args.into_iter().map(|a| shell_quote(&a)));
            (
                "ssh".to_string(),
                vec![
                    "-o".to_string(),
                    "BatchMode=yes".to_string(),
                    "--".to_string(),
                    destination.trim().to_string(),
                    remote_parts.join(" "),
                ],
            )
        }
    }
}

pub async fn run_backend_setup<F>(req: &BackendSetupRequest, on_event: F) -> Result<(), String>
where
    F: FnMut(SetupEvent) + Send + 'static,
{
    let (program, argv) = build_setup_argv(req);
    let stdin_payload = if req.admin_password.is_empty() {
        None
    } else {
        Some(format!("{}\n", req.admin_password))
    };
    run_setup_command(program, argv, stdin_payload, on_event).await
}

pub const MIN_ADMIN_PASSWORD_LEN: usize = 8;

pub fn validate_admin_password(password: &str, confirm: &str) -> Result<(), &'static str> {
    if password.is_empty() {
        return Err("Inserisci una password admin.");
    }
    if password.chars().count() < MIN_ADMIN_PASSWORD_LEN {
        return Err("La password deve avere almeno 8 caratteri.");
    }
    if confirm.is_empty() {
        return Err("Conferma la password admin.");
    }
    if password != confirm {
        return Err("Le password non coincidono.");
    }
    Ok(())
}

pub fn build_reset_password_argv(
    target: &SetupTarget,
    username: &str,
) -> (String, Vec<String>) {
    let py_args = vec![
        "--reset-password".to_string(),
        "--admin-user".to_string(),
        username.trim().to_string(),
        "--admin-password-stdin".to_string(),
        "--json-events".to_string(),
    ];
    match target {
        SetupTarget::LocalDocker { script_path } => {
            let mut argv = vec![script_path.to_string_lossy().into_owned()];
            argv.extend(py_args);
            ("python3".to_string(), argv)
        }
        SetupTarget::SshRemote {
            destination,
            remote_script,
        } => {
            let script_arg = if let Some(rest) = remote_script.strip_prefix("~/") {
                format!("\"$HOME/\"{}", shell_quote(rest))
            } else {
                shell_quote(remote_script)
            };
            let mut remote_parts = vec!["python3".to_string(), script_arg];
            remote_parts.extend(py_args.into_iter().map(|a| shell_quote(&a)));
            (
                "ssh".to_string(),
                vec![
                    "-o".to_string(),
                    "BatchMode=yes".to_string(),
                    "--".to_string(),
                    destination.trim().to_string(),
                    remote_parts.join(" "),
                ],
            )
        }
    }
}

pub async fn run_reset_password<F>(
    target: &SetupTarget,
    username: &str,
    new_password: &str,
    on_event: F,
) -> Result<(), String>
where
    F: FnMut(SetupEvent) + Send + 'static,
{
    let (program, argv) = build_reset_password_argv(target, username);
    run_setup_command(program, argv, Some(format!("{new_password}\n")), on_event).await
}

pub fn validate_telegram_credentials(
    api_id: &str,
    api_hash: &str,
) -> Result<(String, String), &'static str> {
    let id = api_id.trim();
    let hash = api_hash.trim();
    if id.is_empty() {
        return Err("Inserisci l'App api_id ottenuto da my.telegram.org/apps.");
    }
    if !id.chars().all(|c| c.is_ascii_digit()) {
        return Err("L'App api_id deve contenere solo cifre.");
    }
    if hash.is_empty() {
        return Err("Inserisci l'App api_hash ottenuto da my.telegram.org/apps.");
    }
    if hash.chars().any(char::is_whitespace) {
        return Err("L'App api_hash non deve contenere spazi.");
    }
    Ok((id.to_string(), hash.to_string()))
}

pub async fn run_add_profile<F>(
    target: &SetupTarget,
    profile: &str,
    on_event: F,
) -> Result<(), String>
where
    F: FnMut(SetupEvent) + Send + 'static,
{
    run_add_profile_with_telegram(target, profile, None, None, on_event).await
}

pub async fn run_add_profile_with_telegram<F>(
    target: &SetupTarget,
    profile: &str,
    telegram_api_id: Option<&str>,
    telegram_api_hash: Option<&str>,
    on_event: F,
) -> Result<(), String>
where
    F: FnMut(SetupEvent) + Send + 'static,
{
    let (program, argv) =
        build_add_profile_argv_with_telegram(target, profile, telegram_api_id, telegram_api_hash);
    run_setup_command(program, argv, None, on_event).await
}

async fn run_setup_command<F>(
    program: String,
    argv: Vec<String>,
    stdin_payload: Option<String>,
    mut on_event: F,
) -> Result<(), String>
where
    F: FnMut(SetupEvent) + Send + 'static,
{
    tokio::task::spawn_blocking(move || {
        let mut cmd = Command::new(&program);
        cmd.args(&argv)
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());
        if stdin_payload.is_some() {
            cmd.stdin(Stdio::piped());
        }
        let mut child = cmd
            .spawn()
            .map_err(|e| format!("Impossibile avviare {program}: {e}"))?;

        if let Some(payload) = stdin_payload {
            if let Some(mut stdin) = child.stdin.take() {
                let _ = stdin.write_all(payload.as_bytes());
            }
        }

        let stdout = child
            .stdout
            .take()
            .ok_or_else(|| "stdout non disponibile".to_string())?;
        let stderr_handle = child.stderr.take().map(|stderr| {
            std::thread::spawn(move || {
                let mut err_buf = String::new();
                for line in BufReader::new(stderr).lines().map_while(Result::ok) {
                    if !err_buf.is_empty() {
                        err_buf.push('\n');
                    }
                    err_buf.push_str(&line);
                }
                err_buf
            })
        });
        let reader = BufReader::new(stdout);

        for line in reader.lines().map_while(Result::ok) {
            if let Some(ev) = parse_setup_event_line(&line) {
                on_event(ev);
            } else if !line.trim().is_empty() {
                on_event(SetupEvent::Log { message: line });
            }
        }

        let stderr_text = stderr_handle
            .and_then(|h| h.join().ok())
            .unwrap_or_default();
        let status = child
            .wait()
            .map_err(|e| format!("Errore attesa processo setup: {e}"))?;
        if !status.success() {
            if !stderr_text.trim().is_empty() {
                return Err(stderr_text.trim().to_string());
            }
            return Err(format!("Setup terminato con codice {:?}", status.code()));
        }
        Ok(())
    })
    .await
    .map_err(|e| format!("Errore task setup: {e}"))?
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builds_local_relay_command() {
        let req = BackendSetupRequest {
            target: SetupTarget::LocalDocker {
                script_path: PathBuf::from("/opt/confluo/backend/confluo_setup.py"),
            },
            access_mode: AccessMode::Relay,
            domain: String::new(),
            admin_user: "lorenzo".into(),
            admin_password: "secret".into(),
            profiles: vec!["whatsapp".into(), "push".into()],
            relay_url: "https://relay.confluo.app".into(),
        };
        let (bin, argv) = build_setup_argv(&req);
        assert_eq!(bin, "python3");
        assert!(argv.contains(&"--json-events".to_string()));
        assert!(argv.contains(&"relay".to_string()));
        assert!(argv.contains(&"whatsapp,push".to_string()));
    }

    #[test]
    fn builds_ssh_remote_command() {
        let req = BackendSetupRequest {
            target: SetupTarget::SshRemote {
                destination: "user@192.168.1.10".into(),
                remote_script: "~/confluo/backend/confluo_setup.py".into(),
            },
            access_mode: AccessMode::Tailscale,
            domain: "nas.tail1.ts.net".into(),
            admin_user: "admin".into(),
            admin_password: String::new(),
            profiles: vec![],
            relay_url: String::new(),
        };
        let (bin, argv) = build_setup_argv(&req);
        assert_eq!(bin, "ssh");
        assert_eq!(argv[2], "--");
        assert_eq!(argv[3], "user@192.168.1.10");
        assert!(argv[4].contains("'--access-mode' 'tailscale'"));
        assert!(argv[4].contains("\"$HOME/\"'confluo/backend/confluo_setup.py'"));
    }

    #[test]
    fn validates_admin_password_and_confirm() {
        assert!(validate_admin_password("", "").is_err());
        assert!(validate_admin_password("short77", "short77").is_err());
        assert!(validate_admin_password("StrongPass1", "").is_err());
        assert!(validate_admin_password("StrongPass1", "Different1").is_err());
        assert!(validate_admin_password("StrongPass1", "StrongPass1").is_ok());
    }

    #[test]
    fn builds_reset_password_argv_for_local_and_ssh() {
        let local = SetupTarget::LocalDocker {
            script_path: PathBuf::from("/opt/confluo/backend/confluo_setup.py"),
        };
        let (bin, argv) = build_reset_password_argv(&local, "lorenzo");
        assert_eq!(bin, "python3");
        assert!(argv.contains(&"--reset-password".to_string()));
        assert!(argv.contains(&"lorenzo".to_string()));
        assert!(argv.contains(&"--admin-password-stdin".to_string()));
        assert!(argv.contains(&"--json-events".to_string()));

        let ssh = SetupTarget::SshRemote {
            destination: "user@server".into(),
            remote_script: "~/confluo/backend/confluo_setup.py".into(),
        };
        let (ssh_bin, ssh_argv) = build_reset_password_argv(&ssh, "lorenzo");
        assert_eq!(ssh_bin, "ssh");
        let remote_cmd = ssh_argv.last().unwrap();
        assert!(remote_cmd.contains("--reset-password"));
        assert!(remote_cmd.contains("--admin-password-stdin"));
    }

    #[test]
    fn parses_ndjson_events() {
        let step = parse_setup_event_line(
            r#"{"event":"step","step":2,"total":5,"id":"synapse","message":"Config"}"#,
        );
        assert!(matches!(step, Some(SetupEvent::Step { step: 2, total: 5, .. })));

        let ready = parse_setup_event_line(
            r#"{"event":"ready","homeserver":"https://u-1.relay.confluo.app","username":"lorenzo","pairing_uri":"confluo://pair?v=1&hs=https%3A%2F%2Fu-1.relay.confluo.app&u=lorenzo"}"#,
        );
        assert!(matches!(ready, Some(SetupEvent::Ready { .. })));
    }

    #[test]
    fn maps_docker_profiles_and_builds_add_profile_argv() {
        assert_eq!(docker_profile_for(BridgeNetwork::WhatsApp), Some("whatsapp"));
        assert_eq!(docker_profile_for(BridgeNetwork::Messenger), Some("meta"));
        assert_eq!(docker_profile_for(BridgeNetwork::Subito), Some("custom"));
        assert_eq!(docker_profile_for(BridgeNetwork::Claude), Some("ai"));
        assert_eq!(docker_profile_for(BridgeNetwork::Matrix), None);

        let local = build_add_profile_argv(
            &SetupTarget::LocalDocker {
                script_path: PathBuf::from("/opt/confluo/backend/confluo_setup.py"),
            },
            "signal",
        );
        assert_eq!(local.0, "python3");
        assert!(local.1.contains(&"--add-profile".to_string()));
        assert!(local.1.contains(&"signal".to_string()));

        let ssh = build_add_profile_argv(
            &SetupTarget::SshRemote {
                destination: "user@nas".into(),
                remote_script: "~/confluo/backend/confluo_setup.py".into(),
            },
            "instagram",
        );
        assert_eq!(ssh.0, "ssh");
        assert!(ssh.1[4].contains("'--add-profile' 'instagram'"));

        let tg = build_add_profile_argv_with_telegram(
            &SetupTarget::LocalDocker {
                script_path: PathBuf::from("/opt/confluo/backend/confluo_setup.py"),
            },
            "telegram",
            Some("123456"),
            Some("abcdef1234"),
        );
        assert!(tg.1.contains(&"--telegram-api-id".to_string()));
        assert!(tg.1.contains(&"123456".to_string()));
        assert!(tg.1.contains(&"--telegram-api-hash".to_string()));
        assert!(tg.1.contains(&"abcdef1234".to_string()));
    }

    #[test]
    fn validates_telegram_api_credentials() {
        assert!(validate_telegram_credentials("", "abc").is_err());
        assert!(validate_telegram_credentials("12a4", "abc").is_err());
        assert!(validate_telegram_credentials("12345", "").is_err());
        assert!(validate_telegram_credentials("12345", "ab cd").is_err());
        assert_eq!(
            validate_telegram_credentials(" 12345 ", " deadbeef ").unwrap(),
            ("12345".to_string(), "deadbeef".to_string())
        );
    }
}
