use confluo_core::{BridgeNetwork, WebViewHostPolicy};
use gtk4::prelude::*;
use libadwaita as adw;
use libadwaita::prelude::*;
use webkit6::prelude::*;

/// Opens an ephemeral, policy-enforced WebKitGTK 6.0 login dialog for marketplace bridges.
///
/// Security guarantees:
/// - Uses `webkit6::NetworkSession::new_ephemeral()` (no cookies/cache persisted to disk).
/// - Enforces `WebViewHostPolicy::is_allowed_navigation_url` on `decide-policy` for main frames
///   (HTTPS-only, strict DNS label-boundary allowlist).
/// - Blocks all popup windows via the `create` signal.
pub fn open_bridge_login_webview(parent: &impl IsA<gtk4::Window>, network: BridgeNetwork) {
    let Some(start_url) = network.marketplace_login_url() else {
        return;
    };

    let win = adw::Window::builder()
        .transient_for(parent)
        .modal(true)
        .default_width(520)
        .default_height(740)
        .title(format!("Accesso {} — Confluo", network.display_name()))
        .build();

    let toolbar = adw::ToolbarView::new();
    let header = adw::HeaderBar::new();

    let title_widget = adw::WindowTitle::new(
        &format!("Accedi a {}", network.display_name()),
        "Sessione effimera protetta",
    );
    header.set_title_widget(Some(&title_widget));

    let reload_btn = gtk4::Button::from_icon_name("view-refresh-symbolic");
    reload_btn.set_tooltip_text(Some("Ricarica"));
    header.pack_start(&reload_btn);

    toolbar.add_top_bar(&header);

    let container = gtk4::Box::new(gtk4::Orientation::Vertical, 0);

    let blocked_banner = adw::Banner::new("Navigazione bloccata dalla policy di sicurezza");
    blocked_banner.set_revealed(false);
    container.append(&blocked_banner);

    let session = webkit6::NetworkSession::new_ephemeral();
    let banner_dl = blocked_banner.clone();
    session.connect_download_started(move |_session, download| {
        download.cancel();
        banner_dl.set_title("Download bloccato per sicurezza nella finestra di accesso");
        banner_dl.set_revealed(true);
    });

    let webview = webkit6::WebView::builder()
        .network_session(&session)
        .vexpand(true)
        .hexpand(true)
        .build();

    if let Some(settings) = webkit6::prelude::WebViewExt::settings(&webview) {
        settings.set_enable_javascript_markup(true);
        settings.set_javascript_can_open_windows_automatically(false);
        settings.set_allow_modal_dialogs(false);
        settings.set_enable_developer_extras(false);
        settings.set_allow_file_access_from_file_urls(false);
        settings.set_allow_universal_access_from_file_urls(false);
    }

    // Block all popups (target="_blank", window.open)
    let banner_popup = blocked_banner.clone();
    webview.connect_create(move |_wv, _action| {
        banner_popup.set_title("Popup bloccato per sicurezza");
        banner_popup.set_revealed(true);
        None
    });

    // Enforce strict HTTPS + allowlisted host policy on navigations (fail-closed)
    let banner_nav = blocked_banner.clone();
    let title_nav = title_widget.clone();
    webview.connect_decide_policy(move |_wv, decision, decision_type| {
        if decision_type == webkit6::PolicyDecisionType::NewWindowAction {
            decision.ignore();
            banner_nav.set_title("Apertura nuova finestra bloccata");
            banner_nav.set_revealed(true);
            return true;
        }
        if decision_type == webkit6::PolicyDecisionType::Response {
            if let Some(resp_decision) = decision.downcast_ref::<webkit6::ResponsePolicyDecision>() {
                if !resp_decision.is_mime_type_supported() {
                    decision.ignore();
                    banner_nav.set_title("Download bloccato per sicurezza");
                    banner_nav.set_revealed(true);
                    return true;
                }
            }
            return false;
        }
        if decision_type == webkit6::PolicyDecisionType::NavigationAction {
            let uri_opt = decision
                .downcast_ref::<webkit6::NavigationPolicyDecision>()
                .and_then(|d| d.navigation_action())
                .and_then(|a| a.request())
                .and_then(|r| r.uri());

            let Some(uri) = uri_opt else {
                decision.ignore();
                banner_nav.set_title("Navigazione bloccata (URL non determinabile)");
                banner_nav.set_revealed(true);
                return true;
            };

            let uri_str = uri.as_str();
            if !WebViewHostPolicy::is_allowed_navigation_url(network, uri_str, None) {
                decision.ignore();
                banner_nav.set_title(&format!(
                    "Host o schema non autorizzato bloccato: {uri_str}"
                ));
                banner_nav.set_revealed(true);
                return true;
            }
            banner_nav.set_revealed(false);
            title_nav.set_subtitle(uri_str);
        }
        false
    });

    let wv_reload = webview.clone();
    reload_btn.connect_clicked(move |_| {
        wv_reload.reload();
    });

    webview.load_uri(start_url);
    container.append(&webview);
    toolbar.set_content(Some(&container));
    win.set_content(Some(&toolbar));
    win.present();
}
