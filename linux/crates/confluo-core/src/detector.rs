use std::collections::{BTreeSet, HashMap, HashSet};

use crate::models::{BridgeCategory, BridgeNetwork};

const WHATSAPP_STATUS_ROOM_NAME: &str = "whatsapp status broadcast";
const WHATSAPP_STATUS_ROOM_TOPIC: &str = "whatsapp status updates from your contacts";

/// Detects the origin network and whether a Matrix room is a Mautrix bridge management room.
pub struct BridgeNetworkDetector;

impl BridgeNetworkDetector {
    pub fn detect_network(
        display_name: Option<&str>,
        topic: Option<&str>,
        canonical_alias: Option<&str>,
        member_user_ids: &[String],
    ) -> BridgeNetwork {
        let mut haystack = String::new();
        for uid in member_user_ids {
            haystack.push_str(&uid.to_lowercase());
            haystack.push(' ');
        }
        if let Some(name) = display_name {
            haystack.push_str(&name.to_lowercase());
            haystack.push(' ');
        }
        if let Some(alias) = canonical_alias {
            haystack.push_str(&alias.to_lowercase());
            haystack.push(' ');
        }
        if let Some(t) = topic {
            haystack.push_str(&t.to_lowercase());
        }

        // 1. Exact match on display_name (e.g. bot room "X", "WhatsApp", "Telegram")
        let trimmed_name = display_name.map(|s| s.trim().to_lowercase()).unwrap_or_default();
        if !trimmed_name.is_empty() {
            if let Some(&net) = BridgeNetwork::ALL
                .iter()
                .find(|&&net| net != BridgeNetwork::Matrix && net.display_name().to_lowercase() == trimmed_name)
            {
                return net;
            }
        }

        // 2. Ghost user / bot prefixes (e.g. @whatsapp_12345:example.org)
        for &network in BridgeNetwork::ALL {
            if network == BridgeNetwork::Matrix {
                continue;
            }
            let matched = member_user_ids.iter().any(|uid| {
                let lower = uid.to_lowercase();
                let localpart = lower
                    .strip_prefix('@')
                    .unwrap_or(&lower)
                    .split(':')
                    .next()
                    .unwrap_or("");
                network.bot_localpart_prefixes().contains(&localpart)
                    || network.user_id_markers().iter().any(|m| lower.contains(m))
            });
            if matched {
                return network;
            }
        }

        // 3. Fallback on room name / alias / topic
        for &network in BridgeNetwork::ALL {
            if network == BridgeNetwork::Matrix {
                continue;
            }
            let matched = network
                .user_id_markers()
                .iter()
                .any(|m| !m.starts_with('@') && haystack.contains(m));
            if matched {
                return network;
            }
        }

        BridgeNetwork::Matrix
    }

    pub fn is_whatsapp_status_room(
        raw_name: Option<&str>,
        topic: Option<&str>,
        canonical_alias: Option<&str>,
    ) -> bool {
        let name = raw_name.map(|s| s.trim().to_lowercase()).unwrap_or_default();
        let lower_topic = topic.map(|s| s.trim().to_lowercase()).unwrap_or_default();
        let alias = canonical_alias.map(|s| s.to_lowercase()).unwrap_or_default();
        name == WHATSAPP_STATUS_ROOM_NAME
            || lower_topic == WHATSAPP_STATUS_ROOM_TOPIC
            || alias.contains("status@broadcast")
            || alias.contains("status_broadcast")
    }

