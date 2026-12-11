use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use confluo_core::{
    BridgeNetwork, ChatMessage, ChatRoomSummary, InboxTab, MatrixHttpClient, SessionCredentials,
    SyncBatch, SyncStatus, UserSearchHit, UserSettings,
};
use tokio::runtime::Runtime;
use tokio::sync::mpsc;

#[derive(Debug, Clone)]
pub struct PendingAttachment {
    pub filename: String,
    pub mime: String,
    pub bytes: Vec<u8>,
}

/// Events delivered from background Tokio tasks to the GTK4 main loop.
#[derive(Debug, Clone)]
pub enum UiEvent {
    LoginSucceeded(SessionCredentials),
    LoginFailed(String),
    SessionRestored(Option<SessionCredentials>),
    SyncStatusChanged(SyncStatus),
    SyncBatchReceived(SyncBatch),
    OlderMessagesLoaded {
        room_id: String,
        messages: Vec<ChatMessage>,
        prev_batch: Option<String>,
    },
    UserSearchResults(Vec<UserSearchHit>),
    RoomOpened(String),
    ErrorToast(String),
    InfoToast(String),
    StageAttachment(PendingAttachment),
    LoggedOut,
}

#[derive(Debug, Clone)]
pub enum ComposerMode {
    Normal,
    Reply {
        event_id: String,
        sender: String,
        preview: String,
    },
    Edit {
        event_id: String,
        original_body: String,
    },
}

pub struct AppData {
    pub credentials: Option<SessionCredentials>,
    pub sync_status: SyncStatus,
    pub rooms: HashMap<String, ChatRoomSummary>,
    pub timelines: HashMap<String, Vec<ChatMessage>>,
    pub prev_batches: HashMap<String, String>,
    pub typing_users: HashMap<String, Vec<String>>,
    pub selected_room_id: Option<String>,
    pub active_tab: InboxTab,
    pub active_network_filter: Option<BridgeNetwork>,
    pub search_query: String,
    pub composer_mode: ComposerMode,
    pub settings: UserSettings,
    pub sync_generation: u64,
}

impl Default for AppData {
    fn default() -> Self {
        Self {
            credentials: None,
            sync_status: SyncStatus::Disconnected,
            rooms: HashMap::new(),
            timelines: HashMap::new(),
            prev_batches: HashMap::new(),
            typing_users: HashMap::new(),
            selected_room_id: None,
            active_tab: InboxTab::Inbox,
            active_network_filter: None,
            search_query: String::new(),
            composer_mode: ComposerMode::Normal,
            settings: UserSettings::load(),
            sync_generation: 0,
        }
    }
}

impl AppData {
    /// Merge an incoming `/sync` delta into the in-memory room & timeline store.
    pub fn apply_sync_batch(&mut self, batch: SyncBatch) -> Vec<(String, String, String)> {
        let mut notifications = Vec::new();
        for incoming in batch.rooms {
            let room_id = incoming.id.clone();
            let prev_unread = self.rooms.get(&room_id).map(|r| r.unread_count).unwrap_or(0);
            if let Some(existing) = self.rooms.get_mut(&room_id) {
                if !incoming.display_name.is_empty() && incoming.display_name != room_id {
                    existing.display_name = incoming.display_name.clone();
                }
                if !incoming.last_message.is_empty() {
                    existing.last_message = incoming.last_message.clone();
                }
                if incoming.last_timestamp_ms > existing.last_timestamp_ms {
                    existing.last_timestamp_ms = incoming.last_timestamp_ms;
                }
                existing.unread_count = incoming.unread_count;
                existing.is_encrypted = existing.is_encrypted || incoming.is_encrypted;
                existing.is_pinned = incoming.is_pinned;
                existing.is_low_priority = incoming.is_low_priority;
                if incoming.network != BridgeNetwork::Matrix {
                    existing.network = incoming.network;
                }
                if incoming.avatar_url.is_some() {
                    existing.avatar_url = incoming.avatar_url;
                }
                existing.is_bridge_bot_room = incoming.is_bridge_bot_room;
                existing.is_whatsapp_status = incoming.is_whatsapp_status;
                if !incoming.member_user_ids.is_empty() {
                    existing.member_user_ids = incoming.member_user_ids;
                }
            } else {
                self.rooms.insert(room_id.clone(), incoming);
            }

            if let Some(room) = self.rooms.get(&room_id) {
                if room.unread_count > prev_unread
                    && !room.is_low_priority
                    && !room.is_whatsapp_status
                    && self.selected_room_id.as_deref() != Some(room_id.as_str())
                    && !room.last_message.is_empty()
                {
                    notifications.push((
                        room_id.clone(),
                        room.display_name.clone(),
                        room.last_message.clone(),
                    ));
                }
            }
        }

        for (room_id, mut new_msgs) in batch.timelines {
            let entry = self.timelines.entry(room_id).or_default();
            for msg in new_msgs.drain(..) {
                if let Some(existing) = entry
                    .iter_mut()
                    .find(|m| m.event_id.is_some() && m.event_id == msg.event_id)
                {
                    *existing = msg;
                } else {
                    entry.push(msg);
                }
            }
            entry.sort_by_key(|m| m.timestamp_ms);
        }

        for (room_id, prev) in batch.prev_batches {
            self.prev_batches.entry(room_id).or_insert(prev);
        }

        for (room_id, users) in batch.typing_users {
            self.typing_users.insert(room_id, users);
        }

        notifications
    }
}

#[derive(Clone)]
pub struct AppContext {
    pub runtime: Arc<Runtime>,
    pub matrix: MatrixHttpClient,
    pub data: Arc<Mutex<AppData>>,
    pub tx: mpsc::UnboundedSender<UiEvent>,
}

impl AppContext {
    pub fn new(tx: mpsc::UnboundedSender<UiEvent>) -> Self {
        let runtime = Arc::new(
            tokio::runtime::Builder::new_multi_thread()
                .worker_threads(2)
                .enable_all()
                .build()
                .expect("failed to start tokio runtime"),
        );
        Self {
            runtime,
            matrix: MatrixHttpClient::new(),
            data: Arc::new(Mutex::new(AppData::default())),
            tx,
        }
    }

    pub fn emit(&self, event: UiEvent) {
        let _ = self.tx.send(event);
    }
}
