use confluo_core::{
    locate_local_setup_script, run_backend_setup, run_reset_password, validate_admin_password,
    AccessMode, BackendSetupRequest, MatrixSession, SetupEvent, SetupTarget,
};
use gtk4::prelude::*;
use libadwaita as adw;
use libadwaita::prelude::*;
use std::path::PathBuf;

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
        let subtitle = gtk4::Label::new(Some("Tutte le tue chat e sorgenti in un solo posto"));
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

        let setup_btn = gtk4::Button::with_label("Configura nuovo server Confluo…");
        setup_btn.set_hexpand(true);
        card.append(&setup_btn);

        let reset_btn = gtk4::Button::with_label("Password dimenticata? Reimposta sul server…");
        reset_btn.add_css_class("flat");
        reset_btn.set_hexpand(true);
        card.append(&reset_btn);

        {
            let ctx_wiz = ctx.clone();
            let hs_ref = homeserver_row.clone();
            let user_ref = username_row.clone();
            let pass_ref = password_row.clone();
            setup_btn.connect_clicked(move |btn| {
                present_setup_wizard(btn, ctx_wiz.clone(), hs_ref.clone(), user_ref.clone(), pass_ref.clone());
            });
        }

        {
            let ctx_rst = ctx.clone();
            let hs_ref = homeserver_row.clone();
            let user_ref = username_row.clone();
            let pass_ref = password_row.clone();
            reset_btn.connect_clicked(move |btn| {
                present_reset_password_dialog(btn, ctx_rst.clone(), hs_ref.clone(), user_ref.clone(), pass_ref.clone());
            });
        }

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

