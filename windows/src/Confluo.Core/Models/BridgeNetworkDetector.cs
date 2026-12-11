using System.Text;

namespace Confluo.Core.Models;

/// <summary>
/// Detects the source bridge network and whether a Matrix room is a Mautrix bridge management room.
/// Direct port of Android's BridgeNetworkDetector.
/// </summary>
public static class BridgeNetworkDetector
{
    private const string WhatsAppStatusRoomName = "whatsapp status broadcast";
    private const string WhatsAppStatusRoomTopic = "whatsapp status updates from your contacts";

    private static readonly string[] BotMessageMarkers =
    {
        "bridge bot",
        "management room",
        "use `help` for help",
        "specify a login flow",
        "successfully logged in as",
    };

    public static BridgeNetwork DetectNetwork(
        string? displayName,
        string? topic,
        string? canonicalAlias,
        IReadOnlyList<string> memberUserIds)
    {
        var haystackBuilder = new StringBuilder();
        foreach (var uid in memberUserIds)
        {
            haystackBuilder.Append(uid.ToLowerInvariant()).Append(' ');
        }

        if (!string.IsNullOrEmpty(displayName))
        {
            haystackBuilder.Append(displayName.ToLowerInvariant()).Append(' ');
        }

        if (!string.IsNullOrEmpty(canonicalAlias))
        {
            haystackBuilder.Append(canonicalAlias.ToLowerInvariant()).Append(' ');
        }

        if (!string.IsNullOrEmpty(topic))
        {
            haystackBuilder.Append(topic.ToLowerInvariant());
        }

        var haystack = haystackBuilder.ToString();

        // Check if displayName matches a network's exact display name (e.g. bot room "X", "WhatsApp", "Telegram").
        var trimmedName = displayName?.Trim().ToLowerInvariant() ?? string.Empty;
        if (trimmedName.Length > 0)
        {
            foreach (var info in BridgeNetworkCatalog.All)
            {
                if (info.Network != BridgeNetwork.Matrix &&
                    string.Equals(info.DisplayName, trimmedName, StringComparison.OrdinalIgnoreCase))
                {
                    return info.Network;
                }
            }
        }

        // Check ghost user / bot localpart prefixes first (e.g. @whatsapp_12345:example.org).
        foreach (var info in BridgeNetworkCatalog.All)
        {
            if (info.Network == BridgeNetwork.Matrix)
            {
                continue;
            }

            foreach (var uid in memberUserIds)
            {
                var lower = uid.ToLowerInvariant();
                var localpart = ExtractLocalpart(lower);
                if (info.BotLocalpartPrefixes.Any(prefix => localpart == prefix) ||
                    info.UserIdMarkers.Any(marker => lower.Contains(marker, StringComparison.Ordinal)))
                {
                    return info.Network;
                }
            }
        }

        // Fallback to room name / alias / topic (e.g. "WhatsApp bridge bot").
        foreach (var info in BridgeNetworkCatalog.All)
        {
            if (info.Network == BridgeNetwork.Matrix)
            {
                continue;
            }

            if (info.UserIdMarkers.Any(marker =>
                    !marker.StartsWith('@') && haystack.Contains(marker, StringComparison.Ordinal)))
            {
                return info.Network;
            }
        }

        return BridgeNetwork.Matrix;
    }

    /// <summary>
    /// Recognizes the "WhatsApp Status Broadcast" room created by mautrix-whatsapp for JID status@broadcast.
    /// </summary>
    public static bool IsWhatsAppStatusRoom(
        string? rawName,
        string? topic,
        string? canonicalAlias = null)
    {
        var name = rawName?.Trim().ToLowerInvariant() ?? string.Empty;
        var lowerTopic = topic?.Trim().ToLowerInvariant() ?? string.Empty;
        var alias = canonicalAlias?.ToLowerInvariant() ?? string.Empty;

        return name == WhatsAppStatusRoomName ||
               lowerTopic == WhatsAppStatusRoomTopic ||
               alias.Contains("status@broadcast", StringComparison.Ordinal) ||
               alias.Contains("status_broadcast", StringComparison.Ordinal);
    }

