use std::collections::{BTreeSet, HashMap, HashSet};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const OPTIMISTIC_READ_TTL: Duration = Duration::from_secs(15);
const BRIDGE_SYNC_INITIAL_WAIT: Duration = Duration::from_secs(90);
const BRIDGE_SYNC_MIN_ACTIVE: Duration = Duration::from_secs(20);
const BRIDGE_SYNC_QUIET_AFTER_NEW_ROOM: Duration = Duration::from_secs(12);
const BRIDGE_SYNC_MAX_WINDOW: Duration = Duration::from_secs(180);
const BRIDGE_BURST_PAIR_WINDOW: Duration = Duration::from_secs(10);
const NOTIFICATION_MAX_AGE_MS: u64 = 5 * 60 * 1000;
const NOTIFICATION_BATCH_COLLAPSE_THRESHOLD: usize = 3;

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
    BridgeCategory, BridgeNetwork, BridgeNetworkDetector, ChatMessage, ChatRoomSummary, InboxTab,
    MatrixHttpClient, SessionCredentials, SttClient, SyncBatch, SyncStatus, UserSearchHit,
    UserSettings,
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
    NetworkChatsCleared,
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
    pub disconnected_networks: HashSet<BridgeNetwork>,
    pub hidden_leaving_room_ids: HashMap<BridgeNetwork, HashSet<String>>,
    pub bridge_cleanup_generation: HashMap<BridgeNetwork, u64>,
    pub has_completed_initial_sync: bool,
    pub bridge_sync_started: HashMap<BridgeNetwork, Instant>,
    pub bridge_last_room_at: HashMap<BridgeNetwork, Instant>,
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
            disconnected_networks: HashSet::new(),
            hidden_leaving_room_ids: HashMap::new(),
            bridge_cleanup_generation: HashMap::new(),
            has_completed_initial_sync: false,
            bridge_sync_started: HashMap::new(),
            bridge_last_room_at: HashMap::new(),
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

    pub fn mark_bridge_syncing(&mut self, network: BridgeNetwork) {
        if network == BridgeNetwork::Matrix {
            return;
        }
        let now = Instant::now();
        self.bridge_sync_started.insert(network, now);
        self.bridge_last_room_at.remove(&network);
    }

    pub fn network_chat_count(&self, network: BridgeNetwork) -> usize {
        self.rooms
            .values()
            .filter(|r| r.network == network && !r.is_bridge_bot_room && !r.is_whatsapp_status)
            .count()
    }

    pub fn is_network_syncing(&self, network: BridgeNetwork) -> bool {
        let Some(&started) = self.bridge_sync_started.get(&network) else {
            return false;
        };
        let now = Instant::now();
        let elapsed = now.saturating_duration_since(started);
        if elapsed >= BRIDGE_SYNC_MAX_WINDOW {
            return false;
        }
        if let Some(&last_room) = self.bridge_last_room_at.get(&network) {
            if last_room >= started {
                return now.saturating_duration_since(last_room) < BRIDGE_SYNC_QUIET_AFTER_NEW_ROOM
                    || elapsed < BRIDGE_SYNC_MIN_ACTIVE;
            }
        }
        elapsed < BRIDGE_SYNC_MIN_ACTIVE
            || (self.network_chat_count(network) == 0 && elapsed < BRIDGE_SYNC_INITIAL_WAIT)
    }

    pub fn active_syncing_networks(&self) -> Vec<(BridgeNetwork, usize)> {
        let mut out: Vec<(BridgeNetwork, usize)> = self
            .bridge_sync_started
            .keys()
            .copied()
            .filter(|&net| self.is_network_syncing(net))
            .map(|net| (net, self.network_chat_count(net)))
            .collect();
        out.sort_by_key(|(net, _)| net.display_name());
        out
    }

    pub fn is_bot_logout_message(msg: &str) -> bool {
        let lower = msg.trim().to_lowercase();
        lower.contains("successfully logged out")
            || lower.contains("you have been logged out")
            || lower.contains("logout successful")
            || lower == "logged out"
            || lower.starts_with("logged out ")
            || lower.contains("deleted login")
            || lower.contains("removed login")
            || lower.contains("not logged in")
            || lower.contains("no logins")
            || lower.contains("no usable logins")
            || lower.contains("no active logins")
            || lower.contains("don't have any logins")
            || lower.contains("have no logins")
            || ((lower.contains("your logins:") || lower.contains("logout <login id>"))
                && confluo_core::source_wizard::parse_bridge_logins(msg).is_empty())
    }

    /// Returns non-AI bridge networks whose management bot room confirms a logout
    /// while orphaned portal chats still exist in `self.rooms`.
    pub fn networks_with_orphaned_logout_chats(&self) -> Vec<BridgeNetwork> {
        let mut logged_out_nets: HashSet<BridgeNetwork> = HashSet::new();
        for room in self.rooms.values() {
            if room.is_bridge_bot_room
                && room.network != BridgeNetwork::Matrix
                && room.network.category() != BridgeCategory::Ai
                && Self::is_bot_logout_message(&room.last_message)
            {
                logged_out_nets.insert(room.network);
            }
        }
        if logged_out_nets.is_empty() {
            return Vec::new();
        }
        logged_out_nets
            .into_iter()
            .filter(|&net| {
                self.rooms
                    .values()
                    .any(|r| r.network == net && !r.is_bridge_bot_room)
            })
            .collect()
    }

    pub fn is_room_hidden_leaving(&self, room_id: &str) -> bool {
        self.hidden_leaving_room_ids
            .values()
            .any(|set| set.contains(room_id))
    }

    pub fn mark_network_reconnected(&mut self, network: BridgeNetwork) {
        self.disconnected_networks.remove(&network);
        self.hidden_leaving_room_ids.remove(&network);
        let gen = self.bridge_cleanup_generation.entry(network).or_insert(0);
        *gen = gen.wrapping_add(1);
    }

    /// Immediately removes all chats belonging to a disconnected bridge from local state
    /// (keeping the management bot room for non-AI bridges so re-linking works) and returns
    /// `(room_ids, cleanup_generation)` so the caller can leave & forget them on the homeserver
    /// in the background and abort cleanly if the bridge is re-linked.
    pub fn clear_network_chats(&mut self, network: BridgeNetwork) -> (Vec<String>, u64) {
        let cleanup_gen = {
            let gen = self.bridge_cleanup_generation.entry(network).or_insert(0);
            *gen = gen.wrapping_add(1);
            *gen
        };
        let to_remove: Vec<String> = self
            .rooms
            .values()
            .filter(|r| {
                r.network == network
                    && (network.category() == BridgeCategory::Ai || !r.is_bridge_bot_room)
            })
            .map(|r| r.id.clone())
            .collect();

        let hidden_set = self.hidden_leaving_room_ids.entry(network).or_default();
        for rid in &to_remove {
            self.rooms.remove(rid);
            self.timelines.remove(rid);
            self.prev_batches.remove(rid);
            self.typing_users.remove(rid);
            self.optimistic_reads.clear(rid);
            hidden_set.insert(rid.clone());
        }
        if let Some(ref sel) = self.selected_room_id {
            if to_remove.iter().any(|r| r == sel) {
                self.selected_room_id = None;
            }
        }
        if self.active_network_filter == Some(network) {
            self.active_network_filter = None;
        }
        self.bridge_sync_started.remove(&network);
        self.bridge_last_room_at.remove(&network);
        (to_remove, cleanup_gen)
    }

    /// Merge an incoming `/sync` delta into the in-memory room & timeline store.
    pub fn apply_sync_batch(&mut self, batch: SyncBatch) -> Vec<(String, String, String)> {
        for left_id in &batch.left_room_ids {
            self.rooms.remove(left_id);
            self.timelines.remove(left_id);
            self.prev_batches.remove(left_id);
            self.typing_users.remove(left_id);
            self.optimistic_reads.clear(left_id);
            for set in self.hidden_leaving_room_ids.values_mut() {
                set.remove(left_id);
            }
            if self.selected_room_id.as_deref() == Some(left_id.as_str()) {
                self.selected_room_id = None;
            }
        }

        let is_initial = !self.has_completed_initial_sync;
        let now_instant = Instant::now();
        let now_ms = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis() as u64)
            .unwrap_or(0);

        let mut new_rooms_per_network: HashMap<BridgeNetwork, usize> = HashMap::new();
        if !is_initial {
            for incoming in &batch.rooms {
                if !self.rooms.contains_key(&incoming.id)
                    && !incoming.is_bridge_bot_room
                    && !incoming.is_whatsapp_status
                    && incoming.network != BridgeNetwork::Matrix
                {
                    *new_rooms_per_network.entry(incoming.network).or_insert(0) += 1;
                }
            }
            for (&net, &count) in &new_rooms_per_network {
                if !self.disconnected_networks.contains(&net) {
                    let recent_prev = self
                        .bridge_last_room_at
                        .get(&net)
                        .map(|&prev| {
                            now_instant.saturating_duration_since(prev) < BRIDGE_BURST_PAIR_WINDOW
                        })
                        .unwrap_or(false);
                    let active_window = self
                        .bridge_sync_started
                        .get(&net)
                        .map(|&s| now_instant.saturating_duration_since(s) < BRIDGE_SYNC_MAX_WINDOW)
                        .unwrap_or(false);
                    if (count >= 2 || recent_prev) && !active_window {
                        self.bridge_sync_started.insert(net, now_instant);
                    }
                    self.bridge_last_room_at.insert(net, now_instant);
                }
            }
        }

        let mut notifications = Vec::new();
        let mut skipped_room_ids: HashSet<String> = HashSet::new();
        for mut incoming in batch.rooms {
            let room_id = incoming.id.clone();
            let (existing_is_bot_room, existing_network) = self
                .rooms
                .get(&room_id)
                .map(|r| (r.is_bridge_bot_room, r.network))
                .unwrap_or((false, BridgeNetwork::Matrix));
            let effective_is_bot_room = incoming.is_bridge_bot_room || existing_is_bot_room;
            let effective_network = if incoming.network != BridgeNetwork::Matrix {
                incoming.network
            } else {
                existing_network
            };
            if self.is_room_hidden_leaving(&room_id)
                || (!effective_is_bot_room
                    && effective_network != BridgeNetwork::Matrix
                    && self.disconnected_networks.contains(&effective_network))
            {
                skipped_room_ids.insert(room_id);
                continue;
            }
            let was_new_room = !self.rooms.contains_key(&room_id);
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
                existing.is_bridge_bot_room =
                    existing.is_bridge_bot_room || incoming.is_bridge_bot_room;
                existing.is_whatsapp_status =
                    existing.is_whatsapp_status || incoming.is_whatsapp_status;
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

            if !is_initial {
                if let Some(room) = self.rooms.get(&room_id) {
                    let is_stale_backfill = room.last_timestamp_ms > 0
                        && now_ms.saturating_sub(room.last_timestamp_ms as u64)
                            > NOTIFICATION_MAX_AGE_MS;
                    let is_bridge_burst = self.is_network_syncing(room.network)
                        || (was_new_room
                            && new_rooms_per_network
                                .get(&room.network)
                                .copied()
                                .unwrap_or(0)
                                >= 2);
                    if room.unread_count > prev_unread
                        && !room.is_low_priority
                        && !room.is_whatsapp_status
                        && !room.is_bridge_bot_room
                        && !is_stale_backfill
                        && !is_bridge_burst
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
        }

        for (room_id, mut new_msgs) in batch.timelines {
            if skipped_room_ids.contains(&room_id) || self.is_room_hidden_leaving(&room_id) {
                continue;
            }
            let bot_room_network = self
                .rooms
                .get(&room_id)
                .filter(|r| r.is_bridge_bot_room)
                .map(|r| r.network);
            if let Some(net) = bot_room_network {
                if !is_initial {
                    let has_login = new_msgs.iter().any(|msg| {
                        if msg.is_own {
                            return false;
                        }
                        let lower = msg.body.to_lowercase();
                        lower.contains("successfully logged in") || lower.contains("logged in as")
                    });
                    if has_login {
                        self.mark_network_reconnected(net);
                    }
                }
            }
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

        if notifications.len() > NOTIFICATION_BATCH_COLLAPSE_THRESHOLD {
            let count = notifications.len();
            notifications.clear();
            notifications.push((
                "confluo-batch".to_string(),
                "Confluo".to_string(),
                format!("{count} nuove conversazioni con messaggi non letti"),
            ));
        }

        self.has_completed_initial_sync = true;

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

    fn sample_room(id: &str, net: BridgeNetwork, unread: u32, ts_ms: i64) -> ChatRoomSummary {
        ChatRoomSummary {
            id: id.to_string(),
            display_name: format!("Room {id}"),
            last_message: "Ciao!".to_string(),
            last_timestamp_ms: ts_ms,
            unread_count: unread,
            is_marked_unread: false,
            is_encrypted: false,
            is_direct: true,
            is_pinned: false,
            is_low_priority: false,
            network: net,
            avatar_url: None,
            is_bridge_bot_room: false,
            member_user_ids: Vec::new(),
            joined_members_count: 2,
            is_whatsapp_status: false,
        }
    }

    #[test]
    fn notifications_suppressed_on_initial_sync_and_stale_backfill_and_bridge_sync() {
        let now_ms = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_millis() as i64;
        let mut data = AppData::default();

        // 1. Initial sync never fires notifications.
        let initial_notifs = data.apply_sync_batch(SyncBatch {
            rooms: vec![sample_room("!r1", BridgeNetwork::WhatsApp, 3, now_ms)],
            ..Default::default()
        });
        assert!(initial_notifs.is_empty());
        assert!(data.has_completed_initial_sync);

        // 2. Old backfill message (>5m ago) is silent.
        let old_ts = now_ms - 10 * 60 * 1000;
        let stale_notifs = data.apply_sync_batch(SyncBatch {
            rooms: vec![sample_room("!r2", BridgeNetwork::Telegram, 1, old_ts)],
            ..Default::default()
        });
        assert!(stale_notifs.is_empty());

        // 3. Newly linked bridge actively syncing is silent.
        data.mark_bridge_syncing(BridgeNetwork::WhatsApp);
        let bridge_sync_notifs = data.apply_sync_batch(SyncBatch {
            rooms: vec![sample_room("!r3", BridgeNetwork::WhatsApp, 2, now_ms)],
            ..Default::default()
        });
        assert!(bridge_sync_notifs.is_empty());
        assert!(data.is_network_syncing(BridgeNetwork::WhatsApp));

        // 4. Single real-time message on a settled network notifies normally.
        let live_notifs = data.apply_sync_batch(SyncBatch {
            rooms: vec![sample_room("!r4", BridgeNetwork::Matrix, 1, now_ms)],
            ..Default::default()
        });
        assert_eq!(live_notifs.len(), 1);
        assert_eq!(live_notifs[0].0, "!r4");

        // 5. Burst >3 real-time rooms in one batch collapses to 1 summary notification.
        let burst_notifs = data.apply_sync_batch(SyncBatch {
            rooms: vec![
                sample_room("!b1", BridgeNetwork::Matrix, 1, now_ms),
                sample_room("!b2", BridgeNetwork::Matrix, 1, now_ms),
                sample_room("!b3", BridgeNetwork::Matrix, 1, now_ms),
                sample_room("!b4", BridgeNetwork::Matrix, 1, now_ms),
            ],
            ..Default::default()
        });
        assert_eq!(burst_notifs.len(), 1);
        assert_eq!(burst_notifs[0].0, "confluo-batch");
    }

    #[test]
    fn clear_network_chats_hides_bridge_rooms_and_keeps_bot_room() {
        let mut data = AppData::default();
        let mut wa_bot = sample_room("!wa_bot", BridgeNetwork::WhatsApp, 0, 1000);
        wa_bot.is_bridge_bot_room = true;
        let wa_chat = sample_room("!wa_chat", BridgeNetwork::WhatsApp, 1, 2000);
        let tg_chat = sample_room("!tg_chat", BridgeNetwork::Telegram, 1, 2000);

        data.apply_sync_batch(SyncBatch {
            rooms: vec![wa_bot, wa_chat.clone(), tg_chat],
            ..Default::default()
        });
        data.selected_room_id = Some("!wa_chat".into());
        data.active_network_filter = Some(BridgeNetwork::WhatsApp);
        data.disconnected_networks.insert(BridgeNetwork::WhatsApp);

        let (removed, _) = data.clear_network_chats(BridgeNetwork::WhatsApp);
        assert_eq!(removed, vec!["!wa_chat".to_string()]);
        assert!(!data.rooms.contains_key("!wa_chat"));
        assert!(data.rooms.contains_key("!wa_bot"));
        assert!(data.rooms.contains_key("!tg_chat"));
        assert_eq!(data.selected_room_id, None);
        assert_eq!(data.active_network_filter, None);

        // In-flight sync re-delivering the leaving room must not resurrect it.
        data.apply_sync_batch(SyncBatch {
            rooms: vec![wa_chat],
            ..Default::default()
        });
        assert!(!data.rooms.contains_key("!wa_chat"));
    }

    #[test]
    fn bot_logout_message_detects_empty_logins_and_not_logged_in() {
        assert!(AppData::is_bot_logout_message(
            "Usage: `!wa logout <login ID>`\n\nYour logins:"
        ));
        assert!(AppData::is_bot_logout_message(
            "⚠️ Your message was not bridged: You're not logged in (no usable logins found)"
        ));
        assert!(!AppData::is_bot_logout_message(
            "Usage: `!wa logout <login ID>`\n\nYour logins:\n* `393331234567` (Lorenzo)"
        ));
    }

    #[test]
    fn incremental_sync_preserves_bot_room_flag_and_keeps_it_during_logout_cleanup() {
        let mut data = AppData::default();
        let mut ig_bot = sample_room("!ig_bot", BridgeNetwork::Instagram, 0, 1000);
        ig_bot.is_bridge_bot_room = true;
        ig_bot.display_name = "Instagram bridge bot".into();
        let ig_chat = sample_room("!ig_chat", BridgeNetwork::Instagram, 1, 1500);

        data.apply_sync_batch(SyncBatch {
            rooms: vec![ig_bot, ig_chat],
            ..Default::default()
        });

        // Incremental sync delta for the bot room has no member/state events, so
        // parse_sync_response reports is_bridge_bot_room = false and network = Matrix.
        let mut bot_delta = sample_room("!ig_bot", BridgeNetwork::Matrix, 1, 2000);
        bot_delta.display_name = "!ig_bot".into();
        bot_delta.last_message = "Usage: `!ig logout <login ID>`\n\nYour logins:".into();
        bot_delta.is_bridge_bot_room = false;

        data.apply_sync_batch(SyncBatch {
            rooms: vec![bot_delta],
            ..Default::default()
        });

        let bot_after = data.rooms.get("!ig_bot").expect("bot room must remain");
        assert!(bot_after.is_bridge_bot_room);
        assert_eq!(bot_after.network, BridgeNetwork::Instagram);
        assert_eq!(
            data.networks_with_orphaned_logout_chats(),
            vec![BridgeNetwork::Instagram]
        );

        let (removed, _) = data.clear_network_chats(BridgeNetwork::Instagram);
        assert_eq!(removed, vec!["!ig_chat".to_string()]);
        assert!(data.rooms.contains_key("!ig_bot"));
    }
}
