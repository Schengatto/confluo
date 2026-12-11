pub mod detector;
pub mod matrix;
pub mod models;
pub mod pairing;
pub mod policy;
pub mod recovery;
pub mod settings;
pub mod setup;
pub mod source_wizard;
pub mod stt;

pub use detector::BridgeNetworkDetector;
pub use matrix::{MatrixError, MatrixHttpClient, MatrixSession, SyncBatch};
pub use models::{
    BridgeCategory, BridgeNetwork, BridgeStatus, ChatMessage, ChatRoomSummary, InboxTab,
    MessageKind, ReactionCount, SendStatus, SessionCredentials, SyncStatus, UserSearchHit,
};
pub use pairing::{
    build_pairing_uri, build_pairing_uri_at, parse_pairing_uri, parse_pairing_uri_at,
    PairingError, PairingPayload, DEFAULT_PAIRING_TTL_SECS,
};
pub use policy::{UrlParts, WebViewHostPolicy};
pub use recovery::{format_recovery_key, validate_recovery_key, RecoveryKeyError};
pub use settings::{ThemeMode, UserSettings};
pub use setup::{
    build_add_profile_argv, build_add_profile_argv_with_telegram, build_reset_password_argv,
    build_setup_argv, docker_profile_for, is_local_backend_configured, locate_local_setup_script,
    parse_setup_event_line, run_add_profile, run_add_profile_with_telegram, run_backend_setup,
    run_reset_password, validate_admin_password, validate_telegram_credentials, AccessMode,
    BackendSetupRequest, SetupEvent, SetupTarget, MIN_ADMIN_PASSWORD_LEN,
};
pub use source_wizard::{
    bridge_command_prefix, classify_bot_message, compose_phone_number,
    desktop_immediate_start_command, extract_connected_account_label, extract_pairing_code,
    parse_bridge_logins, parse_prompt, supports_qr_and_phone, supports_web_login,
    LogoutLoginEntry, WizardPrompt, WizardReplyAction, COMMON_DIAL_CODES,
};
pub use stt::{resolve_stt_base_url, SttClient, SttError};
