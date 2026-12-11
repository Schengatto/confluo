use serde::{Deserialize, Serialize};

/// Category grouping for supported Confluo bridge networks.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum BridgeCategory {
    Messaging,
    Social,
    Marketplace,
    Ai,
    Matrix,
}

impl BridgeCategory {
    pub const ALL: &'static [BridgeCategory] = &[
        BridgeCategory::Messaging,
        BridgeCategory::Social,
        BridgeCategory::Marketplace,
        BridgeCategory::Ai,
        BridgeCategory::Matrix,
    ];

    pub const BRIDGE_CATEGORIES: &'static [BridgeCategory] = &[
        BridgeCategory::Messaging,
        BridgeCategory::Social,
        BridgeCategory::Marketplace,
        BridgeCategory::Ai,
    ];

    pub fn label(self) -> &'static str {
        match self {
            BridgeCategory::Messaging => "Messaggistica",
            BridgeCategory::Social => "Social",
            BridgeCategory::Marketplace => "Marketplace",
            BridgeCategory::Ai => "Assistenti AI",
            BridgeCategory::Matrix => "Matrix",
        }
    }
}

/// All 29 networks supported by Confluo (Mautrix bridges, social channels, marketplaces, AI bots, and Matrix).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum BridgeNetwork {
    WhatsApp,
    Instagram,
    Messenger,
    Telegram,
    Signal,
    GoogleMessages,
    GoogleChat,
    GoogleVoice,
    Discord,
    Slack,
    LinkedIn,
    X,
    Reddit,
    Tumblr,
    Line,
    Viber,
    Snapchat,
    WeChat,
    GroupMe,
    Subito,
    Vinted,
    Ebay,
    Airbnb,
    Wallapop,
    Claude,
    ChatGpt,
    Grok,
    Muse,
    Matrix,
}

