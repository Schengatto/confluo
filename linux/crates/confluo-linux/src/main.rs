mod secret_store;
mod state;
mod ui;

use gtk4::gdk;
use gtk4::glib;
use gtk4::prelude::*;
use libadwaita as adw;
use tokio::sync::mpsc;

use crate::state::{AppContext, UiEvent};
use crate::ui::window::MainWindow;

const APP_ID: &str = "it.farnararo.confluo";
const THEME_CSS: &str = include_str!("theme.css");

fn load_css() {
    let provider = gtk4::CssProvider::new();
    let full_css = format!("{THEME_CSS}\n{}", ui::generate_network_css());
    provider.load_from_string(&full_css);

    if let Some(display) = gdk::Display::default() {
        gtk4::style_context_add_provider_for_display(
            &display,
            &provider,
            gtk4::STYLE_PROVIDER_PRIORITY_APPLICATION,
        );
    }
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
        adw::StyleManager::default().set_color_scheme(adw::ColorScheme::ForceDark);
        load_css();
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
