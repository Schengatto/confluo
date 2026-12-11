using Confluo.Core.Models;

namespace Confluo.Core.Security;

/// <summary>
/// Pure host/URL checks used by custom bridge login WebViews.
/// Hosts are compared on DNS label boundaries: "ebay.it" and "www.ebay.it" match,
/// whereas "ebay.evil.com" or "notebay.it" do not.
/// Direct port of Android's WebViewHostPolicy.kt.
/// </summary>
public static class WebViewHostPolicy
{
    private static readonly string[] EbayDomains =
    {
        "ebay.com", "ebay.it", "ebay.de", "ebay.fr", "ebay.es", "ebay.co.uk", "ebay.ie", "ebay.at",
        "ebay.ch", "ebay.be", "ebay.nl", "ebay.pl", "ebay.ca", "ebay.com.au", "ebay.com.hk",
        "ebay.com.sg", "ebay.com.my", "ebay.ph", "ebay.in", "ebay.co.jp", "ebay.cn",
    };

    private static readonly string[] SubitoDomains = { "subito.it" };

    private static readonly string[] WallapopDomains = { "wallapop.com" };

    private static readonly HashSet<string> WallapopWebHosts = new(StringComparer.OrdinalIgnoreCase)
    {
        "wallapop.com",
        "www.wallapop.com",
        "it.wallapop.com",
        "es.wallapop.com",
        "fr.wallapop.com",
        "pt.wallapop.com",
        "uk.wallapop.com",
    };

    private static readonly string[] VintedDomains =
    {
        "vinted.it", "vinted.fr", "vinted.de", "vinted.es", "vinted.co.uk", "vinted.com",
        "vinted.nl", "vinted.be", "vinted.pt", "vinted.pl", "vinted.at", "vinted.cz",
        "vinted.sk", "vinted.hu", "vinted.ro", "vinted.se", "vinted.dk", "vinted.fi",
        "vinted.lt", "vinted.lu", "vinted.gr", "vinted.hr", "vinted.ie",
    };

    private static readonly string[] AirbnbDomains =
    {
        "airbnb.com", "airbnb.it", "airbnb.co.uk", "airbnb.fr", "airbnb.de", "airbnb.es",
        "airbnb.pt", "airbnb.nl", "airbnb.be", "airbnb.ch", "airbnb.at", "airbnb.ie",
        "airbnb.pl", "airbnb.se", "airbnb.dk", "airbnb.no", "airbnb.fi", "airbnb.gr",
        "airbnb.cz", "airbnb.hu", "airbnb.ro", "airbnb.hr", "airbnb.ca", "airbnb.com.au",
        "airbnb.co.jp", "airbnb.com.br", "airbnb.mx", "airbnb.co.in", "airbnb.co.nz",
        "airbnb.com.sg", "airbnb.com.hk", "airbnb.com.tw", "airbnb.co.kr", "airbnb.ae",
        "airbnb.co.za",
    };

    private static readonly string[] MarketplaceSsoDomains =
    {
        "google.com", "google.it", "gstatic.com", "googleusercontent.com",
        "apple.com",
        "facebook.com", "facebook.net",
        "captcha-delivery.com",
        "challenges.cloudflare.com",
        "hcaptcha.com",
        "recaptcha.net",
    };

    private static readonly string[] SubitoSsoDomains =
        MarketplaceSsoDomains.Concat(new[] { "adevinta.com", "adevinta.it" }).ToArray();

    private static readonly string[] AirbnbSsoDomains =
        MarketplaceSsoDomains.Concat(new[] { "arkoselabs.com", "funcaptcha.com" }).ToArray();

    public static bool HostMatchesDomain(string? host, string domain)
    {
        if (string.IsNullOrWhiteSpace(host))
        {
            return false;
        }

        var h = host.ToLowerInvariant().TrimEnd('.');
        if (h.Length == 0)
        {
            return false;
        }

        return h == domain || h.EndsWith($".{domain}", StringComparison.Ordinal);
    }

