import Foundation

/// Detects the origin network and whether a Matrix room is a Mautrix bridge management chat.
public enum BridgeNetworkDetector {
    private static let whatsAppStatusRoomName = "whatsapp status broadcast"
    private static let whatsAppStatusRoomTopic = "whatsapp status updates from your contacts"

    public static func detectNetwork(
        displayName: String?,
        topic: String?,
        canonicalAlias: String?,
        memberUserIds: [String]
    ) -> BridgeNetwork {
        var haystackParts: [String] = memberUserIds.map { $0.lowercased() }
        if let displayName { haystackParts.append(displayName.lowercased()) }
        if let canonicalAlias { haystackParts.append(canonicalAlias.lowercased()) }
        if let topic { haystackParts.append(topic.lowercased()) }
        let haystack = haystackParts.joined(separator: " ")

        let trimmedName = displayName?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        if !trimmedName.isEmpty {
            if let exact = BridgeNetwork.allCases.first(where: {
                $0 != .matrix && $0.displayName.lowercased() == trimmedName
            }) {
                return exact
            }
        }

        // Check ghost user / bot localparts and userId markers first.
        for network in BridgeNetwork.allCases where network != .matrix {
            let matchesMember = memberUserIds.contains { uid in
                let lower = uid.lowercased()
                let localpart = extractLocalpart(from: lower)
                if network.botLocalpartPrefixes.contains(localpart) {
                    return true
                }
                return network.userIdMarkers.contains { marker in
                    lower.contains(marker)
                }
            }
            if matchesMember {
                return network
            }
        }

        // Fallback to room name / alias / topic markers.
        for network in BridgeNetwork.allCases where network != .matrix {
            let matchesHaystack = network.userIdMarkers.contains { marker in
                !marker.hasPrefix("@") && haystack.contains(marker)
            }
            if matchesHaystack {
                return network
            }
        }

        return .matrix
    }

    /// Recognizes the "WhatsApp Status Broadcast" room created by mautrix-whatsapp for `status@broadcast`.
    public static func isWhatsAppStatusRoom(
        rawName: String?,
        topic: String?,
        canonicalAlias: String? = nil
    ) -> Bool {
        let name = rawName?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        let lowerTopic = topic?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        let alias = canonicalAlias?.lowercased() ?? ""
        return name == whatsAppStatusRoomName
            || lowerTopic == whatsAppStatusRoomTopic
            || alias.contains("status@broadcast")
            || alias.contains("status_broadcast")
    }

    public static func isBridgeBotRoom(
        displayName: String?,
        memberUserIds: [String],
        lastMessage: String? = nil,
        isDirect: Bool = true,
        joinedMembersCount: Int? = nil
    ) -> Bool {
        if let joinedMembersCount, joinedMembersCount > 2 {
            return false
        }

        let hasGhostUser = memberUserIds.contains { uid in
            let lower = uid.lowercased()
            return BridgeNetwork.allCases.contains { net in
                net != .matrix && net.userIdMarkers.contains { marker in
                    marker.hasPrefix("@") && lower.contains(marker)
                }
            }
        }
        if hasGhostUser {
            return false
        }

        let lowerName = displayName?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() ?? ""
        if lowerName.hasSuffix("bridge bot") || lowerName.contains("mautrix-") {
            return true
        }

        let isExactNetworkName = !lowerName.isEmpty && BridgeNetwork.allCases.contains {
            $0 != .matrix && $0.category != .ai && $0.displayName.lowercased() == lowerName
        }
        if isExactNetworkName {
            return true
        }

        let botPrefixes = Set(
            BridgeNetwork.allCases
                .filter { $0.category != .ai }
                .flatMap(\.botLocalpartPrefixes)
        )
        let hasBotMember = isDirect && !memberUserIds.isEmpty && memberUserIds.contains { uid in
            let localpart = extractLocalpart(from: uid.lowercased())
            return botPrefixes.contains(localpart)
        }
        if hasBotMember && memberUserIds.count <= 2 {
            return true
        }

        let lowerMsg = lastMessage?.lowercased() ?? ""
        if !lowerMsg.isEmpty {
            let botMsgMarkers = [
                "bridge bot",
                "management room",
                "use `help` for help",
                "specify a login flow",
                "successfully logged in as",
            ]
            if botMsgMarkers.contains(where: { lowerMsg.contains($0) }) {
                return true
            }
        }

        return false
    }

