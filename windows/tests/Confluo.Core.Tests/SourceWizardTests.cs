using Confluo.Core.Models;
using Xunit;

namespace Confluo.Core.Tests;

public sealed class SourceWizardTests
{
    [Fact]
    public void ExtractsWhatsAppPairingCode()
    {
        var prompt = SourceWizardParser.ParsePrompt(
            BridgeNetwork.WhatsApp,
            "Enter pairing code ABCD-1234 on your phone");
        Assert.Equal(SourceWizardPromptKind.PairingCode, prompt.Kind);
        Assert.Equal("ABCD-1234", prompt.Code);
    }

    [Fact]
    public void ClassifiesQrImageMessage()
    {
        var msg = new ChatMessage(
            Id: "$qr1",
            EventId: "$qr1",
            SenderId: "@whatsappbot:example.com",
            SenderName: "WhatsApp",
            SenderAvatarUrl: null,
            IsOwn: false,
            TimestampMs: 1000,
            Body: "Scan QR",
            Kind: MessageKind.Image,
            MediaMxcUri: "mxc://example.com/qr123");

        var action = SourceWizardParser.ClassifyBotMessage(
            BridgeNetwork.WhatsApp,
            msg,
            lastCommand: "login qr",
            awaitingManagementRoom: false,
            awaitingCancel: false);

        Assert.Equal(SourceWizardReplyKind.ShowQr, action.Kind);
        Assert.Equal("mxc://example.com/qr123", action.MxcUrl);
    }

    [Fact]
    public void ClassifiesLoginSuccessAndExtractsAccount()
    {
        var msg = new ChatMessage(
            Id: "$ok1",
            EventId: "$ok1",
            SenderId: "@whatsappbot:example.com",
            SenderName: "WhatsApp",
            SenderAvatarUrl: null,
            IsOwn: false,
            TimestampMs: 1000,
            Body: "Successfully logged in as +393331234567!",
            Kind: MessageKind.Text);

        var action = SourceWizardParser.ClassifyBotMessage(
            BridgeNetwork.WhatsApp,
            msg,
            lastCommand: "login qr",
            awaitingManagementRoom: false,
            awaitingCancel: false);

        Assert.Equal(SourceWizardReplyKind.LoginSuccess, action.Kind);
        Assert.Equal("+393331234567", action.AccountLabel);
    }

    [Fact]
    public void ComposesPhoneNumbers()
    {
        Assert.Equal("+393331234567", SourceWizardParser.ComposePhoneNumber("+39", "333 123 4567"));
        Assert.Equal("+4179123", SourceWizardParser.ComposePhoneNumber("+39", "+41 79 123"));
    }
}