    public static bool IsBridgeBotRoom(
        string? displayName,
        IReadOnlyList<string> memberUserIds,
        string? lastMessage = null,
        bool isDirect = true,
        int? joinedMembersCount = null)
    {
        if (joinedMembersCount is > 2)
        {
            return false;
        }

        var hasGhostUser = memberUserIds.Any(uid =>
        {
            var lower = uid.ToLowerInvariant();
            return BridgeNetworkCatalog.All.Any(info =>
                info.Network != BridgeNetwork.Matrix &&
                info.UserIdMarkers.Any(marker => marker.StartsWith('@') && lower.Contains(marker, StringComparison.Ordinal)));
        });
        if (hasGhostUser)
        {
            return false;
        }

        var lowerName = displayName?.Trim().ToLowerInvariant() ?? string.Empty;
        if (lowerName.EndsWith("bridge bot", StringComparison.Ordinal) ||
            lowerName.Contains("mautrix-", StringComparison.Ordinal))
        {
            return true;
        }

        var isExactNetworkName = lowerName.Length > 0 && BridgeNetworkCatalog.All.Any(info =>
            info.Network != BridgeNetwork.Matrix &&
            info.Category != BridgeCategory.Ai &&
            string.Equals(info.DisplayName, lowerName, StringComparison.OrdinalIgnoreCase));
        if (isExactNetworkName)
        {
            return true;
        }

        var botPrefixes = BridgeNetworkCatalog.All
            .Where(info => info.Category != BridgeCategory.Ai)
            .SelectMany(info => info.BotLocalpartPrefixes)
            .ToArray();

        var hasOnlyBotAndSelf = isDirect && memberUserIds.Count > 0 && memberUserIds.Any(uid =>
        {
            var localpart = ExtractLocalpart(uid.ToLowerInvariant());
            return botPrefixes.Any(prefix => localpart == prefix);
        });
        if (hasOnlyBotAndSelf && memberUserIds.Count <= 2)
        {
            return true;
        }

        var lowerMsg = lastMessage?.ToLowerInvariant() ?? string.Empty;
        if (lowerMsg.Length > 0 && BotMessageMarkers.Any(m => lowerMsg.Contains(m, StringComparison.Ordinal)))
        {
            return true;
        }

        return false;
    }

    public static bool IsBridgeUserId(string userId, string homeserverDomain) =>
        DetectBridgeNetworkFromUserId(userId, homeserverDomain) is not null;

    public static BridgeNetwork? DetectBridgeNetworkFromUserId(string userId, string homeserverDomain)
    {
        var clean = userId.Trim().ToLowerInvariant();
        if (!clean.StartsWith('@') || !clean.Contains(':'))
        {
            return null;
        }

        var domain = homeserverDomain.Trim().ToLowerInvariant();
        if (domain.Length > 0 && !clean.EndsWith($":{domain}", StringComparison.Ordinal))
        {
            return null;
        }

        var localpart = ExtractLocalpart(clean);
        foreach (var info in BridgeNetworkCatalog.All)
        {
            if (info.Network == BridgeNetwork.Matrix)
            {
                continue;
            }

            if (info.BotLocalpartPrefixes.Any(prefix => localpart == prefix) ||
                info.UserIdMarkers.Any(marker => marker.StartsWith('@') && clean.Contains(marker, StringComparison.Ordinal)))
            {
                return info.Network;
            }
        }

        return null;
    }

