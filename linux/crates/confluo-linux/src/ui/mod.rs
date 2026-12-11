pub mod bridge_webview;
pub mod bridges;
pub mod login;
pub mod settings;
pub mod window;

use chrono::{DateTime, Local, TimeZone};
use confluo_core::BridgeNetwork;
use gtk4::glib;
use gtk4::prelude::*;

pub const LOGO_BYTES: &[u8] = include_bytes!("../../../../assets/confluo_logo.png");

/// Returns a CSS class slug for a `BridgeNetwork` (e.g., `net-bg-wa`).
pub fn network_bg_class(net: BridgeNetwork) -> String {
    format!("net-bg-{}", net.short_label().to_lowercase())
}

/// Generates dynamic CSS rules for all 29 Confluo network brand colors.
pub fn generate_network_css() -> String {
    let mut css = String::new();
    for &net in BridgeNetwork::ALL {
        let slug = net.short_label().to_lowercase();
        let hex = net.badge_hex();
        css.push_str(&format!(
            ".net-bg-{slug} {{ background-color: {hex}; }}\n\
             .net-dot-{slug} {{ background-color: {hex}; min-width: 8px; min-height: 8px; border-radius: 999px; }}\n"
        ));
    }
    css
}

/// Builds a crisp circular Confluo logo widget from embedded PNG bytes.
pub fn build_logo_image(size: i32) -> gtk4::Image {
    let image = gtk4::Image::new();
    image.set_pixel_size(size);
    let bytes = glib::Bytes::from_static(LOGO_BYTES);
    if let Ok(texture) = gtk4::gdk::Texture::from_bytes(&bytes) {
        image.set_paintable(Some(&texture));
    } else {
        image.set_icon_name(Some("mail-send-symbolic"));
    }
    image
}

/// Extracts up to two uppercase initials from a display name.
pub fn initials(name: &str) -> String {
    let parts: Vec<&str> = name
        .split_whitespace()
        .filter(|p| !p.is_empty())
        .collect();
    match parts.as_slice() {
        [] => "?".to_string(),
        [only] => only.chars().take(2).collect::<String>().to_uppercase(),
        [first, second, ..] => {
            let mut s = String::new();
            if let Some(c) = first.chars().next() {
                s.push(c);
            }
            if let Some(c) = second.chars().next() {
                s.push(c);
            }
            s.to_uppercase()
        }
    }
}

/// Builds a circular avatar with a corner network badge overlay.
pub fn build_avatar_with_network(name: &str, network: BridgeNetwork, small: bool) -> gtk4::Overlay {
    let overlay = gtk4::Overlay::new();
    let avatar = gtk4::Label::new(Some(&initials(name)));
    avatar.add_css_class(if small {
        "confluo-avatar-sm"
    } else {
        "confluo-avatar"
    });
    avatar.set_halign(gtk4::Align::Center);
    avatar.set_valign(gtk4::Align::Center);
    overlay.set_child(Some(&avatar));

    let badge = gtk4::Label::new(Some(network.short_label()));
    badge.add_css_class("confluo-net-corner");
    badge.add_css_class(&network_bg_class(network));
    badge.set_halign(gtk4::Align::End);
    badge.set_valign(gtk4::Align::End);
    overlay.add_overlay(&badge);
    overlay
}

/// Builds a compact pill badge with the network's brand color and display name.
pub fn build_network_pill(network: BridgeNetwork) -> gtk4::Label {
    let label = gtk4::Label::new(Some(network.display_name()));
    label.add_css_class("confluo-net-badge");
    label.add_css_class(&network_bg_class(network));
    label
}

/// Formats a Unix millisecond timestamp as `HH:MM` (today) or `dd/MM` (older).
pub fn format_timestamp_ms(ts_ms: i64) -> String {
    if ts_ms <= 0 {
        return String::new();
    }
    let Some(dt) = Local.timestamp_millis_opt(ts_ms).single() else {
        return String::new();
    };
    let now: DateTime<Local> = Local::now();
    if dt.date_naive() == now.date_naive() {
        dt.format("%H:%M").to_string()
    } else {
        dt.format("%d/%m").to_string()
    }
}