    public static func isBridgeUserId(_ userId: String, homeserverDomain: String) -> Bool {
        detectBridgeNetworkFromUserId(userId, homeserverDomain: homeserverDomain) != nil
    }

    public static func detectBridgeNetworkFromUserId(
        _ userId: String,
        homeserverDomain: String
    ) -> BridgeNetwork? {
        let clean = userId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard clean.hasPrefix("@"), clean.contains(":") else { return nil }
        let domain = homeserverDomain.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !domain.isEmpty && !clean.hasSuffix(":\(domain)") {
            return nil
        }
        let localpart = extractLocalpart(from: clean)
        return BridgeNetwork.allCases.first { net in
            net != .matrix && (
                net.botLocalpartPrefixes.contains(localpart)
                    || net.userIdMarkers.contains { marker in
                        marker.hasPrefix("@") && clean.contains(marker)
                    }
            )
        }
    }

    public static func isBridgeBotUserId(_ userId: String, homeserverDomain: String) -> Bool {
        let clean = userId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard clean.hasPrefix("@"), clean.contains(":") else { return false }
        let domain = homeserverDomain.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !domain.isEmpty && !clean.hasSuffix(":\(domain)") {
            return false
        }
        let localpart = extractLocalpart(from: clean)
        return BridgeNetwork.allCases.contains { net in
            net != .matrix && net.botLocalpartPrefixes.contains(localpart)
        }
    }

    public static func detectBridgeGhostNetwork(
        _ userId: String,
        homeserverDomain: String
    ) -> BridgeNetwork? {
        if isBridgeBotUserId(userId, homeserverDomain: homeserverDomain) {
            return nil
        }
        let clean = userId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard clean.hasPrefix("@"), clean.contains(":") else { return nil }
        let domain = homeserverDomain.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !domain.isEmpty && !clean.hasSuffix(":\(domain)") {
            return nil
        }
        return BridgeNetwork.allCases.first { net in
            net != .matrix && net.userIdMarkers.contains { marker in
                marker.hasPrefix("@") && clean.contains(marker)
            }
        }
    }

    private static let customBridgeSelfGhostNetworks: Set<BridgeNetwork> = [
        .subito, .vinted, .ebay, .airbnb, .wallapop
    ]

    public static func isOwnCustomBridgeGhost(
        _ senderUserId: String,
        displayName: String?,
        homeserverDomain: String
    ) -> Bool {
        guard let displayName,
              displayName.trimmingCharacters(in: .whitespacesAndNewlines).caseInsensitiveCompare("Tu") == .orderedSame,
              !homeserverDomain.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return false
        }
        guard let network = detectBridgeGhostNetwork(senderUserId, homeserverDomain: homeserverDomain) else {
            return false
        }
        return customBridgeSelfGhostNetworks.contains(network)
    }

    public static func findOwnBridgeGhostIds(
        _ dmGhostsByNetwork: [BridgeNetwork: [Set<String>]]
    ) -> Set<String> {
        var result: Set<String> = []
        for roomGhostSets in dmGhostsByNetwork.values {
            var distinctSets: [Set<String>] = []
            for set in roomGhostSets where !set.isEmpty && !distinctSets.contains(set) {
                distinctSets.append(set)
            }
            let maximalSets = distinctSets.filter { candidate in
                !distinctSets.contains { other in
                    other.count > candidate.count && candidate.isSubset(of: other)
                }
            }
            guard maximalSets.count >= 2 else { continue }
            var counts: [String: Int] = [:]
            for ghosts in maximalSets {
                for uid in ghosts {
                    counts[uid, default: 0] += 1
                }
            }
            for (uid, count) in counts where count >= 2 {
                result.insert(uid)
            }
        }
        return result
    }

    private static func extractLocalpart(from lowercasedUserId: String) -> String {
        let withoutAt = lowercasedUserId.hasPrefix("@")
            ? String(lowercasedUserId.dropFirst())
            : lowercasedUserId
        if let colonIndex = withoutAt.firstIndex(of: ":") {
            return String(withoutAt[..<colonIndex])
        }
        return withoutAt
    }
}
