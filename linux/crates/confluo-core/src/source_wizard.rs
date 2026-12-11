use crate::models::{BridgeNetwork, ChatMessage, MessageKind};

/// Common international dialing prefixes for phone-based login flows.
pub const COMMON_DIAL_CODES: &[(&str, &str, &str)] = &[
    ("IT", "Italia", "+39"),
    ("CH", "Svizzera", "+41"),
    ("FR", "Francia", "+33"),
    ("DE", "Germania", "+49"),
    ("ES", "Spagna", "+34"),
    ("GB", "Regno Unito", "+44"),
    ("US", "Stati Uniti", "+1"),
    ("AT", "Austria", "+43"),
    ("BE", "Belgio", "+32"),
    ("NL", "Paesi Bassi", "+31"),
    ("PT", "Portogallo", "+351"),
    ("PL", "Polonia", "+48"),
    ("RO", "Romania", "+40"),
    ("GR", "Grecia", "+30"),
    ("BR", "Brasile", "+55"),
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LogoutLoginEntry {
    pub id: String,
    pub label: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum WizardPrompt {
    PairingCode {
        code: String,
        instruction: String,
    },
    PhoneInput {
        instruction: String,
    },
    VerificationCode {
        instruction: String,
        field_label: String,
    },
    EmailOrUsername {
        instruction: String,
    },
    Password {
        instruction: String,
        is_two_factor: bool,
    },
    BrowserFallbackChoice,
    MessengerFlowChoice {
        options: Vec<String>,
    },
    WebLogin {
        authorize_url: Option<String>,
        prefer_messenger_domain: bool,
    },
    GenericInput {
        instruction: String,
        field_label: String,
    },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum WizardReplyAction {
    Ignore,
    ManagementRoomReady,
    NeedsManagementRoom,
    CancelConfirmed,
    OngoingLogin { cancel_command: String },
    LoginSuccess { account_label: Option<String> },
    LogoutSuccess,
    SelectLogoutLogin { logins: Vec<LogoutLoginEntry> },
    ShowQr { mxc_url: String },
    Prompt(WizardPrompt),
}

pub fn supports_qr_and_phone(network: BridgeNetwork) -> bool {
    matches!(
        network,
        BridgeNetwork::WhatsApp
            | BridgeNetwork::Telegram
            | BridgeNetwork::Signal
            | BridgeNetwork::GoogleMessages
    )
}

pub fn supports_web_login(network: BridgeNetwork) -> bool {
    matches!(
        network,
        BridgeNetwork::LinkedIn
            | BridgeNetwork::Messenger
            | BridgeNetwork::Ebay
            | BridgeNetwork::Subito
            | BridgeNetwork::Vinted
            | BridgeNetwork::Airbnb
            | BridgeNetwork::Wallapop
    )
}

pub fn bridge_command_prefix(network: BridgeNetwork) -> Option<&'static str> {
    match network {
        BridgeNetwork::WhatsApp => Some("!wa"),
        BridgeNetwork::Telegram => Some("!tg"),
        BridgeNetwork::Signal => Some("!signal"),
        BridgeNetwork::Messenger => Some("!meta"),
        BridgeNetwork::Instagram => Some("!ig"),
        BridgeNetwork::GoogleMessages => Some("!gm"),
        BridgeNetwork::Discord => Some("!discord"),
        BridgeNetwork::Slack => Some("!slack"),
        BridgeNetwork::LinkedIn => Some("!linkedin"),
        BridgeNetwork::Subito => Some("!subito"),
        BridgeNetwork::Vinted => Some("!vinted"),
        BridgeNetwork::Ebay => Some("!ebay"),
        BridgeNetwork::Airbnb => Some("!airbnb"),
        BridgeNetwork::Wallapop => Some("!wallapop"),
        _ => None,
    }
}

/// Immediate login command for desktop ergonomics:
/// - QR-capable messaging apps start straight into QR (with a 1-click toggle to phone)
/// - Single-method sources start immediately without an extra chooser screen
/// - Instagram lets the user choose between credentials and alternative login
pub fn desktop_immediate_start_command(network: BridgeNetwork) -> Option<&'static str> {
    match network {
        BridgeNetwork::WhatsApp
        | BridgeNetwork::Telegram
        | BridgeNetwork::Signal
        | BridgeNetwork::GoogleMessages => Some("login qr"),
        BridgeNetwork::Instagram => None,
        BridgeNetwork::LinkedIn => Some("login cookies"),
        _ => Some("login"),
    }
}

pub fn compose_phone_number(dial_code: &str, raw_input: &str) -> String {
    let trimmed = raw_input.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    if trimmed.starts_with('+') {
        let digits: String = trimmed.chars().filter(|c| c.is_ascii_digit()).collect();
        return if digits.is_empty() {
            String::new()
        } else {
            format!("+{digits}")
        };
    }
    if let Some(rest) = trimmed.strip_prefix("00") {
        let digits: String = rest.chars().filter(|c| c.is_ascii_digit()).collect();
        return if digits.is_empty() {
            String::new()
        } else {
            format!("+{digits}")
        };
    }
    let digits: String = trimmed.chars().filter(|c| c.is_ascii_digit()).collect();
    if digits.is_empty() {
        return String::new();
    }
    let prefix = dial_code.trim();
    if prefix.starts_with('+') {
        format!("{prefix}{digits}")
    } else {
        format!("+{prefix}{digits}")
    }
}

pub fn extract_pairing_code(message: &str) -> Option<String> {
    if message.trim().is_empty() {
        return None;
    }
    // 1. Hyphenated 4-4 alphanumeric code (e.g. ABCD-1234, WhatsApp pairing code)
    for token in message.split(|c: char| !c.is_ascii_alphanumeric() && c != '-') {
        let clean = token.trim_matches('-');
        if clean.len() == 9 {
            let bytes = clean.as_bytes();
            if bytes[4] == b'-'
                && bytes[..4]
                    .iter()
                    .all(|b| b.is_ascii_uppercase() || b.is_ascii_digit())
                && bytes[5..]
                    .iter()
                    .all(|b| b.is_ascii_uppercase() || b.is_ascii_digit())
            {
                return Some(clean.to_string());
            }
        }
    }

    // 2. Backtick-quoted token that is not a command or room id
    let ignored = [
        "login",
        "login-qr",
        "login_qr",
        "cancel",
        "logout",
        "list-logins",
    ];
    let mut rest = message;
    while let Some(start) = rest.find('`') {
        let after = &rest[start + 1..];
        let Some(end) = after.find('`') else { break };
        let candidate = after[..end].trim();
        let lower = candidate.to_lowercase();
        if (6..=32).contains(&candidate.len())
            && !candidate.starts_with('!')
            && !ignored.contains(&lower.as_str())
            && candidate
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
        {
            return Some(candidate.to_string());
        }
        rest = &after[end + 1..];
    }

    None
}

pub fn extract_connected_account_label(message: &str) -> Option<String> {
    let lower = message.to_lowercase();
    let idx = lower.find("logged in as ")?;
    let tail = &message[idx + "logged in as ".len()..];
    let line = tail.lines().next().unwrap_or(tail);
    let before_paren = line.split('(').next().unwrap_or(line);
    let cleaned = before_paren
        .trim()
        .trim_end_matches(['.', '!', ',', ';'])
        .trim();
    if cleaned.is_empty() || cleaned.len() > 64 || cleaned.starts_with('@') {
        None
    } else {
        Some(cleaned.to_string())
    }
}

pub fn parse_bridge_logins(message: &str) -> Vec<LogoutLoginEntry> {
    let mut entries = Vec::new();
    for line in message.lines() {
        let trimmed = line.trim().trim_start_matches(['*', '-', '•', ' ']);
        if let Some(start) = trimmed.find('`') {
            let after = &trimmed[start + 1..];
            if let Some(end) = after.find('`') {
                let id = after[..end].trim();
                if !id.is_empty() && !id.contains(' ') {
                    let rest = after[end + 1..]
                        .trim()
                        .trim_start_matches(['(', ':', '-', ' '])
                        .trim_end_matches(')')
                        .trim();
                    let label = if rest.is_empty() {
                        id.to_string()
                    } else {
                        rest.to_string()
                    };
                    entries.push(LogoutLoginEntry {
                        id: id.to_string(),
                        label,
                    });
                }
            }
        }
    }
    entries
}

pub fn is_phone_prompt(lower: &str) -> bool {
    lower.contains("phone number")
        || lower.contains("numero di telefono")
        || lower.contains("international format")
        || lower.contains("e.164")
}

pub fn is_password_prompt(lower: &str) -> bool {
    lower.contains("password") || lower.contains("2fa") || lower.contains("two-factor")
}

pub fn is_verification_code_prompt(lower: &str) -> bool {
    lower.contains("verification code")
        || lower.contains("login code")
        || lower.contains("enter the code")
        || lower.contains("codice di verifica")
        || lower.contains("otp")
        || lower.contains("2fa code")
}

pub fn parse_prompt(network: BridgeNetwork, raw_message: &str) -> WizardPrompt {
    let text = raw_message.trim();
    let lower = text.to_lowercase();

    if lower.contains("continue in browser") {
        return WizardPrompt::BrowserFallbackChoice;
    }

    if network == BridgeNetwork::Messenger && lower.contains("specify a login flow") {
        let mut options = Vec::new();
        if lower.contains("facebook") {
            options.push("facebook".to_string());
        }
        if lower.contains("messenger") {
            options.push("messenger".to_string());
        }
        if !options.is_empty() {
            return WizardPrompt::MessengerFlowChoice { options };
        }
    }

    if network == BridgeNetwork::Ebay {
        if let Some(url) = extract_ebay_auth_url(text) {
            return WizardPrompt::WebLogin {
                authorize_url: Some(url),
                prefer_messenger_domain: false,
            };
        }
    }

    let is_cookie_prompt = !lower.contains("specify a login flow")
        && (lower.contains("cookie")
            || lower.contains("li_at")
            || lower.contains("jsessionid")
            || lower.contains("curl")
            || lower.contains("json"));

    if is_cookie_prompt && supports_web_login(network) {
        return WizardPrompt::WebLogin {
            authorize_url: None,
            prefer_messenger_domain: lower.contains("messenger.com"),
        };
    }

    if let Some(code) = extract_pairing_code(text) {
        let instruction = match network {
            BridgeNetwork::WhatsApp => {
                "Apri WhatsApp sul telefono → Dispositivi collegati → Collega un dispositivo → tocca «Collega con numero di telefono» e inserisci questo codice.".to_string()
            }
            BridgeNetwork::Signal => {
                "Apri Signal sul telefono → Impostazioni → Dispositivi collegati e inserisci questo codice.".to_string()
            }
            _ => format!(
                "Apri {} sul telefono e inserisci questo codice per completare il collegamento.",
                network.display_name()
            ),
        };
        return WizardPrompt::PairingCode { code, instruction };
    }

    if !is_cookie_prompt && (lower.contains("email") || lower.contains("username")) {
        return WizardPrompt::EmailOrUsername {
            instruction: format!(
                "Inserisci l'email o il nome utente del tuo account {}.",
                network.display_name()
            ),
        };
    }

    if !is_cookie_prompt && is_phone_prompt(&lower) {
        return WizardPrompt::PhoneInput {
            instruction: format!(
                "Inserisci il numero di telefono associato al tuo account {}.",
                network.display_name()
            ),
        };
    }

    if !is_cookie_prompt && is_password_prompt(&lower) {
        let is_two_factor = lower.contains("2fa") || lower.contains("two-factor");
        let instruction = if is_two_factor {
            format!(
                "Inserisci la password di verifica in due passaggi (2FA) del tuo account {}.",
                network.display_name()
            )
        } else {
            format!(
                "Inserisci la password del tuo account {}.",
                network.display_name()
            )
        };
        return WizardPrompt::Password {
            instruction,
            is_two_factor,
        };
    }

    if !is_cookie_prompt && is_verification_code_prompt(&lower) {
        let (instruction, field_label) = if network == BridgeNetwork::Telegram {
            (
                "Apri Telegram sul telefono: troverai un messaggio di servizio con il codice di accesso. Inseriscilo qui sotto.".to_string(),
                "Codice Telegram".to_string(),
            )
        } else {
            (
                format!(
                    "Inserisci il codice di verifica che hai ricevuto da {}.",
                    network.display_name()
                ),
                "Codice di verifica".to_string(),
            )
        };
        return WizardPrompt::VerificationCode {
            instruction,
            field_label,
        };
    }

    if matches!(network, BridgeNetwork::LinkedIn | BridgeNetwork::Messenger) {
        return WizardPrompt::WebLogin {
            authorize_url: None,
            prefer_messenger_domain: lower.contains("messenger.com"),
        };
    }

    WizardPrompt::GenericInput {
        instruction: format!(
            "Inserisci il dato richiesto per completare l'accesso a {}.",
            network.display_name()
        ),
        field_label: "Codice o token di accesso".to_string(),
    }
}

pub fn classify_bot_message(
    network: BridgeNetwork,
    msg: &ChatMessage,
    last_command: Option<&str>,
    awaiting_management_room: bool,
    awaiting_cancel: bool,
) -> WizardReplyAction {
    if msg.is_own {
        return WizardReplyAction::Ignore;
    }
    let body_trimmed = msg.body.trim();
    let lower = body_trimmed.to_lowercase();
    if lower.starts_with("hello, i'm a ") {
        return WizardReplyAction::Ignore;
    }

    if awaiting_management_room {
        if lower.contains("management room updated")
            || (lower.contains("management room") && !lower.contains("not your management room"))
        {
            return WizardReplyAction::ManagementRoomReady;
        }
        return WizardReplyAction::Ignore;
    }

    if lower.contains("not your management room") {
        return WizardReplyAction::NeedsManagementRoom;
    }

    if awaiting_cancel {
        if lower.contains("cancelled")
            || lower.contains("canceled")
            || lower.contains("no login")
            || lower.contains("no ongoing")
            || lower.contains("aborted")
        {
            return WizardReplyAction::CancelConfirmed;
        }
        return WizardReplyAction::Ignore;
    }

    if lower.contains("already have a login in progress")
        || lower.contains("login already in progress")
        || lower.contains("another login is already in progress")
    {
        return WizardReplyAction::OngoingLogin {
            cancel_command: "cancel".to_string(),
        };
    }

    let is_logout_cmd = last_command
        .map(|c| c.trim().to_lowercase().starts_with("logout"))
        .unwrap_or(false);
    let is_logout_confirmed = lower.contains("successfully logged out")
        || lower.contains("you have been logged out")
        || lower.contains("logout successful")
        || (is_logout_cmd
            && (lower.contains("logged out")
                || lower.contains("not logged in")
                || lower.contains("no logins")
                || lower.contains("no active logins")
                || lower.contains("don't have any logins")
                || lower.contains("have no logins")
                || lower.contains("deleted login")
                || lower.contains("removed login")
                || lower.contains("scollegat")));
    if is_logout_confirmed {
        return WizardReplyAction::LogoutSuccess;
    }

    if is_logout_cmd && (lower.contains("your logins:") || lower.contains("logout <login id>")) {
        let logins = parse_bridge_logins(body_trimmed);
        if !logins.is_empty() {
            return WizardReplyAction::SelectLogoutLogin { logins };
        }
        return WizardReplyAction::LogoutSuccess;
    }

    if lower.contains("successfully logged in")
        || lower.contains("logged in as")
        || lower.contains("already logged in")
    {
        return WizardReplyAction::LoginSuccess {
            account_label: extract_connected_account_label(body_trimmed),
        };
    }

    if msg.kind == MessageKind::Image {
        if let Some(ref mxc) = msg.media_url {
            if !mxc.is_empty() {
                return WizardReplyAction::ShowQr {
                    mxc_url: mxc.clone(),
                };
            }
        }
    }

    WizardReplyAction::Prompt(parse_prompt(network, body_trimmed))
}

fn extract_ebay_auth_url(text: &str) -> Option<String> {
    for token in text.split_whitespace() {
        let clean = token.trim_end_matches(['.', ',', ';', ')', ']']);
        if clean.starts_with("https://auth.ebay.com/oauth2/authorize?")
            || clean.starts_with("https://auth.sandbox.ebay.com/oauth2/authorize?")
        {
            return Some(clean.to_string());
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::SendStatus;

    fn bot_msg(body: &str) -> ChatMessage {
        ChatMessage {
            id: "$ev1".into(),
            event_id: Some("$ev1".into()),
            sender_id: "@whatsappbot:example.com".into(),
            sender_name: "WhatsApp".into(),
            sender_avatar_url: None,
            is_own: false,
            timestamp_ms: 1000,
            body: body.into(),
            kind: MessageKind::Text,
            media_url: None,
            mime_type: None,
            filename: None,
            reply_to_event_id: None,
            reply_to_body: None,
            reply_to_sender: None,
            reactions: vec![],
            send_status: SendStatus::Sent,
            is_edited: false,
            room_id: "!room:example.com".into(),
            network: Some(BridgeNetwork::WhatsApp),
        }
    }

    #[test]
    fn extracts_whatsapp_pairing_code() {
        let p = parse_prompt(
            BridgeNetwork::WhatsApp,
            "Enter pairing code ABCD-1234 on your phone",
        );
        assert!(matches!(p, WizardPrompt::PairingCode { code, .. } if code == "ABCD-1234"));
    }

    #[test]
    fn parses_qr_image_message() {
        let mut msg = bot_msg("Scan QR");
        msg.kind = MessageKind::Image;
        msg.media_url = Some("mxc://example.com/qr123".into());
        let action = classify_bot_message(
            BridgeNetwork::WhatsApp,
            &msg,
            Some("login qr"),
            false,
            false,
        );
        assert_eq!(
            action,
            WizardReplyAction::ShowQr {
                mxc_url: "mxc://example.com/qr123".into()
            }
        );
    }

    #[test]
    fn classifies_login_success_and_extracts_account() {
        let msg = bot_msg("Successfully logged in as +393331234567!");
        let action = classify_bot_message(
            BridgeNetwork::WhatsApp,
            &msg,
            Some("login qr"),
            false,
            false,
        );
        assert_eq!(
            action,
            WizardReplyAction::LoginSuccess {
                account_label: Some("+393331234567".into())
            }
        );
    }

    #[test]
    fn classifies_management_room_retry() {
        let msg = bot_msg("This is not your management room.");
        let action = classify_bot_message(
            BridgeNetwork::Telegram,
            &msg,
            Some("login qr"),
            false,
            false,
        );
        assert_eq!(action, WizardReplyAction::NeedsManagementRoom);
    }

    #[test]
    fn composes_phone_numbers_cleanly() {
        assert_eq!(compose_phone_number("+39", "333 123 4567"), "+393331234567");
        assert_eq!(compose_phone_number("+39", "+41 79 123 45 67"), "+41791234567");
        assert_eq!(compose_phone_number("+39", "0039 333 123"), "+39333123");
    }

    #[test]
    fn parses_logout_login_entries() {
        let logins = parse_bridge_logins("Your logins:\n* `393331234567` (Lorenzo)\n* `393339999999`");
        assert_eq!(logins.len(), 2);
        assert_eq!(logins[0].id, "393331234567");
        assert_eq!(logins[0].label, "Lorenzo");
        assert_eq!(logins[1].id, "393339999999");
    }

    #[test]
    fn classifies_empty_logout_logins_as_logout_success() {
        let msg = bot_msg("Usage: `!wa logout <login ID>`\n\nYour logins:");
        let action = classify_bot_message(
            BridgeNetwork::WhatsApp,
            &msg,
            Some("logout"),
            false,
            false,
        );
        assert_eq!(action, WizardReplyAction::LogoutSuccess);
    }
}