fn present_setup_wizard(
    parent_widget: &impl IsA<gtk4::Widget>,
    ctx: AppContext,
    homeserver_row: adw::EntryRow,
    username_row: adw::EntryRow,
    password_row: adw::PasswordEntryRow,
) {
    let dialog = adw::Dialog::builder()
        .title("Configura server Confluo")
        .content_width(480)
        .build();

    let toolbar = adw::ToolbarView::new();
    let header = adw::HeaderBar::new();
    toolbar.add_top_bar(&header);

    let scrolled = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Never)
        .propagate_natural_height(true)
        .max_content_height(560)
        .build();

    let content = gtk4::Box::new(gtk4::Orientation::Vertical, 14);
    content.set_margin_top(16);
    content.set_margin_bottom(20);
    content.set_margin_start(18);
    content.set_margin_end(18);

    let intro = gtk4::Label::new(Some(
        "Avvia il server base Confluo (Synapse + PostgreSQL) su questo PC o su un server remoto via SSH. I singoli bridge vengono scaricati automaticamente quando li colleghi dalla schermata Sorgenti.",
    ));
    intro.set_wrap(true);
    intro.set_xalign(0.0);
    intro.add_css_class("confluo-muted");
    content.append(&intro);

    let target_group = adw::PreferencesGroup::builder()
        .title("Dove installare il backend")
        .build();
    let target_model = gtk4::StringList::new(&["Questo PC (Docker locale)", "Server remoto (via SSH)"]);
    let target_row = adw::ComboRow::builder()
        .title("Destinazione")
        .model(&target_model)
        .build();
    let ssh_host_row = adw::EntryRow::builder()
        .title("Host SSH (es. user@192.168.1.10)")
        .visible(false)
        .build();
    target_group.add(&target_row);
    target_group.add(&ssh_host_row);
    content.append(&target_group);

    let access_group = adw::PreferencesGroup::builder()
        .title("Accesso remoto per il telefono")
        .build();
    let access_model = gtk4::StringList::new(&[
        "Confluo Relay (30 gg gratis, poi €2,99/mese o €29/anno)",
        "Tailscale (gratis, richiede app Tailscale)",
        "Dominio proprio (HTTPS/Caddy)",
    ]);
    let access_row = adw::ComboRow::builder()
        .title("Modalità")
        .model(&access_model)
        .build();
    let domain_row = adw::EntryRow::builder()
        .title("Dominio / Hostname")
        .visible(false)
        .build();
    let user_entry = adw::EntryRow::builder()
        .title("Username admin")
        .text("lorenzo")
        .build();
    let admin_pass_entry = adw::PasswordEntryRow::builder()
        .title("Password admin (min. 8 caratteri)")
        .build();
    let admin_confirm_entry = adw::PasswordEntryRow::builder()
        .title("Conferma password admin")
        .build();
    access_group.add(&access_row);
    access_group.add(&domain_row);
    access_group.add(&user_entry);
    access_group.add(&admin_pass_entry);
    access_group.add(&admin_confirm_entry);
    content.append(&access_group);

    {
        let ssh_ref = ssh_host_row.clone();
        target_row.connect_selected_notify(move |combo| {
            ssh_ref.set_visible(combo.selected() == 1);
        });
    }

    {
        let domain_ref = domain_row.clone();
        access_row.connect_selected_notify(move |combo| match combo.selected() {
            0 => domain_ref.set_visible(false),
            1 => {
                domain_ref.set_title("Hostname Tailscale");
                domain_ref.set_visible(true);
            }
            _ => {
                domain_ref.set_title("Dominio HTTPS");
                domain_ref.set_visible(true);
            }
        });
    }

    let progress = gtk4::ProgressBar::new();
    progress.set_visible(false);
    content.append(&progress);

    let status_label = gtk4::Label::new(None);
    status_label.set_wrap(true);
    status_label.set_xalign(0.0);
    status_label.add_css_class("confluo-caption");
    content.append(&status_label);

    let start_btn = gtk4::Button::with_label("Avvia installazione");
    start_btn.add_css_class("confluo-primary-btn");
    content.append(&start_btn);

    {
        let dialog_ref = dialog.clone();
        let progress_ref = progress.clone();
        let status_ref = status_label.clone();
        let start_ref = start_btn.clone();
        start_btn.connect_clicked(move |_| {
            let access_mode = match access_row.selected() {
                0 => AccessMode::Relay,
                1 => AccessMode::Tailscale,
                _ => AccessMode::Domain,
            };
            let is_ssh_target = target_row.selected() == 1;
            let ssh_dest_for_save = if is_ssh_target {
                ssh_host_row.text().trim().to_string()
            } else {
                String::new()
            };
            let target = if !is_ssh_target {
                let Some(script_path) = locate_local_setup_script() else {
                    status_ref.set_text("Script backend/confluo_setup.py non trovato in locale.");
                    return;
                };
                SetupTarget::LocalDocker { script_path }
            } else {
                let dest = ssh_dest_for_save.clone();
                if dest.is_empty() {
                    status_ref.set_text("Inserisci l'host SSH (es. user@server).");
                    return;
                }
                SetupTarget::SshRemote {
                    destination: dest,
                    remote_script: "~/confluo/backend/confluo_setup.py".into(),
                }
            };

            let admin_user = user_entry.text().trim().to_string();
            if admin_user.is_empty() {
                status_ref.set_text("Inserisci uno username admin.");
                return;
            }
            let admin_password = admin_pass_entry.text().to_string();
            let admin_confirm = admin_confirm_entry.text().to_string();
            if let Err(msg) = validate_admin_password(&admin_password, &admin_confirm) {
                status_ref.set_text(msg);
                return;
            }

            let req = BackendSetupRequest {
                target,
                access_mode,
                domain: domain_row.text().to_string(),
                admin_user,
                admin_password,
                profiles: Vec::new(),
                relay_url: "https://relay.getconfluo.it".into(),
            };

            start_ref.set_sensitive(false);
            progress_ref.set_visible(true);
            progress_ref.set_fraction(0.05);
            status_ref.set_text("Avvio provisioning backend…");

            let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Result<SetupEvent, String>>();
            ctx.runtime.spawn(async move {
                let tx_ev = tx.clone();
                let res = run_backend_setup(&req, move |ev| {
                    let _ = tx_ev.send(Ok(ev));
                })
                .await;
                if let Err(err) = res {
                    let _ = tx.send(Err(err));
                }
            });

            let progress_ui = progress_ref.clone();
            let status_ui = status_ref.clone();
            let start_ui = start_ref.clone();
            let hs_ui = homeserver_row.clone();
            let user_ui = username_row.clone();
            let pass_ui = password_row.clone();
            let dlg_ui = dialog_ref.clone();
            let ctx_save = ctx.clone();

            gtk4::glib::spawn_future_local(async move {
                let mut completed = false;
                while let Some(item) = rx.recv().await {
                    match item {
                        Ok(SetupEvent::Step { step, total, message, .. }) => {
                            let frac = (step as f64 / total.max(1) as f64).clamp(0.0, 1.0);
                            progress_ui.set_fraction(frac);
                            status_ui.set_text(&format!("[{step}/{total}] {message}"));
                        }
                        Ok(SetupEvent::Log { message }) => {
                            status_ui.set_text(&message);
                        }
                        Ok(SetupEvent::Ready { homeserver, username, admin_password, .. }) => {
                            completed = true;
                            progress_ui.set_fraction(1.0);
                            hs_ui.set_text(&homeserver);
                            user_ui.set_text(&username);
                            if !admin_password.is_empty() {
                                pass_ui.set_text(&admin_password);
                            }
                            if let Ok(mut data) = ctx_save.data.lock() {
                                data.settings.backend_is_ssh = is_ssh_target;
                                data.settings.backend_ssh_host = ssh_dest_for_save.clone();
                                let _ = data.settings.save();
                            }
                            status_ui.set_text("Server pronto! Campi di accesso compilati.");
                            dlg_ui.close();
                            break;
                        }
                        Ok(SetupEvent::Error { message }) | Err(message) => {
                            completed = true;
                            status_ui.set_text(&format!("Errore: {message}"));
                            start_ui.set_sensitive(true);
                            break;
                        }
                    }
                }
                if !completed {
                    start_ui.set_sensitive(true);
                }
            });
        });
    }

    let _ = PathBuf::new();
    scrolled.set_child(Some(&content));
    toolbar.set_content(Some(&scrolled));
    dialog.set_child(Some(&toolbar));
    dialog.present(Some(parent_widget));
}

