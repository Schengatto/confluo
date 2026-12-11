using Confluo.Core.Models;
using Xunit;

namespace Confluo.Core.Tests;

public sealed class BridgeNetworkDetectorTests
{
    [Fact]
    public void Catalog_HasAll29Networks()
    {
        Assert.Equal(29, BridgeNetworkCatalog.All.Count);
        Assert.Equal(Enum.GetValues<BridgeNetwork>().Length, BridgeNetworkCatalog.All.Count);
    }

    [Theory]
    [InlineData("@whatsapp_393331234567:example.org", BridgeNetwork.WhatsApp)]
    [InlineData("@instagram_998877:example.org", BridgeNetwork.Instagram)]
    [InlineData("@meta_554433:example.org", BridgeNetwork.Messenger)]
    [InlineData("@telegram_12345:example.org", BridgeNetwork.Telegram)]
    [InlineData("@signal_abcde:example.org", BridgeNetwork.Signal)]
    [InlineData("@gmessages_123:example.org", BridgeNetwork.GoogleMessages)]
    [InlineData("@gchat_123:example.org", BridgeNetwork.GoogleChat)]
    [InlineData("@gvoice_123:example.org", BridgeNetwork.GoogleVoice)]
    [InlineData("@discord_123456:example.org", BridgeNetwork.Discord)]
    [InlineData("@slack_u12345:example.org", BridgeNetwork.Slack)]
    [InlineData("@linkedin_abc:example.org", BridgeNetwork.LinkedIn)]
    [InlineData("@x_123:example.org", BridgeNetwork.X)]
    [InlineData("@reddit_u1:example.org", BridgeNetwork.Reddit)]
    [InlineData("@tumblr_u1:example.org", BridgeNetwork.Tumblr)]
    [InlineData("@line_u1:example.org", BridgeNetwork.Line)]
    [InlineData("@viber_u1:example.org", BridgeNetwork.Viber)]
    [InlineData("@snapchat_u1:example.org", BridgeNetwork.Snapchat)]
    [InlineData("@wechat_u1:example.org", BridgeNetwork.WeChat)]
    [InlineData("@groupme_u1:example.org", BridgeNetwork.GroupMe)]
    [InlineData("@subito_123:example.org", BridgeNetwork.Subito)]
    [InlineData("@vinted_123:example.org", BridgeNetwork.Vinted)]
    [InlineData("@ebay_123:example.org", BridgeNetwork.Ebay)]
    [InlineData("@airbnb_123:example.org", BridgeNetwork.Airbnb)]
    [InlineData("@wallapop_123:example.org", BridgeNetwork.Wallapop)]
    [InlineData("@claudebot:example.org", BridgeNetwork.Claude)]
    [InlineData("@chatgptbot:example.org", BridgeNetwork.ChatGpt)]
    [InlineData("@grokbot:example.org", BridgeNetwork.Grok)]
    [InlineData("@musebot:example.org", BridgeNetwork.Muse)]
    public void DetectNetwork_FromGhostOrBotUserId_ReturnsExpectedNetwork(string memberId, BridgeNetwork expected)
    {
        var detected = BridgeNetworkDetector.DetectNetwork(
            displayName: "Mario Rossi",
            topic: null,
            canonicalAlias: null,
            memberUserIds: new[] { "@me:example.org", memberId });

        Assert.Equal(expected, detected);
    }

    [Fact]
    public void DetectNetwork_PlainMatrixRoom_ReturnsMatrix()
    {
        var detected = BridgeNetworkDetector.DetectNetwork(
            displayName: "Progetto Confluo",
            topic: "Discussione sviluppo",
            canonicalAlias: "#confluo:example.org",
            memberUserIds: new[] { "@alice:example.org", "@bob:example.org" });

        Assert.Equal(BridgeNetwork.Matrix, detected);
    }

    [Fact]
    public void DetectNetwork_ExactDisplayNameMatchesNetwork()
    {
        var detected = BridgeNetworkDetector.DetectNetwork(
            displayName: "X",
            topic: null,
            canonicalAlias: null,
            memberUserIds: new[] { "@me:example.org" });

        Assert.Equal(BridgeNetwork.X, detected);
    }

    [Theory]
    [InlineData("WhatsApp Status Broadcast", null, null, true)]
    [InlineData("Status", "WhatsApp status updates from your contacts", null, true)]
    [InlineData("Status", null, "#status@broadcast:example.org", true)]
    [InlineData("Status", null, "#status_broadcast:example.org", true)]
    [InlineData("Gruppo Famiglia", "Chat di casa", null, false)]
    public void IsWhatsAppStatusRoom_MatchesExpected(string? name, string? topic, string? alias, bool expected)
    {
        Assert.Equal(expected, BridgeNetworkDetector.IsWhatsAppStatusRoom(name, topic, alias));
    }

    [Fact]
    public void IsBridgeBotRoom_DetectsBotRoomAndExcludesGhostConversation()
    {
        Assert.True(BridgeNetworkDetector.IsBridgeBotRoom(
            displayName: "WhatsApp bridge bot",
            memberUserIds: new[] { "@me:example.org", "@whatsappbot:example.org" },
            lastMessage: "Use `help` for help",
            isDirect: true,
            joinedMembersCount: 2));

        Assert.False(BridgeNetworkDetector.IsBridgeBotRoom(
            displayName: "Luca",
            memberUserIds: new[] { "@me:example.org", "@whatsapp_39333:example.org" },
            lastMessage: "Ciao!",
            isDirect: true,
            joinedMembersCount: 2));

        // AI assistant rooms should NOT be hidden as bridge bot rooms by exact name or bot prefix alone.
        Assert.False(BridgeNetworkDetector.IsBridgeBotRoom(
            displayName: "Claude Duet",
            memberUserIds: new[] { "@me:example.org", "@claudebot:example.org" },
            lastMessage: "Come posso aiutarti?",
            isDirect: true,
            joinedMembersCount: 2));
    }

    [Fact]
    public void UserIdHelpers_DistinguishBotsFromGhostsAndDomains()
    {
        Assert.True(BridgeNetworkDetector.IsBridgeBotUserId("@whatsappbot:example.org", "example.org"));
        Assert.False(BridgeNetworkDetector.IsBridgeBotUserId("@whatsappbot:other.org", "example.org"));
        Assert.False(BridgeNetworkDetector.IsBridgeBotUserId("@whatsapp_123:example.org", "example.org"));

        Assert.Equal(BridgeNetwork.WhatsApp, BridgeNetworkDetector.DetectBridgeGhostNetwork("@whatsapp_123:example.org", "example.org"));
        Assert.Null(BridgeNetworkDetector.DetectBridgeGhostNetwork("@whatsappbot:example.org", "example.org"));

        Assert.True(BridgeNetworkDetector.IsBridgeUserId("@subito_42:example.org", "example.org"));
        Assert.False(BridgeNetworkDetector.IsBridgeUserId("@alice:example.org", "example.org"));
    }
}
