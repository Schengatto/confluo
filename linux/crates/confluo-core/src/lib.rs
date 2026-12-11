pub mod detector;
pub mod matrix;
pub mod models;
pub mod pairing;
pub mod policy;
pub mod recovery;
pub mod settings;
pub mod setup;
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
    build_setup_argv, locate_local_setup_script, parse_setup_event_line, run_backend_setup,
    AccessMode, BackendSetupRequest, SetupEvent, SetupTarget,
};
pub use stt::{resolve_stt_base_url, SttClient, SttError};