impl BridgeNetwork {
    pub const ALL: &'static [BridgeNetwork] = &[
        BridgeNetwork::WhatsApp,
        BridgeNetwork::Instagram,
        BridgeNetwork::Messenger,
        BridgeNetwork::Telegram,
        BridgeNetwork::Signal,
        BridgeNetwork::GoogleMessages,
        BridgeNetwork::GoogleChat,
        BridgeNetwork::GoogleVoice,
        BridgeNetwork::Discord,
        BridgeNetwork::Slack,
        BridgeNetwork::LinkedIn,
        BridgeNetwork::X,
        BridgeNetwork::Reddit,
        BridgeNetwork::Tumblr,
        BridgeNetwork::Line,
        BridgeNetwork::Viber,
        BridgeNetwork::Snapchat,
        BridgeNetwork::WeChat,
        BridgeNetwork::GroupMe,
        BridgeNetwork::Subito,
        BridgeNetwork::Vinted,
        BridgeNetwork::Ebay,
        BridgeNetwork::Airbnb,
        BridgeNetwork::Wallapop,
        BridgeNetwork::Claude,
        BridgeNetwork::ChatGpt,
        BridgeNetwork::Grok,
        BridgeNetwork::Muse,
        BridgeNetwork::Matrix,
    ];

    pub fn display_name(self) -> &'static str {
        match self {
            Self::WhatsApp => "WhatsApp",
            Self::Instagram => "Instagram",
            Self::Messenger => "Messenger",
            Self::Telegram => "Telegram",
            Self::Signal => "Signal",
            Self::GoogleMessages => "Google Messages",
            Self::GoogleChat => "Google Chat",
            Self::GoogleVoice => "Google Voice",
            Self::Discord => "Discord",
            Self::Slack => "Slack",
            Self::LinkedIn => "LinkedIn",
            Self::X => "X",
            Self::Reddit => "Reddit",
            Self::Tumblr => "Tumblr",
            Self::Line => "LINE",
            Self::Viber => "Viber",
            Self::Snapchat => "Snapchat",
            Self::WeChat => "WeChat",
            Self::GroupMe => "GroupMe",
            Self::Subito => "Subito.it",
            Self::Vinted => "Vinted",
            Self::Ebay => "eBay",
            Self::Airbnb => "Airbnb",
            Self::Wallapop => "Wallapop",
            Self::Claude => "Claude Duet",
            Self::ChatGpt => "ChatGPT",
            Self::Grok => "Grok Bot",
            Self::Muse => "Muse",
            Self::Matrix => "Matrix",
        }
    }

    pub fn short_label(self) -> &'static str {
        match self {
            Self::WhatsApp => "WA",
            Self::Instagram => "IG",
            Self::Messenger => "FB",
            Self::Telegram => "TG",
            Self::Signal => "SG",
            Self::GoogleMessages => "SMS",
            Self::GoogleChat => "GC",
            Self::GoogleVoice => "GV",
            Self::Discord => "DC",
            Self::Slack => "SL",
            Self::LinkedIn => "IN",
            Self::X => "X",
            Self::Reddit => "RD",
            Self::Tumblr => "TB",
            Self::Line => "LN",
            Self::Viber => "VB",
            Self::Snapchat => "SC",
            Self::WeChat => "WC",
            Self::GroupMe => "GM",
            Self::Subito => "SB",
            Self::Vinted => "VT",
            Self::Ebay => "EB",
            Self::Airbnb => "AB",
            Self::Wallapop => "WP",
            Self::Claude => "CL",
            Self::ChatGpt => "GP",
            Self::Grok => "GK",
            Self::Muse => "MS",
            Self::Matrix => "MX",
        }
    }

    pub fn badge_hex(self) -> &'static str {
        match self {
            Self::WhatsApp => "#25D366",
            Self::Instagram => "#E4405F",
            Self::Messenger => "#0084FF",
            Self::Telegram => "#26A5E4",
            Self::Signal => "#3A76F0",
            Self::GoogleMessages => "#1A73E8",
            Self::GoogleChat => "#00AC47",
            Self::GoogleVoice => "#34A853",
            Self::Discord => "#5865F2",
            Self::Slack => "#E01E5A",
            Self::LinkedIn => "#0A66C2",
            Self::X => "#1F2328",
            Self::Reddit => "#FF4500",
            Self::Tumblr => "#001935",
            Self::Line => "#06C755",
            Self::Viber => "#7360F2",
            Self::Snapchat => "#E5C100",
            Self::WeChat => "#07C160",
            Self::GroupMe => "#00AFF0",
            Self::Subito => "#F9423A",
            Self::Vinted => "#007782",
            Self::Ebay => "#E53238",
            Self::Airbnb => "#FF5A5F",
            Self::Wallapop => "#13C1AC",
            Self::Claude => "#D97757",
            Self::ChatGpt => "#10A37F",
            Self::Grok => "#374151",
            Self::Muse => "#2563EB",
            Self::Matrix => "#0DBD8B",
        }
    }

    pub fn category(self) -> BridgeCategory {
        match self {
            Self::WhatsApp
            | Self::Messenger
            | Self::Telegram
            | Self::Signal
            | Self::GoogleMessages
            | Self::GoogleChat
            | Self::GoogleVoice
            | Self::Discord
            | Self::Slack
            | Self::Line
            | Self::Viber
            | Self::WeChat
            | Self::GroupMe => BridgeCategory::Messaging,
            Self::Instagram | Self::LinkedIn | Self::X | Self::Reddit | Self::Tumblr | Self::Snapchat => {
                BridgeCategory::Social
            }
            Self::Subito | Self::Vinted | Self::Ebay | Self::Airbnb | Self::Wallapop => {
                BridgeCategory::Marketplace
            }
            Self::Claude | Self::ChatGpt | Self::Grok | Self::Muse => BridgeCategory::Ai,
            Self::Matrix => BridgeCategory::Matrix,
        }
    }

    pub fn bot_localpart_prefixes(self) -> &'static [&'static str] {
        match self {
            Self::WhatsApp => &["whatsappbot"],
            Self::Instagram => &["instagrambot"],
            Self::Messenger => &["facebookbot", "metabot", "messengerbot"],
            Self::Telegram => &["telegrambot"],
            Self::Signal => &["signalbot"],
            Self::GoogleMessages => &["gmessagesbot"],
            Self::GoogleChat => &["googlechatbot", "gchatbot"],
            Self::GoogleVoice => &["gvoicebot", "googlevoicebot"],
            Self::Discord => &["discordbot"],
            Self::Slack => &["slackbot"],
            Self::LinkedIn => &["linkedinbot"],
            Self::X => &["twitterbot", "xbot"],
            Self::Reddit => &["redditbot"],
            Self::Tumblr => &["tumblrbot"],
            Self::Line => &["linebot"],
            Self::Viber => &["viberbot"],
            Self::Snapchat => &["snapchatbot"],
            Self::WeChat => &["wechatbot"],
            Self::GroupMe => &["groupmebot"],
            Self::Subito => &["subitobot"],
            Self::Vinted => &["vintedbot"],
            Self::Ebay => &["ebaybot"],
            Self::Airbnb => &["airbnbbot"],
            Self::Wallapop => &["wallapopbot"],
            Self::Claude => &["claudebot", "claude", "anthropicbot"],
            Self::ChatGpt => &["chatgptbot", "openaibot", "gptbot"],
            Self::Grok => &["grokbot", "grok"],
            Self::Muse => &["musebot", "muse"],
            Self::Matrix => &[],
        }
    }

    pub fn user_id_markers(self) -> &'static [&'static str] {
        match self {
            Self::WhatsApp => &["@whatsapp_", "whatsappbot", "whatsapp"],
            Self::Instagram => &["@instagram_", "@ig_", "instagrambot", "instagram"],
            Self::Messenger => &["@meta_", "@facebook_", "@fb_", "facebookbot", "metabot", "messenger"],
            Self::Telegram => &["@telegram_", "telegrambot", "telegram"],
            Self::Signal => &["@signal_", "signalbot", "signal"],
            Self::GoogleMessages => &["@gmessages_", "gmessagesbot", "gmessages"],
            Self::GoogleChat => &["@googlechat_", "@gchat_", "googlechatbot", "gchatbot"],
            Self::GoogleVoice => &["@gvoice_", "@googlevoice_", "gvoicebot", "googlevoice"],
            Self::Discord => &["@discord_", "discordbot", "discord"],
            Self::Slack => &["@slack_", "slackbot", "slack"],
            Self::LinkedIn => &["@linkedin_", "linkedinbot", "linkedin"],
            Self::X => &["@twitter_", "@x_", "twitterbot", "xbot"],
            Self::Reddit => &["@reddit_", "redditbot", "reddit"],
            Self::Tumblr => &["@tumblr_", "tumblrbot", "tumblr"],
            Self::Line => &["@line_", "linebot"],
            Self::Viber => &["@viber_", "viberbot", "viber"],
            Self::Snapchat => &["@snapchat_", "snapchatbot", "snapchat"],
            Self::WeChat => &["@wechat_", "wechatbot", "wechat"],
            Self::GroupMe => &["@groupme_", "groupmebot", "groupme"],
            Self::Subito => &["@subito_", "subitobot", "subito"],
            Self::Vinted => &["@vinted_", "vintedbot", "vinted"],
            Self::Ebay => &["@ebay_", "ebaybot", "ebay"],
            Self::Airbnb => &["@airbnb_", "airbnbbot", "airbnb"],
            Self::Wallapop => &["@wallapop_", "wallapopbot", "wallapop"],
            Self::Claude => &["@claude_", "@claudebot", "claudebot", "claude duet", "anthropic"],
            Self::ChatGpt => &["@chatgpt", "@openai", "chatgptbot", "chatgpt"],
            Self::Grok => &["@grok", "grokbot"],
            Self::Muse => &["@muse", "musebot"],
            Self::Matrix => &[],
        }
    }

    /// Marketplace login URLs for embedded WebView authentication flows.
    pub fn marketplace_login_url(self) -> Option<&'static str> {
        match self {
            Self::LinkedIn => Some("https://www.linkedin.com/login"),
            Self::Messenger => Some("https://www.facebook.com/login"),
            Self::Subito => Some("https://areariservata.subito.it/login"),
            Self::Vinted => Some("https://www.vinted.it/member/login"),
            Self::Ebay => Some("https://signin.ebay.it/ws/eBayISAPI.dll?SignIn"),
            Self::Airbnb => Some("https://www.airbnb.it/login"),
            Self::Wallapop => Some("https://it.wallapop.com/login"),
            _ => None,
        }
    }

    /// Default primary bot Matrix user ID on a given homeserver domain.
    pub fn primary_bot_user_id(self, homeserver_domain: &str) -> Option<String> {
        let localpart = self.bot_localpart_prefixes().first()?;
        let domain = homeserver_domain.trim();
        if domain.is_empty() {
            None
        } else {
            Some(format!("@{localpart}:{domain}"))
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum InboxTab {
    Inbox,
    Unread,
    Archive,
}

impl InboxTab {
    pub fn label(self) -> &'static str {
        match self {
            Self::Inbox => "Inbox",
            Self::Unread => "Non lette",
            Self::Archive => "Archivio",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChatRoomSummary {
    pub id: String,
    pub display_name: String,
    pub last_message: String,
    pub last_timestamp_ms: i64,
    pub unread_count: u32,
    pub is_marked_unread: bool,
    pub is_encrypted: bool,
    pub is_direct: bool,
    pub is_pinned: bool,
    pub is_low_priority: bool,
    pub network: BridgeNetwork,
    pub avatar_url: Option<String>,
    pub is_bridge_bot_room: bool,
    pub member_user_ids: Vec<String>,
    pub joined_members_count: u32,
    pub is_whatsapp_status: bool,
}

impl ChatRoomSummary {
    /// True if this room is a real conversation (neither a bridge management room nor WhatsApp Status).
    pub fn is_conversation(&self) -> bool {
        !self.is_bridge_bot_room && !self.is_whatsapp_status
    }

    /// True if the room has unread messages or was manually marked unread.
    pub fn has_unread(&self) -> bool {
        self.unread_count > 0 || self.is_marked_unread
    }
}

/// Returns the distinct networks that have at least one real conversation,
/// ordered according to `BridgeNetwork::ALL`.
pub fn active_networks(rooms: &[ChatRoomSummary]) -> Vec<BridgeNetwork> {
    let mut present = std::collections::HashSet::new();
    for room in rooms {
        if room.is_conversation() {
            present.insert(room.network);
        }
    }
    BridgeNetwork::ALL
        .iter()
        .copied()
        .filter(|net| present.contains(net))
        .collect()
}

/// Filter and sort rooms for the inbox list view.
pub fn filter_and_sort_rooms(
    rooms: &[ChatRoomSummary],
    tab: InboxTab,
    network_filter: Option<BridgeNetwork>,
    search_query: &str,
    include_bot_rooms: bool,
) -> Vec<ChatRoomSummary> {
    let query = search_query.trim().to_lowercase();
    let mut filtered: Vec<ChatRoomSummary> = rooms
        .iter()
        .filter(|room| {
            if room.is_whatsapp_status {
                return false;
            }
            if !include_bot_rooms && room.is_bridge_bot_room {
                return false;
            }
            match tab {
                InboxTab::Inbox => {
                    if room.is_low_priority {
                        return false;
                    }
                }
                InboxTab::Unread => {
                    if room.is_low_priority || !room.has_unread() {
                        return false;
                    }
                }
                InboxTab::Archive => {
                    if !room.is_low_priority {
                        return false;
                    }
                }
            }
            if let Some(net) = network_filter {
                if room.network != net {
                    return false;
                }
            }
            if !query.is_empty() {
                let name_match = room.display_name.to_lowercase().contains(&query);
                let msg_match = room.last_message.to_lowercase().contains(&query);
                let net_match = room.network.display_name().to_lowercase().contains(&query);
                if !name_match && !msg_match && !net_match {
                    return false;
                }
            }
            true
        })
        .cloned()
        .collect();

    filtered.sort_by(|a, b| {
        b.is_pinned
            .cmp(&a.is_pinned)
            .then_with(|| b.last_timestamp_ms.cmp(&a.last_timestamp_ms))
            .then_with(|| a.display_name.cmp(&b.display_name))
    });
    filtered
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum MessageKind {
    Text,
    Image,
    Audio,
    Video,
    File,
    Notice,
    Redacted,
    Other,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum SendStatus {
    Sent,
    Sending,
    Failed,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ReactionCount {
    pub emoji: String,
    pub count: u32,
    pub reacted_by_me: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ChatMessage {
    pub id: String,
    pub event_id: Option<String>,
    pub sender_id: String,
    pub sender_name: String,
    pub sender_avatar_url: Option<String>,
    pub is_own: bool,
    pub timestamp_ms: i64,
    pub body: String,
    pub kind: MessageKind,
    pub media_url: Option<String>,
    pub mime_type: Option<String>,
    pub filename: Option<String>,
    pub reply_to_event_id: Option<String>,
    pub reply_to_body: Option<String>,
    pub reply_to_sender: Option<String>,
    pub reactions: Vec<ReactionCount>,
    pub send_status: SendStatus,
    pub is_edited: bool,
    pub room_id: String,
    pub network: Option<BridgeNetwork>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct BridgeStatus {
    pub network: BridgeNetwork,
    pub bot_user_id: String,
    pub room_id: Option<String>,
    pub is_connected: bool,
    pub is_work_in_progress: bool,
    pub is_syncing: bool,
    pub summary: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum SyncStatus {
    Disconnected,
    Connecting,
    Running,
    Offline,
    Error,
}

impl SyncStatus {
    pub fn label(self) -> &'static str {
        match self {
            Self::Disconnected => "Disconnesso",
            Self::Connecting => "Connessione…",
            Self::Running => "Sincronizzato",
            Self::Offline => "Offline",
            Self::Error => "Errore di sincronizzazione",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct UserSearchHit {
    pub user_id: String,
    pub display_name: Option<String>,
    pub avatar_url: Option<String>,
}

#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SessionCredentials {
    pub homeserver: String,
    pub user_id: String,
    pub access_token: String,
    pub device_id: String,
}

impl std::fmt::Debug for SessionCredentials {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("SessionCredentials")
            .field("homeserver", &self.homeserver)
            .field("user_id", &self.user_id)
            .field("access_token", &"[REDACTED]")
            .field("device_id", &self.device_id)
            .finish()
    }
}

impl SessionCredentials {
    /// Extract the server domain from `@user:domain.tld`.
    pub fn homeserver_domain(&self) -> &str {
        self.user_id
            .split_once(':')
            .map(|(_, domain)| domain)
            .unwrap_or("")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_room(
        id: &str,
        name: &str,
        network: BridgeNetwork,
        ts: i64,
        pinned: bool,
        archived: bool,
        unread: u32,
    ) -> ChatRoomSummary {
        ChatRoomSummary {
            id: id.into(),
            display_name: name.into(),
            last_message: format!("Hello from {name}"),
            last_timestamp_ms: ts,
            unread_count: unread,
            is_marked_unread: false,
            is_encrypted: true,
            is_direct: true,
            is_pinned: pinned,
            is_low_priority: archived,
            network,
            avatar_url: None,
            is_bridge_bot_room: false,
            member_user_ids: vec![],
            joined_members_count: 2,
            is_whatsapp_status: false,
        }
    }

    #[test]
    fn all_29_networks_present() {
        assert_eq!(BridgeNetwork::ALL.len(), 29);
        assert_eq!(BridgeNetwork::WhatsApp.badge_hex(), "#25D366");
        assert_eq!(BridgeNetwork::Subito.marketplace_login_url(), Some("https://areariservata.subito.it/login"));
        assert_eq!(BridgeNetwork::Matrix.marketplace_login_url(), None);
    }

    #[test]
    fn filter_and_sort_rooms_respects_pin_tab_network_and_search() {
        let rooms = vec![
            sample_room("1", "Alice", BridgeNetwork::WhatsApp, 100, false, false, 0),
            sample_room("2", "Bob", BridgeNetwork::Telegram, 200, false, false, 3),
            sample_room("3", "Pinned", BridgeNetwork::WhatsApp, 50, true, false, 0),
            sample_room("4", "Archived", BridgeNetwork::Signal, 500, false, true, 1),
        ];

        let inbox = filter_and_sort_rooms(&rooms, InboxTab::Inbox, None, "", false);
        assert_eq!(inbox.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), vec!["3", "2", "1"]);

        let unread = filter_and_sort_rooms(&rooms, InboxTab::Unread, None, "", false);
        assert_eq!(unread.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), vec!["2"]);

        let archive = filter_and_sort_rooms(&rooms, InboxTab::Archive, None, "", false);
        assert_eq!(archive.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), vec!["4"]);

        let wa = filter_and_sort_rooms(&rooms, InboxTab::Inbox, Some(BridgeNetwork::WhatsApp), "ali", false);
        assert_eq!(wa.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), vec!["1"]);
    }

    #[test]
    fn active_networks_includes_only_real_conversations_in_canonical_order() {
        let mut bot_room = sample_room("bot", "WhatsApp bridge bot", BridgeNetwork::WhatsApp, 100, false, false, 0);
        bot_room.is_bridge_bot_room = true;
        let mut status_room = sample_room("status", "Status", BridgeNetwork::WhatsApp, 100, false, false, 0);
        status_room.is_whatsapp_status = true;

        let rooms = vec![
            bot_room,
            status_room,
            sample_room("1", "Bob", BridgeNetwork::Telegram, 200, false, false, 0),
            sample_room("2", "Claude", BridgeNetwork::Claude, 150, false, false, 0),
            sample_room("3", "Bob 2", BridgeNetwork::Telegram, 120, false, false, 0),
        ];

        assert_eq!(
            active_networks(&rooms),
            vec![BridgeNetwork::Telegram, BridgeNetwork::Claude]
        );
        assert!(active_networks(&[]).is_empty());
    }
}