    public static bool IsBridgeBotUserId(string userId, string homeserverDomain)
    {
        var clean = userId.Trim().ToLowerInvariant();
        if (!clean.StartsWith('@') || !clean.Contains(':'))
        {
            return false;
        }

        var domain = homeserverDomain.Trim().ToLowerInvariant();
        if (domain.Length > 0 && !clean.EndsWith($":{domain}", StringComparison.Ordinal))
        {
            return false;
        }

        var localpart = ExtractLocalpart(clean);
        return BridgeNetworkCatalog.All.Any(info =>
            info.Network != BridgeNetwork.Matrix &&
            info.BotLocalpartPrefixes.Any(prefix => localpart == prefix));
    }

    public static BridgeNetwork? DetectBridgeGhostNetwork(string userId, string homeserverDomain)
    {
        if (IsBridgeBotUserId(userId, homeserverDomain))
        {
            return null;
        }

        var clean = userId.Trim().ToLowerInvariant();
        if (!clean.StartsWith('@') || !clean.Contains(':'))
        {
            return null;
        }

        var domain = homeserverDomain.Trim().ToLowerInvariant();
        if (domain.Length > 0 && !clean.EndsWith($":{domain}", StringComparison.Ordinal))
        {
            return null;
        }

        foreach (var info in BridgeNetworkCatalog.All)
        {
            if (info.Network == BridgeNetwork.Matrix)
            {
                continue;
            }

            if (info.UserIdMarkers.Any(marker => marker.StartsWith('@') && clean.Contains(marker, StringComparison.Ordinal)))
            {
                return info.Network;
            }
        }

        return null;
    }

    private static readonly HashSet<BridgeNetwork> CustomBridgeSelfGhostNetworks =
    [
        BridgeNetwork.Subito,
        BridgeNetwork.Vinted,
        BridgeNetwork.Ebay,
        BridgeNetwork.Airbnb,
        BridgeNetwork.Wallapop,
    ];

    public static bool IsOwnCustomBridgeGhost(
        string senderUserId,
        string? senderDisplayName,
        string homeserverDomain)
    {
        if (string.IsNullOrWhiteSpace(senderDisplayName) ||
            !string.Equals(senderDisplayName.Trim(), "Tu", StringComparison.OrdinalIgnoreCase) ||
            string.IsNullOrWhiteSpace(homeserverDomain))
        {
            return false;
        }

        var network = DetectBridgeGhostNetwork(senderUserId, homeserverDomain);
        return network is { } n && CustomBridgeSelfGhostNetworks.Contains(n);
    }

    public static HashSet<string> FindOwnBridgeGhostIds(
        Dictionary<BridgeNetwork, List<HashSet<string>>> dmGhostsByNetwork)
    {
        var result = new HashSet<string>(StringComparer.Ordinal);
        foreach (var roomGhostSets in dmGhostsByNetwork.Values)
        {
            var distinctSets = new List<HashSet<string>>();
            foreach (var set in roomGhostSets)
            {
                if (!distinctSets.Any(existing => existing.SetEquals(set)))
                {
                    distinctSets.Add(set);
                }
            }

            if (distinctSets.Count < 2)
            {
                continue;
            }

            var counts = new Dictionary<string, int>(StringComparer.Ordinal);
            foreach (var ghosts in distinctSets)
            {
                foreach (var uid in ghosts)
                {
                    counts[uid] = counts.TryGetValue(uid, out var current) ? current + 1 : 1;
                }
            }

            if (counts.Count == 0)
            {
                continue;
            }

            var maxCount = counts.Values.Max();
            if (maxCount < 2)
            {
                continue;
            }

            var leaders = counts
                .Where(kv => kv.Value == maxCount)
                .Select(kv => kv.Key)
                .ToList();
            if (leaders.Count == 1)
            {
                result.Add(leaders[0]);
            }
        }

        return result;
    }

    private static string ExtractLocalpart(string lowerUserId)
    {
        var withoutAt = lowerUserId.StartsWith('@') ? lowerUserId[1..] : lowerUserId;
        var colonIdx = withoutAt.IndexOf(':');
        return colonIdx >= 0 ? withoutAt[..colonIdx] : withoutAt;
    }
}
