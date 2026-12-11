use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const OPTIMISTIC_READ_TTL: Duration = Duration::from_secs(15);

#[derive(Debug, Clone, Copy)]
struct OptimisticReadEntry {
    read_at_last_ts_ms: i64,
    read_at_unread_count: u32,
    expires_at: Instant,
}

/// Suppresses stale unread counts from in-flight `/sync` responses while the
/// homeserver processes a read receipt.
#[derive(Debug, Default)]
pub struct OptimisticReadTracker {
    entries: HashMap<String, OptimisticReadEntry>,
}

impl OptimisticReadTracker {
    pub fn mark_read(&mut self, room_id: &str, last_ts_ms: i64, unread_count: u32) {
        self.mark_read_at(room_id, last_ts_ms, unread_count, Instant::now());
    }

    pub fn mark_read_at(
        &mut self,
        room_id: &str,
        last_ts_ms: i64,
        unread_count: u32,
        now: Instant,
    ) {
        let expires_at = now + OPTIMISTIC_READ_TTL;
        if let Some(existing) = self.entries.get(room_id).copied() {
            if now < existing.expires_at && last_ts_ms <= existing.read_at_last_ts_ms {
                self.entries.insert(
                    room_id.to_string(),
                    OptimisticReadEntry {
                        read_at_last_ts_ms: existing.read_at_last_ts_ms,
                        read_at_unread_count: existing.read_at_unread_count.max(unread_count),
                        expires_at,
                    },
                );
                return;
            }
        }
        self.entries.insert(
            room_id.to_string(),
            OptimisticReadEntry {
                read_at_last_ts_ms: last_ts_ms,
                read_at_unread_count: unread_count,
                expires_at,
            },
        );
    }

    pub fn clear(&mut self, room_id: &str) {
        self.entries.remove(room_id);
    }

    pub fn clear_all(&mut self) {
        self.entries.clear();
    }

    pub fn should_suppress_unread(
        &mut self,
        room_id: &str,
        raw_unread_count: u32,
        raw_is_marked_unread: bool,
        last_ts_ms: i64,
    ) -> bool {
        self.should_suppress_unread_at(
            room_id,
            raw_unread_count,
            raw_is_marked_unread,
            last_ts_ms,
            Instant::now(),
        )
    }

    pub fn should_suppress_unread_at(
        &mut self,
        room_id: &str,
        raw_unread_count: u32,
        raw_is_marked_unread: bool,
        last_ts_ms: i64,
        now: Instant,
    ) -> bool {
        let Some(entry) = self.entries.get(room_id).copied() else {
            return false;
        };
        if now >= entry.expires_at
            || (raw_unread_count == 0 && !raw_is_marked_unread)
            || last_ts_ms > entry.read_at_last_ts_ms
            || raw_unread_count > entry.read_at_unread_count
        {
            self.entries.remove(room_id);
            return false;
        }
        true
    }
}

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
    pub optimistic_reads: OptimisticReadTracker,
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
            optimistic_reads: OptimisticReadTracker::default(),
        }
    }
}

impl AppData {
    /// Immediately clears unread state for `room_id` and suppresses stale `/sync` counts.
    pub fn mark_room_read_optimistically(&mut self, room_id: &str) {
        let (last_ts, unread) = self
            .rooms
            .get(room_id)
            .map(|r| (r.last_timestamp_ms, r.unread_count))
            .unwrap_or((0, 0));
        self.optimistic_reads.mark_read(room_id, last_ts, unread);
        if let Some(r) = self.rooms.get_mut(room_id) {
            r.unread_count = 0;
            r.is_marked_unread = false;
        }
    }

    /// Merge an incoming `/sync` delta into the in-memory room & timeline store.
    pub fn apply_sync_batch(&mut self, batch: SyncBatch) -> Vec<(String, String, String)> {
        let mut notifications = Vec::new();
        for mut incoming in batch.rooms {
            let room_id = incoming.id.clone();
            let prev_unread = self.rooms.get(&room_id).map(|r| r.unread_count).unwrap_or(0);
            let existing_ts = self
                .rooms
                .get(&room_id)
                .map(|r| r.last_timestamp_ms)
                .unwrap_or(0);
            let existing_marked = self
                .rooms
                .get(&room_id)
                .map(|r| r.is_marked_unread)
                .unwrap_or(false);
            let effective_ts = incoming.last_timestamp_ms.max(existing_ts);
            let suppress = self.optimistic_reads.should_suppress_unread(
                &room_id,
                incoming.unread_count,
                existing_marked || incoming.is_marked_unread,
                effective_ts,
            );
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
                if suppress {
                    existing.unread_count = 0;
                    existing.is_marked_unread = false;
                } else {
                    existing.unread_count = incoming.unread_count;
                }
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
                if suppress {
                    incoming.unread_count = 0;
                    incoming.is_marked_unread = false;
                }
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn optimistic_read_suppresses_until_confirmed_or_new_activity() {
        let mut tracker = OptimisticReadTracker::default();
        let t0 = Instant::now();

        tracker.mark_read_at("!a", 5_000, 3, t0);
        assert!(tracker.should_suppress_unread_at("!a", 3, false, 5_000, t0));
        assert!(tracker.should_suppress_unread_at("!a", 0, true, 5_000, t0));

        // Second mark_read with 0 preserves baseline unread_count = 3.
        tracker.mark_read_at("!a", 5_000, 0, t0 + Duration::from_secs(1));
        assert!(tracker.should_suppress_unread_at("!a", 3, false, 5_000, t0 + Duration::from_secs(1)));
        assert!(!tracker.should_suppress_unread_at("!a", 4, false, 5_000, t0 + Duration::from_secs(1)));
    }

    #[test]
    fn optimistic_read_stops_on_newer_timestamp_confirmation_or_ttl() {
        let mut tracker = OptimisticReadTracker::default();
        let t0 = Instant::now();

        tracker.mark_read_at("!a", 5_000, 2, t0);
        assert!(!tracker.should_suppress_unread_at("!a", 1, false, 5_001, t0));

        tracker.mark_read_at("!b", 5_000, 2, t0);
        assert!(!tracker.should_suppress_unread_at("!b", 0, false, 5_000, t0));
        assert!(!tracker.should_suppress_unread_at("!b", 1, false, 5_000, t0));

        tracker.mark_read_at("!c", 5_000, 2, t0);
        assert!(!tracker.should_suppress_unread_at("!c", 2, false, 5_000, t0 + OPTIMISTIC_READ_TTL));
    }
}
