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

    private void Core_NavigationCompleted(CoreWebView2 sender, CoreWebView2NavigationCompletedEventArgs args)
    {
        LoadingRing.IsActive = false;
    }
}
