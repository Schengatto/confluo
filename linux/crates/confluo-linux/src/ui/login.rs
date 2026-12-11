use confluo_core::MatrixSession;
use gtk4::prelude::*;
use libadwaita as adw;
use libadwaita::prelude::*;

use crate::secret_store::SecretStore;
use crate::state::{AppContext, UiEvent};
use crate::ui::build_logo_image;

pub struct LoginView {
    pub root: gtk4::Box,
    password_row: adw::PasswordEntryRow,
    spinner: gtk4::Spinner,
    submit_btn: gtk4::Button,
    error_label: gtk4::Label,
}

impl LoginView {
    pub fn new(ctx: AppContext) -> Self {
        let root = gtk4::Box::new(gtk4::Orientation::Vertical, 0);
        root.set_vexpand(true);
        root.set_hexpand(true);
        root.set_valign(gtk4::Align::Center);
        root.set_halign(gtk4::Align::Center);

        let clamp = adw::Clamp::new();
        clamp.set_maximum_size(440);
        clamp.set_tightening_threshold(360);

        let card = gtk4::Box::new(gtk4::Orientation::Vertical, 18);
        card.add_css_class("confluo-login-card");
        card.set_width_request(390);

        // Brand header
        let header = gtk4::Box::new(gtk4::Orientation::Vertical, 8);
        header.set_halign(gtk4::Align::Center);

        let logo = build_logo_image(72);
        let title = gtk4::Label::new(Some("Confluo"));
        title.add_css_class("title-1");
        let subtitle = gtk4::Label::new(Some("Tutte le tue chat e i bridge Mautrix in un solo posto"));
        subtitle.add_css_class("confluo-muted");
        subtitle.set_wrap(true);
        subtitle.set_justify(gtk4::Justification::Center);

        header.append(&logo);
        header.append(&title);
        header.append(&subtitle);
        card.append(&header);

        // Error banner (hidden by default)
        let error_label = gtk4::Label::new(None);
        error_label.add_css_class("confluo-error-banner");
        error_label.set_wrap(true);
        error_label.set_visible(false);
        card.append(&error_label);

        // Form fields
        let group = adw::PreferencesGroup::new();
        let homeserver_row = adw::EntryRow::builder()
            .title("Homeserver Matrix")
            .text("https://matrix.org")
            .build();
        let username_row = adw::EntryRow::builder()
            .title("Utente o Matrix ID")
            .build();
        let password_row = adw::PasswordEntryRow::builder()
            .title("Password")
            .build();

        group.add(&homeserver_row);
        group.add(&username_row);
        group.add(&password_row);
        card.append(&group);

        // Submit row
        let submit_box = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
        submit_box.set_halign(gtk4::Align::Center);

        let spinner = gtk4::Spinner::new();
        spinner.set_visible(false);
        let submit_label = gtk4::Label::new(Some("Accedi"));
        submit_box.append(&spinner);
        submit_box.append(&submit_label);

        let submit_btn = gtk4::Button::new();
        submit_btn.set_child(Some(&submit_box));
        submit_btn.add_css_class("confluo-primary-btn");
        submit_btn.set_hexpand(true);
        card.append(&submit_btn);

        let footer = gtk4::Label::new(Some(
            "Le credenziali sono salvate in modo sicuro nel portachiavi di sistema (Secret Service).",
        ));
        footer.add_css_class("confluo-caption");
        footer.set_wrap(true);
        footer.set_justify(gtk4::Justification::Center);
        card.append(&footer);

        clamp.set_child(Some(&card));
        root.append(&clamp);

        let trigger_login = {
            let ctx = ctx.clone();
            let homeserver_row = homeserver_row.clone();
            let username_row = username_row.clone();
            let password_row = password_row.clone();
            let spinner = spinner.clone();
            let submit_btn = submit_btn.clone();
            let error_label = error_label.clone();

            move || {
                let hs = homeserver_row.text().to_string();
                let user = username_row.text().to_string();
                let pass = password_row.text().to_string();

                if hs.trim().is_empty() || user.trim().is_empty() || pass.is_empty() {
                    error_label.set_text("Compila homeserver, utente e password.");
                    error_label.set_visible(true);
                    return;
                }

                error_label.set_visible(false);
                spinner.set_visible(true);
                spinner.start();
                submit_btn.set_sensitive(false);

                let ctx_bg = ctx.clone();
                ctx.runtime.spawn(async move {
                    match ctx_bg.matrix.login_password(&hs, &user, &pass).await {
                        Ok(creds) => {
                            if let Err(err) = SecretStore::save_session(&creds).await {
                                ctx_bg.emit(UiEvent::ErrorToast(format!(
                                    "Sessione non salvata nel portachiavi: {err}"
                                )));
                            }
                            ctx_bg.emit(UiEvent::LoginSucceeded(creds));
                        }
                        Err(err) => {
                            ctx_bg.emit(UiEvent::LoginFailed(err.to_string()));
                        }
                    }
                });
            }
        };

        let trigger_click = trigger_login.clone();
        submit_btn.connect_clicked(move |_| trigger_click());

        let trigger_enter = trigger_login;
        password_row.connect_entry_activated(move |_| trigger_enter());

        Self {
            root,
            password_row,
            spinner,
            submit_btn,
            error_label,
        }
    }

    pub fn set_error(&self, message: &str) {
        self.spinner.stop();
        self.spinner.set_visible(false);
        self.submit_btn.set_sensitive(true);
        self.error_label.set_text(message);
        self.error_label.set_visible(true);
    }

    pub fn reset_loading(&self) {
        self.password_row.set_text("");
        self.spinner.stop();
        self.spinner.set_visible(false);
        self.submit_btn.set_sensitive(true);
        self.error_label.set_visible(false);
    }
}
