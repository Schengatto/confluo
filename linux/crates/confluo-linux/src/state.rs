use std::collections::{BTreeSet, HashMap, HashSet};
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
    BridgeNetwork, BridgeNetworkDetector, ChatMessage, ChatRoomSummary, InboxTab, MatrixHttpClient,
    SessionCredentials, SttClient, SyncBatch, SyncStatus, UserSearchHit, UserSettings,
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
    TranscriptionReady {
        event_id: String,
        text: String,
    },
    TranscriptionFailed {
        event_id: String,
        error: String,
    },
    SourceWizardRoomReady {
        network: BridgeNetwork,
        room_id: String,
    },
    SourceWizardQrReady {
        network: BridgeNetwork,
        bytes: Vec<u8>,
    },
    SourceWizardError {
        network: BridgeNetwork,
        message: String,
    },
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
    pub transcriptions: HashMap<String, String>,
    pub transcribing_events: HashSet<String>,
    pub transcription_errors: HashMap<String, String>,
    pub own_bridge_ghost_ids: HashSet<String>,
    pub confirmed_own_custom_ghosts: HashSet<String>,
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
            transcriptions: HashMap::new(),
            transcribing_events: HashSet::new(),
            transcription_errors: HashMap::new(),
            own_bridge_ghost_ids: HashSet::new(),
            confirmed_own_custom_ghosts: HashSet::new(),
        }
    }
}

impl AppData {
    fn homeserver_domain(&self) -> String {
        self.credentials
            .as_ref()
            .map(|c| c.homeserver_domain().to_string())
            .unwrap_or_default()
    }

    /// Recomputes the user's own bridge ghost IDs from DM rooms and updates `is_own`
    /// retroactively on all cached timeline messages.
    pub fn refresh_own_bridge_ghosts(&mut self) {
        let domain = self.homeserver_domain();
        if domain.is_empty() {
            return;
        }
        let current_user_id = self
            .credentials
            .as_ref()
            .map(|c| c.user_id.as_str())
            .unwrap_or("");

        for msgs in self.timelines.values() {
            for msg in msgs {
                if BridgeNetworkDetector::is_own_custom_bridge_ghost(
                    &msg.sender_id,
                    Some(&msg.sender_name),
                    &domain,
                ) {
                    self.confirmed_own_custom_ghosts
                        .insert(msg.sender_id.clone());
                }
            }
        }

        let mut dm_ghosts_by_network: HashMap<BridgeNetwork, Vec<BTreeSet<String>>> =
            HashMap::new();
        for (room_id, room) in &self.rooms {
            // Direct rooms can hold up to 5 members / 3 non-bot ghosts when a bridge migrates
            // between two own ghost IDs (e.g. WhatsApp phone + LID); keep non-direct rooms tighter
            // so small group chats cannot promote a shared contact as an own ghost.
            let max_joined = if room.is_direct { 5 } else { 4 };
            let max_non_bot = if room.is_direct { 3 } else { 2 };
            if !(2..=max_joined).contains(&room.joined_members_count) {
                continue;
            }
            let mut candidates: HashSet<&str> = HashSet::new();
            for uid in &room.member_user_ids {
                candidates.insert(uid.as_str());
            }
            if let Some(msgs) = self.timelines.get(room_id) {
                for msg in msgs {
                    candidates.insert(msg.sender_id.as_str());
                }
            }
            let non_bot: Vec<&str> = candidates
                .into_iter()
                .filter(|uid| {
                    let localpart = uid
                        .strip_prefix('@')
                        .unwrap_or(uid)
                        .split(':')
                        .next()
                        .unwrap_or("")
                        .to_lowercase();
                    *uid != current_user_id
                        && !BridgeNetworkDetector::is_bridge_bot_user_id(uid, &domain)
                        && localpart != "subito_subito"
                })
                .collect();
            if !(1..=max_non_bot).contains(&non_bot.len()) {
                continue;
            }
            let mut ghosts_by_net: HashMap<BridgeNetwork, BTreeSet<String>> = HashMap::new();
            for uid in non_bot {
                if let Some(net) = BridgeNetworkDetector::detect_bridge_ghost_network(uid, &domain)
                {
                    ghosts_by_net
                        .entry(net)
                        .or_default()
                        .insert(uid.to_string());
                }
            }
            for (net, ghosts) in ghosts_by_net {
                dm_ghosts_by_network.entry(net).or_default().push(ghosts);
            }
        }

        let mut detected = BridgeNetworkDetector::find_own_bridge_ghost_ids(&dm_ghosts_by_network);
        detected.extend(self.confirmed_own_custom_ghosts.iter().cloned());
        self.own_bridge_ghost_ids = detected;

        for msgs in self.timelines.values_mut() {
            for msg in msgs.iter_mut() {
                if !msg.is_own
                    && (self.own_bridge_ghost_ids.contains(&msg.sender_id)
                        || BridgeNetworkDetector::is_own_custom_bridge_ghost(
                            &msg.sender_id,
                            Some(&msg.sender_name),
                            &domain,
                        ))
                {
                    msg.is_own = true;
                }
            }
        }
    }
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
                    for uid in incoming.member_user_ids {
                        if !existing.member_user_ids.contains(&uid) {
                            existing.member_user_ids.push(uid);
                        }
                    }
                }
                if incoming.joined_members_count > 0 {
                    existing.joined_members_count = incoming.joined_members_count;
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

        self.refresh_own_bridge_ghosts();

        // Clear unread_count when the latest message in a room is from our own bridge ghost.
        for (room_id, room) in self.rooms.iter_mut() {
            if room.unread_count > 0
                && self
                    .timelines
                    .get(room_id)
                    .and_then(|msgs| msgs.last())
                    .map(|m| m.is_own)
                    .unwrap_or(false)
            {
                room.unread_count = 0;
            }
        }

        // Drop notifications for rooms whose latest message is actually from our own bridge ghost.
        notifications.retain(|(room_id, _, _)| {
            self.timelines
                .get(room_id)
                .and_then(|msgs| msgs.last())
                .map(|m| !m.is_own)
                .unwrap_or(true)
        });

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
    pub stt: SttClient,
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
            stt: SttClient::new(),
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
