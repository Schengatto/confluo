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
            Profiles: new[] { "whatsapp", "push" });

        var (file, args) = BackendSetupRunner.BuildCommand(req);
        Assert.Equal("ssh", file);
        Assert.Contains("user@nas", args);
        Assert.Contains("'--access-mode' 'relay'", args[^1]);
    }
}