fn present_reset_password_dialog(
    parent_widget: &gtk4::Button,
    ctx: AppContext,
    homeserver_row: adw::EntryRow,
    username_row: adw::EntryRow,
    password_row: adw::PasswordEntryRow,
) {
    let dialog = adw::Dialog::builder()
        .title("Reimposta password sul server")
        .content_width(480)
        .build();

    let toolbar = adw::ToolbarView::new();
    let header = adw::HeaderBar::new();
    toolbar.add_top_bar(&header);

    let scrolled = gtk4::ScrolledWindow::builder()
        .hscrollbar_policy(gtk4::PolicyType::Never)
        .propagate_natural_height(true)
        .max_content_height(520)
        .build();

    let content = gtk4::Box::new(gtk4::Orientation::Vertical, 14);
    content.set_margin_top(16);
    content.set_margin_bottom(20);
    content.set_margin_start(18);
    content.set_margin_end(18);

    let intro = gtk4::Label::new(Some(
        "Reimposta la password del tuo account Matrix direttamente sul server Confluo (Docker locale o via SSH).",
    ));
    intro.set_wrap(true);
    intro.set_xalign(0.0);
    intro.add_css_class("confluo-muted");
    content.append(&intro);

    let (saved_is_ssh, saved_ssh_host) = ctx
        .data
        .lock()
        .map(|d| (d.settings.backend_is_ssh, d.settings.backend_ssh_host.clone()))
        .unwrap_or((false, String::new()));

    let target_group = adw::PreferencesGroup::builder()
        .title("Server Confluo")
        .build();
    let target_model = gtk4::StringList::new(&["Questo PC (Docker locale)", "Server remoto (via SSH)"]);
    let target_row = adw::ComboRow::builder()
        .title("Destinazione")
        .model(&target_model)
        .selected(if saved_is_ssh { 1 } else { 0 })
        .build();
    let ssh_host_row = adw::EntryRow::builder()
        .title("Host SSH (es. user@192.168.1.10)")
        .text(&saved_ssh_host)
        .visible(saved_is_ssh)
        .build();
    target_group.add(&target_row);
    target_group.add(&ssh_host_row);
    content.append(&target_group);

    let creds_group = adw::PreferencesGroup::builder()
        .title("Nuove credenziali")
        .build();
    let prefilled_user = username_row.text().trim().to_string();
    let user_entry = adw::EntryRow::builder()
        .title("Username o Matrix ID")
        .text(if prefilled_user.is_empty() { "lorenzo" } else { &prefilled_user })
        .build();
    let new_pass_entry = adw::PasswordEntryRow::builder()
        .title("Nuova password (min. 8 caratteri)")
        .build();
    let confirm_pass_entry = adw::PasswordEntryRow::builder()
        .title("Conferma nuova password")
        .build();
    creds_group.add(&user_entry);
    creds_group.add(&new_pass_entry);
    creds_group.add(&confirm_pass_entry);
    content.append(&creds_group);

    {
        let ssh_ref = ssh_host_row.clone();
        target_row.connect_selected_notify(move |combo| {
            ssh_ref.set_visible(combo.selected() == 1);
        });
    }

    let progress = gtk4::ProgressBar::new();
    progress.set_visible(false);
    content.append(&progress);

    let status_label = gtk4::Label::new(None);
    status_label.set_wrap(true);
    status_label.set_xalign(0.0);
    status_label.add_css_class("confluo-caption");
    content.append(&status_label);

    let submit_btn = gtk4::Button::with_label("Reimposta password");
    submit_btn.add_css_class("confluo-primary-btn");
    content.append(&submit_btn);

    {
        let dialog_ref = dialog.clone();
        let progress_ref = progress.clone();
        let status_ref = status_label.clone();
        let submit_ref = submit_btn.clone();
        submit_btn.connect_clicked(move |_| {
            let username = user_entry.text().trim().to_string();
            if username.is_empty() {
                status_ref.set_text("Inserisci lo username dell'account.");
                return;
            }
            let new_pass = new_pass_entry.text().to_string();
            let confirm_pass = confirm_pass_entry.text().to_string();
            if let Err(msg) = validate_admin_password(&new_pass, &confirm_pass) {
                status_ref.set_text(msg);
                return;
            }

            let is_ssh_target = target_row.selected() == 1;
            let ssh_dest = ssh_host_row.text().trim().to_string();
            let target = if !is_ssh_target {
                let Some(script_path) = locate_local_setup_script() else {
                    status_ref.set_text("Script backend/confluo_setup.py non trovato in locale.");
                    return;
                };
                SetupTarget::LocalDocker { script_path }
            } else {
                if ssh_dest.is_empty() {
                    status_ref.set_text("Inserisci l'host SSH (es. user@server).");
                    return;
                }
                SetupTarget::SshRemote {
                    destination: ssh_dest.clone(),
                    remote_script: "~/confluo/backend/confluo_setup.py".into(),
                }
            };

            submit_ref.set_sensitive(false);
            progress_ref.set_visible(true);
            progress_ref.set_fraction(0.2);
            status_ref.set_text("Aggiornamento password sul server…");

            let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Result<SetupEvent, String>>();
            let new_pass_for_ui = new_pass.clone();
            ctx.runtime.spawn(async move {
                let tx_ev = tx.clone();
                let res = run_reset_password(&target, &username, &new_pass, move |ev| {
                    let _ = tx_ev.send(Ok(ev));
                })
                .await;
                if let Err(err) = res {
                    let _ = tx.send(Err(err));
                }
            });

            let progress_ui = progress_ref.clone();
            let status_ui = status_ref.clone();
            let submit_ui = submit_ref.clone();
            let hs_ui = homeserver_row.clone();
            let user_ui = username_row.clone();
            let pass_ui = password_row.clone();
            let dlg_ui = dialog_ref.clone();

            gtk4::glib::spawn_future_local(async move {
                let mut completed = false;
                while let Some(item) = rx.recv().await {
                    match item {
                        Ok(SetupEvent::Step { step, total, message, .. }) => {
                            let frac = (step as f64 / total.max(1) as f64).clamp(0.0, 1.0);
                            progress_ui.set_fraction(frac);
                            status_ui.set_text(&format!("[{step}/{total}] {message}"));
                        }
                        Ok(SetupEvent::Log { message }) => {
                            status_ui.set_text(&message);
                        }
                        Ok(SetupEvent::Ready { homeserver, username, .. }) => {
                            completed = true;
                            progress_ui.set_fraction(1.0);
                            if !homeserver.is_empty() {
                                hs_ui.set_text(&homeserver);
                            }
                            if !username.is_empty() {
                                user_ui.set_text(&username);
                            }
                            pass_ui.set_text(&new_pass_for_ui);
                            dlg_ui.close();
                            break;
                        }
                        Ok(SetupEvent::Error { message }) | Err(message) => {
                            completed = true;
                            status_ui.set_text(&format!("Errore: {message}"));
                            submit_ui.set_sensitive(true);
                            break;
                        }
                    }
                }
                if !completed {
                    submit_ui.set_sensitive(true);
                }
            });
        });
    }

    scrolled.set_child(Some(&content));
    toolbar.set_content(Some(&scrolled));
    dialog.set_child(Some(&toolbar));
    dialog.present(Some(parent_widget));
}
