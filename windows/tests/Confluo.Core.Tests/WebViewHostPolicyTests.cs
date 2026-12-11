using Confluo.Core.Models;
using Confluo.Core.Security;
using Xunit;

namespace Confluo.Core.Tests;

public sealed class WebViewHostPolicyTests
{
    [Theory]
    [InlineData("ebay.it", "ebay.it", true)]
    [InlineData("www.ebay.it", "ebay.it", true)]
    [InlineData("signin.ebay.it.", "ebay.it", true)]
    [InlineData("ebay.evil.com", "ebay.it", false)]
    [InlineData("notebay.it", "ebay.it", false)]
    [InlineData("", "ebay.it", false)]
    [InlineData(null, "ebay.it", false)]
    public void HostMatchesDomain_EnforcesDnsLabelBoundaries(string? host, string domain, bool expected)
    {
        Assert.Equal(expected, WebViewHostPolicy.HostMatchesDomain(host, domain));
    }

    [Theory]
    [InlineData(BridgeNetwork.Ebay, "signin.ebay.it", true)]
    [InlineData(BridgeNetwork.Ebay, "accounts.google.com", true)]
    [InlineData(BridgeNetwork.Ebay, "evil-ebay.com", false)]
    [InlineData(BridgeNetwork.Subito, "areariservata.subito.it", true)]
    [InlineData(BridgeNetwork.Subito, "login.adevinta.com", true)]
    [InlineData(BridgeNetwork.Subito, "phishing.example.com", false)]
    [InlineData(BridgeNetwork.Vinted, "www.vinted.it", true)]
    [InlineData(BridgeNetwork.Vinted, "challenges.cloudflare.com", true)]
    [InlineData(BridgeNetwork.Vinted, "vinted.evil.org", false)]
    [InlineData(BridgeNetwork.Airbnb, "www.airbnb.it", true)]
    [InlineData(BridgeNetwork.Airbnb, "client-api.arkoselabs.com", true)]
    [InlineData(BridgeNetwork.Airbnb, "airbnb.attacker.net", false)]
    [InlineData(BridgeNetwork.Wallapop, "it.wallapop.com", true)]
    [InlineData(BridgeNetwork.Wallapop, "iam.wallapop.com", true)]
    [InlineData(BridgeNetwork.Wallapop, "wallapop.evil.com", false)]
    public void IsAllowedNavigationHost_ValidatesPerNetwork(BridgeNetwork network, string host, bool expected)
    {
        Assert.Equal(expected, WebViewHostPolicy.IsAllowedNavigationHost(network, host));
    }

    [Fact]
    public void WallapopWebHost_ExcludesIamAndAuthSubdomains()
    {
        Assert.True(WebViewHostPolicy.IsWallapopWebHost("it.wallapop.com"));
        Assert.True(WebViewHostPolicy.IsWallapopWebHost("www.wallapop.com"));
        Assert.False(WebViewHostPolicy.IsWallapopWebHost("iam.wallapop.com"));
        Assert.False(WebViewHostPolicy.IsWallapopWebHost("auth.wallapop.com"));

        Assert.True(WebViewHostPolicy.IsWallapopAuthPath("/login"));
        Assert.True(WebViewHostPolicy.IsWallapopAuthPath("/oauth/callback"));
        Assert.False(WebViewHostPolicy.IsWallapopAuthPath("/app/chat"));
    }

    [Fact]
    public void EbayAndAirbnbAuthAndInboxChecks_WorkAsExpected()
    {
        Assert.True(WebViewHostPolicy.IsEbayAuthOrErrorUrl("signin.ebay.it", "/ws/eBayISAPI.dll"));
        Assert.False(WebViewHostPolicy.IsEbayAuthOrErrorUrl("www.ebay.it", "/cnt/ViewMessage"));
        Assert.True(WebViewHostPolicy.IsEbayInboxOrAccountPath("/cnt/ViewMessage?id=1"));
        Assert.True(WebViewHostPolicy.IsEbayInboxOrAccountPath("/mye/myebay/summary"));

        Assert.True(WebViewHostPolicy.IsAirbnbAuthOrErrorUrl("www.airbnb.it", "/login"));
        Assert.False(WebViewHostPolicy.IsAirbnbAuthOrErrorUrl("www.airbnb.it", "/guest/messages"));
        Assert.True(WebViewHostPolicy.IsAirbnbInboxOrAccountPath("/guest/messages"));
        Assert.True(WebViewHostPolicy.IsAirbnbInboxOrAccountPath("/hosting/inbox"));
    }

    [Fact]
    public void IsAcceptedOAuthCallback_ChecksStateAndRedirectUri()
    {
        var redirect = new WebViewHostPolicy.UrlParts("https", "bridge.example.org", 443, "/oauth/callback/", null);
        var validCallback = new WebViewHostPolicy.UrlParts("https", "bridge.example.org", 443, "/oauth/callback", "csrf-123");
        var wrongState = validCallback with { State = "wrong" };
        var wrongHost = validCallback with { Host = "evil.example.org" };
        var httpCallback = validCallback with { Scheme = "http" };

        Assert.True(WebViewHostPolicy.IsAcceptedOAuthCallback(validCallback, "csrf-123", redirect));
        Assert.False(WebViewHostPolicy.IsAcceptedOAuthCallback(wrongState, "csrf-123", redirect));
        Assert.False(WebViewHostPolicy.IsAcceptedOAuthCallback(wrongHost, "csrf-123", redirect));
        Assert.False(WebViewHostPolicy.IsAcceptedOAuthCallback(httpCallback, "csrf-123", redirect));
        Assert.True(WebViewHostPolicy.IsAcceptedOAuthCallback(validCallback, "csrf-123", null));
        Assert.False(WebViewHostPolicy.IsAcceptedOAuthCallback(httpCallback, "csrf-123", null));
    }
}