    pub fn is_bridge_bot_room(
        display_name: Option<&str>,
        member_user_ids: &[String],
        last_message: Option<&str>,
        is_direct: bool,
        joined_members_count: Option<u32>,
    ) -> bool {
        if let Some(count) = joined_members_count {
            if count > 2 {
                return false;
            }
        }

        let has_ghost_user = member_user_ids.iter().any(|uid| {
            let lower = uid.to_lowercase();
            BridgeNetwork::ALL.iter().any(|&net| {
                net != BridgeNetwork::Matrix
                    && net
                        .user_id_markers()
                        .iter()
                        .any(|m| m.starts_with('@') && lower.contains(m))
            })
        });
        if has_ghost_user {
            return false;
        }

        let lower_name = display_name.map(|s| s.trim().to_lowercase()).unwrap_or_default();
        if lower_name.ends_with("bridge bot") || lower_name.contains("mautrix-") {
            return true;
        }

        let is_exact_network_name = !lower_name.is_empty()
            && BridgeNetwork::ALL.iter().any(|&net| {
                net != BridgeNetwork::Matrix
                    && net.category() != BridgeCategory::Ai
                    && net.display_name().to_lowercase() == lower_name
            });
        if is_exact_network_name {
            return true;
        }

        let bot_prefixes: Vec<&str> = BridgeNetwork::ALL
            .iter()
            .filter(|&&net| net.category() != BridgeCategory::Ai)
            .flat_map(|net| net.bot_localpart_prefixes().iter().copied())
            .collect();

        let has_only_bot_and_self = is_direct
            && !member_user_ids.is_empty()
            && member_user_ids.iter().any(|uid| {
                let lower = uid.to_lowercase();
                let localpart = lower
                    .strip_prefix('@')
                    .unwrap_or(&lower)
                    .split(':')
                    .next()
                    .unwrap_or("");
                bot_prefixes.contains(&localpart)
            });
        if has_only_bot_and_self && member_user_ids.len() <= 2 {
            return true;
        }

        if let Some(msg) = last_message {
            let lower_msg = msg.to_lowercase();
            let bot_msg_markers = [
                "bridge bot",
                "management room",
                "use `help` for help",
                "specify a login flow",
                "successfully logged in as",
            ];
            if bot_msg_markers.iter().any(|m| lower_msg.contains(m)) {
                return true;
            }
        }

        false
    }

    pub fn is_bridge_user_id(user_id: &str, homeserver_domain: &str) -> bool {
        Self::detect_bridge_network_from_user_id(user_id, homeserver_domain).is_some()
    }

    pub fn detect_bridge_network_from_user_id(
        user_id: &str,
        homeserver_domain: &str,
    ) -> Option<BridgeNetwork> {
        let clean = user_id.trim().to_lowercase();
        if !clean.starts_with('@') || !clean.contains(':') {
            return None;
        }
        let domain = homeserver_domain.trim().to_lowercase();
        if !domain.is_empty() && !clean.ends_with(&format!(":{domain}")) {
            return None;
        }
        let localpart = clean
            .strip_prefix('@')
            .unwrap_or(&clean)
            .split(':')
            .next()
            .unwrap_or("");
        BridgeNetwork::ALL.iter().copied().find(|&net| {
            net != BridgeNetwork::Matrix
                && (net.bot_localpart_prefixes().contains(&localpart)
                    || net
                        .user_id_markers()
                        .iter()
                        .any(|m| m.starts_with('@') && clean.contains(m)))
        })
    }

    pub fn is_bridge_bot_user_id(user_id: &str, homeserver_domain: &str) -> bool {
        let clean = user_id.trim().to_lowercase();
        if !clean.starts_with('@') || !clean.contains(':') {
            return false;
        }
        let domain = homeserver_domain.trim().to_lowercase();
        if !domain.is_empty() && !clean.ends_with(&format!(":{domain}")) {
            return false;
        }
        let localpart = clean
            .strip_prefix('@')
            .unwrap_or(&clean)
            .split(':')
            .next()
            .unwrap_or("");
        BridgeNetwork::ALL.iter().any(|&net| {
            net != BridgeNetwork::Matrix && net.bot_localpart_prefixes().contains(&localpart)
        })
    }

    pub fn detect_bridge_ghost_network(
        user_id: &str,
        homeserver_domain: &str,
    ) -> Option<BridgeNetwork> {
        if Self::is_bridge_bot_user_id(user_id, homeserver_domain) {
            return None;
        }
        let clean = user_id.trim().to_lowercase();
        if !clean.starts_with('@') || !clean.contains(':') {
            return None;
        }
        let domain = homeserver_domain.trim().to_lowercase();
        if !domain.is_empty() && !clean.ends_with(&format!(":{domain}")) {
            return None;
        }
        BridgeNetwork::ALL.iter().copied().find(|&net| {
            net != BridgeNetwork::Matrix
                && net
                    .user_id_markers()
                    .iter()
                    .any(|m| m.starts_with('@') && clean.contains(m))
        })
    }

