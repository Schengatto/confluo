using Confluo.Core.Models;
using Xunit;

namespace Confluo.Core.Tests;

public sealed class OwnBridgeGhostTests
{
    [Fact]
    public void FindsOwnBridgeGhostAcrossDistinctDms()
    {
        var byNet = new Dictionary<BridgeNetwork, List<HashSet<string>>>
        {
            [BridgeNetwork.WhatsApp] =
            [
                new HashSet<string>(StringComparer.Ordinal) { "@whatsapp_39333:hs", "@whatsapp_barbara:hs" },
                new HashSet<string>(StringComparer.Ordinal) { "@whatsapp_39333:hs", "@whatsapp_pietro:hs" },
                new HashSet<string>(StringComparer.Ordinal) { "@whatsapp_39333:hs", "@whatsapp_pietro:hs" },
            ],
        };

        var own = BridgeNetworkDetector.FindOwnBridgeGhostIds(byNet);
        Assert.Equal(new HashSet<string>(StringComparer.Ordinal) { "@whatsapp_39333:hs" }, own);
    }

    [Fact]
    public void FindsMultipleOwnBridgeGhostsForSameNetwork()
    {
        var byNet = new Dictionary<BridgeNetwork, List<HashSet<string>>>
        {
            [BridgeNetwork.WhatsApp] =
            [
                new HashSet<string>(StringComparer.Ordinal) { "@whatsapp_39333:hs", "@whatsapp_barbara:hs" },
                new HashSet<string>(StringComparer.Ordinal) { "@whatsapp_39333:hs", "@whatsapp_pietro:hs" },
                new HashSet<string>(StringComparer.Ordinal) { "@whatsapp_lid-108293355778217:hs", "@whatsapp_carlo:hs" },
                new HashSet<string>(StringComparer.Ordinal) { "@whatsapp_lid-108293355778217:hs", "@whatsapp_davide:hs" },
            ],
        };

        var own = BridgeNetworkDetector.FindOwnBridgeGhostIds(byNet);
        Assert.Equal(
            new HashSet<string>(StringComparer.Ordinal)
            {
                "@whatsapp_39333:hs",
                "@whatsapp_lid-108293355778217:hs",
            },
            own);
    }

    [Fact]
    public void IgnoresStrictSubsetDuplicateRoomWhereOnlyPeerSpoke()
    {
        var byNet = new Dictionary<BridgeNetwork, List<HashSet<string>>>
        {
            [BridgeNetwork.Vinted] =
            [
                new HashSet<string>(StringComparer.Ordinal) { "@vinted_peer:hs" },
                new HashSet<string>(StringComparer.Ordinal) { "@vinted_me:hs", "@vinted_peer:hs" },
            ],
        };

        Assert.Empty(BridgeNetworkDetector.FindOwnBridgeGhostIds(byNet));
    }

    [Fact]
    public void DetectsCustomBridgeSelfGhostByTuDisplayName()
    {
        Assert.True(BridgeNetworkDetector.IsOwnCustomBridgeGhost("@vinted_12345:hs", "Tu", "hs"));
        Assert.False(BridgeNetworkDetector.IsOwnCustomBridgeGhost("@whatsapp_12345:hs", "Tu", "hs"));
        Assert.False(BridgeNetworkDetector.IsOwnCustomBridgeGhost("@vinted_12345:hs", "Mario", "hs"));
    }
}
