using System.Text.Json;
using Confluo.Core.Models;
using Confluo.Core.Security;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.Web.WebView2.Core;

namespace Confluo.Windows.Views;

/// <summary>
/// Embedded WebView2 dialog for marketplace/custom bridge login flows.
/// Strictly enforces WebViewHostPolicy on every navigation request.
/// </summary>
public sealed partial class BridgeWebViewDialog : ContentDialog
{
    private readonly BridgeNetwork _network;
    private readonly string _startUrl;
    private bool _captured;

    public string? CapturedPayload { get; private set; }

    public BridgeWebViewDialog(BridgeNetwork network, string startUrl)
    {
        _network = network;
        _startUrl = startUrl;
        InitializeComponent();

        Title = $"Accesso {network.GetInfo().DisplayName}";
        CurrentHostText.Text = startUrl;
        Loaded += BridgeWebViewDialog_Loaded;
        Unloaded += BridgeWebViewDialog_Unloaded;
    }

    private void BridgeWebViewDialog_Unloaded(object sender, RoutedEventArgs e)
    {
        try
        {
            BridgeWebView.CoreWebView2?.CookieManager?.DeleteAllCookies();
        }
        catch
        {
            // Ignore cleanup errors during teardown.
        }
    }

    private async void BridgeWebViewDialog_Loaded(object sender, RoutedEventArgs e)
    {
        try
        {
            await BridgeWebView.EnsureCoreWebView2Async();
            var core = BridgeWebView.CoreWebView2;
            core.NavigationStarting += Core_NavigationStarting;
            core.NavigationCompleted += Core_NavigationCompleted;
            core.NewWindowRequested += Core_NewWindowRequested;

            if (Uri.TryCreate(_startUrl, UriKind.Absolute, out var initialUri) &&
                string.Equals(initialUri.Scheme, "https", StringComparison.OrdinalIgnoreCase) &&
                WebViewHostPolicy.IsAllowedNavigationHost(_network, initialUri.Host))
            {
                BridgeWebView.Source = initialUri;
            }
            else
            {
                PolicyInfoBar.Message = $"URL iniziale non consentito dalla policy di sicurezza: {_startUrl}";
                PolicyInfoBar.IsOpen = true;
                LoadingRing.IsActive = false;
            }
        }
        catch (Exception ex)
        {
            PolicyInfoBar.Severity = InfoBarSeverity.Error;
            PolicyInfoBar.Title = "WebView2 non disponibile";
            PolicyInfoBar.Message = ex.Message;
            PolicyInfoBar.IsOpen = true;
            LoadingRing.IsActive = false;
        }
    }

    private void Core_NewWindowRequested(CoreWebView2 sender, CoreWebView2NewWindowRequestedEventArgs args)
    {
        args.Handled = true;
        if (Uri.TryCreate(args.Uri, UriKind.Absolute, out var uri) &&
            string.Equals(uri.Scheme, "https", StringComparison.OrdinalIgnoreCase) &&
            WebViewHostPolicy.IsAllowedNavigationHost(_network, uri.Host))
        {
            sender.Navigate(uri.AbsoluteUri);
        }
        else
        {
            PolicyInfoBar.Message = $"Popup bloccato verso host non autorizzato: {args.Uri}";
            PolicyInfoBar.IsOpen = true;
        }
    }

    private void Core_NavigationStarting(CoreWebView2 sender, CoreWebView2NavigationStartingEventArgs args)
    {
        if (string.Equals(args.Uri, "about:blank", StringComparison.OrdinalIgnoreCase))
        {
            return;
        }

        if (!Uri.TryCreate(args.Uri, UriKind.Absolute, out var uri))
        {
            args.Cancel = true;
            return;
        }

        if (!string.Equals(uri.Scheme, "https", StringComparison.OrdinalIgnoreCase))
        {
            args.Cancel = true;
            PolicyInfoBar.Message = $"Schema non consentito: {uri.Scheme}";
            PolicyInfoBar.IsOpen = true;
            return;
        }

        if (!WebViewHostPolicy.IsAllowedNavigationHost(_network, uri.Host))
        {
            args.Cancel = true;
            PolicyInfoBar.Message = $"Host non autorizzato per {_network.GetInfo().DisplayName}: {uri.Host}";
            PolicyInfoBar.IsOpen = true;
            return;
        }

        PolicyInfoBar.IsOpen = false;
        CurrentHostText.Text = $"{uri.Host}{uri.AbsolutePath}";
        LoadingRing.IsActive = true;
    }

    private async void Core_NavigationCompleted(CoreWebView2 sender, CoreWebView2NavigationCompletedEventArgs args)
    {
        LoadingRing.IsActive = false;
        if (_captured || !args.IsSuccess)
        {
            return;
        }

        try
        {
            var currentUri = sender.Source ?? string.Empty;
            var cookies = await sender.CookieManager.GetCookiesAsync(currentUri);
            var map = new Dictionary<string, string>(StringComparer.Ordinal);
            foreach (var c in cookies)
            {
                if (!string.IsNullOrEmpty(c.Name) && !string.IsNullOrEmpty(c.Value))
                {
                    map[c.Name] = c.Value;
                }
            }

            var payload = BuildCapturedPayload(_network, currentUri, map);
            if (!string.IsNullOrEmpty(payload))
            {
                _captured = true;
                CapturedPayload = payload;
                Hide();
            }
        }
        catch
        {
            // Ignore transient WebView2 cookie inspection errors.
        }
    }

    private static string? BuildCapturedPayload(
        BridgeNetwork network,
        string uri,
        Dictionary<string, string> cookies)
    {
        var lower = uri.ToLowerInvariant();
        switch (network)
        {
            case BridgeNetwork.LinkedIn:
                if (lower.Contains("/login") || lower.Contains("/checkpoint")) return null;
                if (!cookies.TryGetValue("li_at", out var liAt) || !cookies.TryGetValue("JSESSIONID", out var jsession)) return null;
                return JsonSerializer.Serialize(new Dictionary<string, string> { ["li_at"] = liAt, ["JSESSIONID"] = jsession });

            case BridgeNetwork.Messenger:
                if (lower.Contains("/login") || lower.Contains("/checkpoint")) return null;
                if (!cookies.ContainsKey("c_user") || !cookies.ContainsKey("xs")) return null;
                return JsonSerializer.Serialize(cookies);

            case BridgeNetwork.Vinted:
                if (lower.Contains("/login") || lower.Contains("/member/signup")) return null;
                if (!cookies.ContainsKey("access_token_web") && !cookies.ContainsKey("_vinted_fr_session")) return null;
                return "login " + JsonSerializer.Serialize(cookies);

            case BridgeNetwork.Airbnb:
                if (lower.Contains("/login")) return null;
                if (!cookies.ContainsKey("_aat")) return null;
                return "login " + JsonSerializer.Serialize(cookies);

            default:
                return null;
        }
    }
}