    /// Returns true if the sender is the user's own ghost on a custom marketplace bridge
    /// (Subito, Vinted, eBay, Airbnb, Wallapop), where the bridge labels self-messages "Tu".
    pub fn is_own_custom_bridge_ghost(
        sender_user_id: &str,
        sender_display_name: Option<&str>,
        homeserver_domain: &str,
    ) -> bool {
        let Some(name) = sender_display_name else {
            return false;
        };
        if !name.trim().eq_ignore_ascii_case("Tu") || homeserver_domain.trim().is_empty() {
            return false;
        }
        matches!(
            Self::detect_bridge_ghost_network(sender_user_id, homeserver_domain),
            Some(
                BridgeNetwork::Subito
                    | BridgeNetwork::Vinted
                    | BridgeNetwork::Ebay
                    | BridgeNetwork::Airbnb
                    | BridgeNetwork::Wallapop
            )
        )
    }

    /// Detects the user's own bridge ghost user IDs across 1:1 / small DM rooms per network.
    ///
    /// A network can have more than one own ghost for the local user (for example, WhatsApp
    /// migrating between a phone-number ghost `@whatsapp_39...` and a LID ghost
    /// `@whatsapp_lid-...`). After deduplicating identical sets and dropping strict subsets
    /// (so a duplicate room where only the peer spoke cannot inflate the peer's count), any
    /// ghost appearing in >= 2 distinct maximal DM member sets is treated as an own ghost.
    pub fn find_own_bridge_ghost_ids(
        dm_ghosts_by_network: &HashMap<BridgeNetwork, Vec<BTreeSet<String>>>,
    ) -> HashSet<String> {
        let mut result = HashSet::new();
        for room_ghost_sets in dm_ghosts_by_network.values() {
            let mut distinct_sets: Vec<&BTreeSet<String>> = Vec::new();
            for set in room_ghost_sets {
                if !set.is_empty() && !distinct_sets.iter().any(|existing| *existing == set) {
                    distinct_sets.push(set);
                }
            }
            let maximal_sets: Vec<&BTreeSet<String>> = distinct_sets
                .iter()
                .copied()
                .filter(|candidate| {
                    !distinct_sets
                        .iter()
                        .any(|other| other.len() > candidate.len() && candidate.is_subset(other))
                })
                .collect();
            if maximal_sets.len() < 2 {
                continue;
            }
            let mut counts: HashMap<&str, usize> = HashMap::new();
            for ghosts in &maximal_sets {
                for uid in *ghosts {
                    *counts.entry(uid.as_str()).or_insert(0) += 1;
                }
            }
            for (uid, count) in counts {
                if count >= 2 {
                    result.insert(uid.to_string());
                }
            }
        }
        result
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_ghost_user_and_bot_rooms() {
        let members = vec![
            "@alice:example.org".to_string(),
            "@whatsapp_393331234567:example.org".to_string(),
        ];
        assert_eq!(
            BridgeNetworkDetector::detect_network(Some("Mario"), None, None, &members),
            BridgeNetwork::WhatsApp
        );
        assert!(!BridgeNetworkDetector::is_bridge_bot_room(
            Some("Mario"),
            &members,
            None,
            true,
            Some(2)
        ));

        let bot_members = vec![
            "@alice:example.org".to_string(),
            "@whatsappbot:example.org".to_string(),
        ];
        assert!(BridgeNetworkDetector::is_bridge_bot_room(
            Some("WhatsApp bridge bot"),
            &bot_members,
            None,
            true,
            Some(2)
        ));
    }

    #[test]
    fn detects_exact_network_name_and_ai_bots() {
        assert_eq!(
            BridgeNetworkDetector::detect_network(Some("X"), None, None, &[]),
            BridgeNetwork::X
        );
        assert!(BridgeNetworkDetector::is_bridge_bot_room(
            Some("Telegram"),
            &[],
            None,
            true,
            Some(2)
        ));
        // AI assistants are NOT treated as bridge management bot rooms by exact name
        assert!(!BridgeNetworkDetector::is_bridge_bot_room(
            Some("ChatGPT"),
            &[],
            None,
            true,
            Some(2)
        ));
    }

    #[test]
    fn detects_whatsapp_status_room() {
        assert!(BridgeNetworkDetector::is_whatsapp_status_room(
            Some("WhatsApp Status Broadcast"),
            None,
            None
        ));
        assert!(BridgeNetworkDetector::is_whatsapp_status_room(
            None,
            Some("WhatsApp status updates from your contacts"),
            None
        ));
        assert!(BridgeNetworkDetector::is_whatsapp_status_room(
            None,
            None,
            Some("#status@broadcast:example.org")
        ));
    }

    #[test]
    fn distinguishes_bot_and_ghost_user_ids() {
        assert!(BridgeNetworkDetector::is_bridge_bot_user_id(
            "@signalbot:example.org",
            "example.org"
        ));
        assert_eq!(
            BridgeNetworkDetector::detect_bridge_ghost_network(
                "@signalbot:example.org",
                "example.org"
            ),
            None
        );
        assert_eq!(
            BridgeNetworkDetector::detect_bridge_ghost_network(
                "@signal_uuid123:example.org",
                "example.org"
            ),
            Some(BridgeNetwork::Signal)
        );
        assert!(!BridgeNetworkDetector::is_bridge_user_id(
            "@signal_uuid123:other.org",
            "example.org"
        ));
    }

    #[test]
    fn detects_own_bridge_ghost_ids_across_distinct_dms() {
        let mut by_net: HashMap<BridgeNetwork, Vec<BTreeSet<String>>> = HashMap::new();
        by_net.insert(
            BridgeNetwork::WhatsApp,
            vec![
                BTreeSet::from([
                    "@whatsapp_39333:hs".to_string(),
                    "@whatsapp_barbara:hs".to_string(),
                ]),
                BTreeSet::from([
                    "@whatsapp_39333:hs".to_string(),
                    "@whatsapp_pietro:hs".to_string(),
                ]),
                // Duplicate room with same peer must not inflate peer count.
                BTreeSet::from([
                    "@whatsapp_39333:hs".to_string(),
                    "@whatsapp_pietro:hs".to_string(),
                ]),
            ],
        );
        let own = BridgeNetworkDetector::find_own_bridge_ghost_ids(&by_net);
        assert_eq!(own, HashSet::from(["@whatsapp_39333:hs".to_string()]));
    }

    #[test]
    fn detects_multiple_own_bridge_ghosts_for_same_network() {
        let mut by_net: HashMap<BridgeNetwork, Vec<BTreeSet<String>>> = HashMap::new();
        by_net.insert(
            BridgeNetwork::WhatsApp,
            vec![
                BTreeSet::from([
                    "@whatsapp_39333:hs".to_string(),
                    "@whatsapp_barbara:hs".to_string(),
                ]),
                BTreeSet::from([
                    "@whatsapp_39333:hs".to_string(),
                    "@whatsapp_pietro:hs".to_string(),
                ]),
                BTreeSet::from([
                    "@whatsapp_lid-108293355778217:hs".to_string(),
                    "@whatsapp_carlo:hs".to_string(),
                ]),
                BTreeSet::from([
                    "@whatsapp_lid-108293355778217:hs".to_string(),
                    "@whatsapp_davide:hs".to_string(),
                ]),
            ],
        );
        let own = BridgeNetworkDetector::find_own_bridge_ghost_ids(&by_net);
        assert_eq!(
            own,
            HashSet::from([
                "@whatsapp_39333:hs".to_string(),
                "@whatsapp_lid-108293355778217:hs".to_string(),
            ])
        );
    }

    #[test]
    fn ignores_strict_subset_duplicate_room_where_only_peer_spoke() {
        let mut by_net: HashMap<BridgeNetwork, Vec<BTreeSet<String>>> = HashMap::new();
        by_net.insert(
            BridgeNetwork::Vinted,
            vec![
                BTreeSet::from(["@vinted_peer:hs".to_string()]),
                BTreeSet::from([
                    "@vinted_me:hs".to_string(),
                    "@vinted_peer:hs".to_string(),
                ]),
            ],
        );
        let own = BridgeNetworkDetector::find_own_bridge_ghost_ids(&by_net);
        assert!(own.is_empty());
    }

    #[test]
    fn detects_own_custom_bridge_ghost_by_tu_display_name() {
        assert!(BridgeNetworkDetector::is_own_custom_bridge_ghost(
            "@vinted_12345:hs",
            Some("Tu"),
            "hs"
        ));
        assert!(!BridgeNetworkDetector::is_own_custom_bridge_ghost(
            "@whatsapp_12345:hs",
            Some("Tu"),
            "hs"
        ));
        assert!(!BridgeNetworkDetector::is_own_custom_bridge_ghost(
            "@vinted_12345:hs",
            Some("Mario"),
            "hs"
        ));
    }
}
