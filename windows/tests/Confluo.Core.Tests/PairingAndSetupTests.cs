using Confluo.Core.Models;
using Confluo.Core.Pairing;
using Confluo.Core.Setup;
using Xunit;

namespace Confluo.Core.Tests;

public class PairingAndSetupTests
{
    [Fact]
    public void PairingUri_RoundtripAndExpiry()
    {
        var uri = PairingUri.Build(
            "https://u-123.relay.confluo.app/",
            "lorenzo",
            loginToken: "tok_abc",
            pushUrl: "https://u-123.relay.confluo.app/_confluo/push/",
            ttlSeconds: 300,
            nowEpochSec: 1_700_000_000);

        Assert.StartsWith("confluo://pair?", uri);

        var parsed = PairingUri.Parse(uri, nowEpochSec: 1_700_000_100);
        Assert.Equal("https://u-123.relay.confluo.app", parsed.Homeserver);
        Assert.Equal("lorenzo", parsed.Username);
        Assert.Equal("tok_abc", parsed.LoginToken);
        Assert.Equal("https://u-123.relay.confluo.app/_confluo/push", parsed.PushUrl);

        Assert.Throws<FormatException>(() => PairingUri.Parse(uri, nowEpochSec: 1_700_000_500));

        var png = PairingUri.RenderQrPng(uri);
        Assert.True(png.Length > 100);
        Assert.Equal(0x89, png[0]);
        Assert.Equal(0x50, png[1]);
        Assert.Equal(0x4E, png[2]);
        Assert.Equal(0x47, png[3]);
    }

    [Fact]
    public void PairingUri_RejectsInsecureHomeserver()
    {
        Assert.Throws<ArgumentException>(() =>
            PairingUri.Build("http://evil.example.com", "lorenzo"));
    }

    [Fact]
    public void BackendSetupRunner_BuildsRelayAndSshCommands()
    {
        var req = new BackendSetupRequest(
            IsSshRemote: true,
            ScriptOrRemoteTarget: "user@nas",
            AccessMode: BackendAccessMode.Relay,
            AdminUser: "lorenzo",
            Profiles: new[] { "whatsapp", "signal" });

        var (file, args) = BackendSetupRunner.BuildCommand(req);
        Assert.Equal("ssh", file);
        Assert.Contains("user@nas", args);
        Assert.Contains("'--access-mode' 'relay'", args[^1]);
    }

    [Fact]
    public void BackendSetupRunner_MapsDockerProfilesAndBuildsAddProfileCommand()
    {
        Assert.Equal("whatsapp", BackendSetupRunner.DockerProfileFor(BridgeNetwork.WhatsApp));
        Assert.Equal("meta", BackendSetupRunner.DockerProfileFor(BridgeNetwork.Messenger));
        Assert.Equal("custom", BackendSetupRunner.DockerProfileFor(BridgeNetwork.Subito));
        Assert.Equal("ai", BackendSetupRunner.DockerProfileFor(BridgeNetwork.Claude));
        Assert.Null(BackendSetupRunner.DockerProfileFor(BridgeNetwork.Matrix));

        var (localBin, localArgs) = BackendSetupRunner.BuildAddProfileCommand(false, "backend/confluo_setup.py", "signal");
        Assert.Equal("python", localBin);
        Assert.Contains("--add-profile", localArgs);
        Assert.Contains("signal", localArgs);
        Assert.Contains("--json-events", localArgs);

        var (sshBin, sshArgs) = BackendSetupRunner.BuildAddProfileCommand(true, "user@nas", "instagram");
        Assert.Equal("ssh", sshBin);
        Assert.Contains("user@nas", sshArgs);
        Assert.Contains("'--add-profile' 'instagram'", sshArgs[^1]);

        var (_, tgArgs) = BackendSetupRunner.BuildAddProfileCommand(
            false,
            "backend/confluo_setup.py",
            "telegram",
            telegramApiId: "123456",
            telegramApiHash: "abcdef1234");
        Assert.Contains("--telegram-api-id", tgArgs);
        Assert.Contains("123456", tgArgs);
        Assert.Contains("--telegram-api-hash", tgArgs);
        Assert.Contains("abcdef1234", tgArgs);
    }

    [Fact]
    public void BackendSetupRunner_ValidatesTelegramCredentials()
    {
        Assert.NotNull(BackendSetupRunner.ValidateTelegramCredentials("", "abc"));
        Assert.NotNull(BackendSetupRunner.ValidateTelegramCredentials("12a4", "abc"));
        Assert.NotNull(BackendSetupRunner.ValidateTelegramCredentials("12345", ""));
        Assert.NotNull(BackendSetupRunner.ValidateTelegramCredentials("12345", "ab cd"));
        Assert.Null(BackendSetupRunner.ValidateTelegramCredentials(" 12345 ", " deadbeef "));
    }
}