    public static bool IsEbayHost(string? host) =>
        EbayDomains.Any(d => HostMatchesDomain(host, d));

    public static bool IsSubitoHost(string? host) =>
        SubitoDomains.Any(d => HostMatchesDomain(host, d));

    public static bool IsVintedHost(string? host) =>
        VintedDomains.Any(d => HostMatchesDomain(host, d));

    public static bool IsAirbnbHost(string? host) =>
        AirbnbDomains.Any(d => HostMatchesDomain(host, d));

    public static bool IsWallapopHost(string? host) =>
        WallapopDomains.Any(d => HostMatchesDomain(host, d));

    public static bool IsWallapopWebHost(string? host)
    {
        if (string.IsNullOrWhiteSpace(host))
        {
            return false;
        }

        return WallapopWebHosts.Contains(host.ToLowerInvariant().TrimEnd('.'));
    }

    public static bool IsAllowedWallapopNavigationHost(string? host) =>
        IsWallapopHost(host) || MarketplaceSsoDomains.Any(d => HostMatchesDomain(host, d));

    public static bool IsWallapopAuthPath(string? path)
    {
        var lower = path?.ToLowerInvariant() ?? string.Empty;
        return lower.Contains("/login", StringComparison.Ordinal) ||
               lower.Contains("/signup", StringComparison.Ordinal) ||
               lower.Contains("/register", StringComparison.Ordinal) ||
               lower.Contains("/auth", StringComparison.Ordinal) ||
               lower.Contains("/signin", StringComparison.Ordinal) ||
               lower.Contains("/oauth", StringComparison.Ordinal) ||
               lower.Contains("/welcome", StringComparison.Ordinal);
    }

    public static bool IsAllowedSubitoNavigationHost(string? host) =>
        IsSubitoHost(host) || SubitoSsoDomains.Any(d => HostMatchesDomain(host, d));

    public static bool IsAllowedVintedNavigationHost(string? host) =>
        IsVintedHost(host) || MarketplaceSsoDomains.Any(d => HostMatchesDomain(host, d));

    public static bool IsAllowedAirbnbNavigationHost(string? host) =>
        IsAirbnbHost(host) || AirbnbSsoDomains.Any(d => HostMatchesDomain(host, d));

    public static bool IsAllowedEbayNavigationHost(string? host, string? oauthRedirectHost = null)
    {
        if (IsEbayHost(host) || MarketplaceSsoDomains.Any(d => HostMatchesDomain(host, d)))
        {
            return true;
        }

        if (!string.IsNullOrWhiteSpace(oauthRedirectHost) &&
            string.Equals(host, oauthRedirectHost, StringComparison.OrdinalIgnoreCase))
        {
            return true;
        }

        return false;
    }

    public static bool IsAllowedNavigationHost(
        BridgeNetwork network,
        string? host,
        string? oauthRedirectHost = null) => network switch
    {
        BridgeNetwork.LinkedIn => new[] { "linkedin.com", "licdn.com" }.Any(d => HostMatchesDomain(host, d)),
        BridgeNetwork.Messenger => new[] { "facebook.com", "messenger.com", "fbcdn.net", "meta.com" }.Any(d => HostMatchesDomain(host, d)),
        BridgeNetwork.Subito => IsAllowedSubitoNavigationHost(host),
        BridgeNetwork.Vinted => IsAllowedVintedNavigationHost(host),
        BridgeNetwork.Ebay => IsAllowedEbayNavigationHost(host, oauthRedirectHost),
        BridgeNetwork.Airbnb => IsAllowedAirbnbNavigationHost(host),
        BridgeNetwork.Wallapop => IsAllowedWallapopNavigationHost(host),
        _ => false,
    };

