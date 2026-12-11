use std::cell::Cell;
use std::rc::Rc;

use confluo_core::{BridgeNetwork, WebViewHostPolicy};
use gtk4::prelude::*;
use libadwaita as adw;
use libadwaita::prelude::*;
use webkit6::prelude::*;

/// Opens an ephemeral, policy-enforced WebKitGTK 6.0 login dialog for web-based sources.
///
/// Security guarantees:
/// - Uses `webkit6::NetworkSession::new_ephemeral()` (no cookies/cache persisted to disk).
/// - Enforces `WebViewHostPolicy::is_allowed_navigation_url` on `decide-policy` for main frames
///   (HTTPS-only, strict DNS label-boundary allowlist).
/// - Blocks all popup windows via the `create` signal.
/// - Optionally captures authentication cookies automatically on login completion and closes.
pub fn open_bridge_login_webview(
    parent: &impl IsA<gtk4::Window>,
    network: BridgeNetwork,
    custom_start_url: Option<&str>,
    on_captured_payload: Option<Rc<dyn Fn(String)>>,
) {
    let start_url = match custom_start_url.or_else(|| network.marketplace_login_url()) {
        Some(url) => url.to_string(),
        None => return,
    };

    let win = adw::Window::builder()
        .transient_for(parent)
        .modal(true)
        .default_width(540)
        .default_height(740)
        .title(format!("Accedi a {} — Confluo", network.display_name()))
        .build();

    let toolbar = adw::ToolbarView::new();
    let header = adw::HeaderBar::new();

    let title_widget = adw::WindowTitle::new(
        &format!("Accedi a {}", network.display_name()),
        "Accesso protetto",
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

    let banner_popup = blocked_banner.clone();
    webview.connect_create(move |_wv, _action| {
        banner_popup.set_title("Popup bloccato per sicurezza");
        banner_popup.set_revealed(true);
        None
    });

    let title_uri = title_widget.clone();
    webview.connect_uri_notify(move |wv| {
        if let Some(uri) = wv.uri() {
            if let Some(host) = extract_host(uri.as_str()) {
                title_uri.set_subtitle(host);
            }
        }
    });

    let banner_nav = blocked_banner.clone();
    webview.connect_decide_policy(move |wv, decision, decision_type| {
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
            let nav_action = decision
                .downcast_ref::<webkit6::NavigationPolicyDecision>()
                .and_then(|d| d.navigation_action());
            let uri_opt = nav_action
                .as_ref()
                .and_then(|a| a.request())
                .and_then(|r| r.uri());

            let Some(uri) = uri_opt else {
                decision.ignore();
                banner_nav.set_title("Navigazione bloccata");
                banner_nav.set_revealed(true);
                return true;
            };

            let uri_str = uri.as_str();
            if uri_str.eq_ignore_ascii_case("about:blank") {
                return false;
            }
            let is_background_subframe = wv.uri().is_some()
                && nav_action.as_ref().is_some_and(|a| {
                    !a.is_user_gesture()
                        && !a.is_redirect()
                        && a.navigation_type() == webkit6::NavigationType::Other
                });
            if !WebViewHostPolicy::is_allowed_navigation_url(network, uri_str, None) {
                decision.ignore();
                if !is_background_subframe {
                    let host_label = extract_host(uri_str).unwrap_or(uri_str);
                    banner_nav.set_title(&format!(
                        "Indirizzo non autorizzato bloccato: {}",
                        host_label
                    ));
                    banner_nav.set_revealed(true);
                }
                return true;
            }
            if !is_background_subframe {
                banner_nav.set_revealed(false);
            }
        }
        false
    });

    if let Some(callback) = on_captured_payload {
        let captured = Rc::new(Cell::new(false));
        let session_ref = session.clone();
        let win_ref = win.clone();
        webview.connect_load_changed(move |wv, event| {
            if event != webkit6::LoadEvent::Finished || captured.get() {
                return;
            }
            let Some(uri) = wv.uri() else { return };
            let uri_str = uri.as_str().to_string();
            let Some(cookie_mgr) = session_ref.cookie_manager() else {
                return;
            };
            let captured_inner = captured.clone();
            let callback_inner = callback.clone();
            let win_inner = win_ref.clone();
            let uri_for_cb = uri_str.clone();
            cookie_mgr.cookies(&uri_str, gtk4::gio::Cancellable::NONE, move |res| {
                if captured_inner.get() {
                    return;
                }
                let Ok(cookies) = res else { return };
                let mut map = serde_json::Map::new();
                for mut c in cookies {
                    if let (Some(name), Some(val)) = (c.name(), c.value()) {
                        let name_s = name.to_string();
                        let val_s = val.to_string();
                        if !name_s.is_empty() && !val_s.is_empty() {
                            map.insert(name_s, serde_json::Value::String(val_s));
                        }
                    }
                }
                if let Some(payload) = build_captured_login_payload(network, &uri_for_cb, &map) {
                    captured_inner.set(true);
                    win_inner.close();
                    callback_inner(payload);
                }
            });
        });
    }

    let wv_reload = webview.clone();
    reload_btn.connect_clicked(move |_| {
        wv_reload.reload();
    });

    webview.load_uri(&start_url);
    container.append(&webview);
    toolbar.set_content(Some(&container));
    win.set_content(Some(&toolbar));
    win.present();
}

fn build_captured_login_payload(
    network: BridgeNetwork,
    uri: &str,
    cookies: &serde_json::Map<String, serde_json::Value>,
) -> Option<String> {
    let lower_uri = uri.to_lowercase();
    match network {
        BridgeNetwork::LinkedIn => {
            if lower_uri.contains("/login") || lower_uri.contains("/checkpoint") {
                return None;
            }
            let li_at = cookies.get("li_at")?.as_str()?;
            let jsession = cookies.get("JSESSIONID")?.as_str()?;
            let json = serde_json::json!({
                "li_at": li_at,
                "JSESSIONID": jsession,
            });
            Some(json.to_string())
        }
        BridgeNetwork::Messenger => {
            if lower_uri.contains("/login") || lower_uri.contains("/checkpoint") {
                return None;
            }
            let _ = cookies.get("c_user")?;
            let _ = cookies.get("xs")?;
            let json = serde_json::Value::Object(cookies.clone());
            Some(json.to_string())
        }
        BridgeNetwork::Vinted => {
            if lower_uri.contains("/login") || lower_uri.contains("/member/signup") {
                return None;
            }
            let _ = cookies.get("access_token_web").or_else(|| cookies.get("_vinted_fr_session"))?;
            let json = serde_json::Value::Object(cookies.clone());
            Some(format!("login {}", json))
        }
        BridgeNetwork::Airbnb => {
            if lower_uri.contains("/login") {
                return None;
            }
            let _ = cookies.get("_aat")?;
            let json = serde_json::Value::Object(cookies.clone());
            Some(format!("login {}", json))
        }
        _ => None,
    }
}

fn extract_host(uri: &str) -> Option<&str> {
    uri.split("://")
        .nth(1)
        .and_then(|s| s.split(['/', '?', '#']).next())
        .filter(|h| !h.is_empty())
}
