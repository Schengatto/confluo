mod secret_store;
mod state;
mod ui;

use std::cell::RefCell;

use confluo_core::{ThemeMode, UserSettings};
use gtk4::gdk;
use gtk4::glib;
use gtk4::prelude::*;
use libadwaita as adw;
use tokio::sync::mpsc;

use crate::state::{AppContext, UiEvent};
use crate::ui::window::MainWindow;

const APP_ID: &str = "it.farnararo.confluo";
const THEME_DARK_CSS: &str = include_str!("theme.css");
const THEME_LIGHT_CSS: &str = include_str!("theme_light.css");

thread_local! {
    static THEME_CSS_PROVIDER: RefCell<Option<gtk4::CssProvider>> = const { RefCell::new(None) };
}

fn reload_css_for_current_scheme() {
    let is_dark = adw::StyleManager::default().is_dark();
    let base_css = if is_dark {
        THEME_DARK_CSS
    } else {
        THEME_LIGHT_CSS
    };
    let full_css = format!("{base_css}\n{}", ui::generate_network_css());

    THEME_CSS_PROVIDER.with(|cell| {
        let mut guard = cell.borrow_mut();
        if let Some(ref provider) = *guard {
            provider.load_from_string(&full_css);
            return;
        }
        let provider = gtk4::CssProvider::new();
        provider.load_from_string(&full_css);
        if let Some(display) = gdk::Display::default() {
            gtk4::style_context_add_provider_for_display(
                &display,
                &provider,
                gtk4::STYLE_PROVIDER_PRIORITY_APPLICATION,
            );
        }
        *guard = Some(provider);
    });
}

pub fn apply_theme(mode: ThemeMode) {
    let style_manager = adw::StyleManager::default();
    let scheme = match mode {
        ThemeMode::System => adw::ColorScheme::Default,
        ThemeMode::Light => adw::ColorScheme::ForceLight,
        ThemeMode::Dark => adw::ColorScheme::ForceDark,
    };
    style_manager.set_color_scheme(scheme);
    reload_css_for_current_scheme();
}

fn main() -> glib::ExitCode {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| tracing_subscriber::EnvFilter::new("info")),
        )
        .init();

    let app = adw::Application::builder().application_id(APP_ID).build();

    app.connect_startup(|_| {
        let initial_settings = UserSettings::load();
        let style_manager = adw::StyleManager::default();
        style_manager.connect_dark_notify(|_| {
            reload_css_for_current_scheme();
        });
        apply_theme(initial_settings.theme_mode);
    });

    app.connect_activate(|app| {
        if let Some(existing) = app.active_window() {
            existing.present();
            return;
        }

        let (tx, mut rx) = mpsc::unbounded_channel::<UiEvent>();
        let ctx = AppContext::new(tx);
        let main_window = MainWindow::build(app, ctx);

        let app_clone = app.clone();
        let mw_clone = main_window.clone();
        glib::spawn_future_local(async move {
            while let Some(event) = rx.recv().await {
                mw_clone.handle_event(event, &app_clone);
            }
        });

        main_window.window.present();
    });

    app.run()
}