    public static bool IsEbayAuthOrErrorUrl(string? host, string? path)
    {
        var h = host?.ToLowerInvariant().TrimEnd('.') ?? string.Empty;
        var p = path?.ToLowerInvariant() ?? string.Empty;
        if (h.StartsWith("signin.", StringComparison.Ordinal) ||
            h.StartsWith("auth.", StringComparison.Ordinal) ||
            h.StartsWith("auth2.", StringComparison.Ordinal) ||
            h.StartsWith("accounts.", StringComparison.Ordinal))
        {
            return true;
        }

        return p.Contains("/signin", StringComparison.Ordinal) ||
               p.Contains("/splashui", StringComparison.Ordinal) ||
               p.Contains("/n/error", StringComparison.Ordinal) ||
               p.Contains("/challenge", StringComparison.Ordinal) ||
               p.Contains("/captcha", StringComparison.Ordinal) ||
               p.Contains("/ws/ebayisapi.dll", StringComparison.Ordinal);
    }

    public static bool IsEbayInboxOrAccountPath(string? path)
    {
        var p = path?.ToLowerInvariant() ?? string.Empty;
        return p.StartsWith("/cnt/viewmessage", StringComparison.Ordinal) ||
               p.StartsWith("/cnt/", StringComparison.Ordinal) ||
               p.StartsWith("/mye/", StringComparison.Ordinal) ||
               p.StartsWith("/mesg", StringComparison.Ordinal);
    }

    public static bool IsAirbnbAuthOrErrorUrl(string? host, string? path)
    {
        var h = host?.ToLowerInvariant().TrimEnd('.') ?? string.Empty;
        var p = path?.ToLowerInvariant() ?? string.Empty;
        if (h.StartsWith("auth.", StringComparison.Ordinal) ||
            h.StartsWith("accounts.", StringComparison.Ordinal))
        {
            return true;
        }

        return p.Contains("/login", StringComparison.Ordinal) ||
               p.Contains("/signup", StringComparison.Ordinal) ||
               p.Contains("/authenticate", StringComparison.Ordinal) ||
               p.Contains("/oauth", StringComparison.Ordinal) ||
               p.Contains("/challenge", StringComparison.Ordinal) ||
               p.Contains("/captcha", StringComparison.Ordinal) ||
               p.Contains("/error", StringComparison.Ordinal);
    }

    public static bool IsAirbnbInboxOrAccountPath(string? path)
    {
        var p = path?.ToLowerInvariant() ?? string.Empty;
        return p.StartsWith("/guest/messages", StringComparison.Ordinal) ||
               p.StartsWith("/guest/inbox", StringComparison.Ordinal) ||
               p.StartsWith("/hosting/inbox", StringComparison.Ordinal) ||
               p.StartsWith("/hosting/messages", StringComparison.Ordinal) ||
               p.StartsWith("/messages", StringComparison.Ordinal) ||
               p.StartsWith("/inbox", StringComparison.Ordinal) ||
               p.StartsWith("/account-settings", StringComparison.Ordinal);
    }

    public sealed record UrlParts(
        string? Scheme,
        string? Host,
        int Port,
        string? Path,
        string? State);

    public static bool IsAcceptedOAuthCallback(UrlParts callback, string? expectedState, UrlParts? redirect)
    {
        if (!string.IsNullOrEmpty(expectedState) && callback.State != expectedState)
        {
            return false;
        }

        if (redirect is null)
        {
            return string.Equals(callback.Scheme, "https", StringComparison.OrdinalIgnoreCase);
        }

        return string.Equals(callback.Scheme, redirect.Scheme, StringComparison.OrdinalIgnoreCase) &&
               string.Equals(callback.Host, redirect.Host, StringComparison.OrdinalIgnoreCase) &&
               callback.Port == redirect.Port &&
               NormalizePath(callback.Path) == NormalizePath(redirect.Path);
    }

    private static string NormalizePath(string? path) => (path ?? string.Empty).TrimEnd('/');
}
