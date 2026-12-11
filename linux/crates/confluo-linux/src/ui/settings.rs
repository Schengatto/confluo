use confluo_core::{
    build_pairing_uri, format_recovery_key, validate_recovery_key, MatrixSession, ThemeMode,
    DEFAULT_PAIRING_TTL_SECS,
};
use gtk4::prelude::*;
use libadwaita as adw;
use libadwaita::prelude::*;

use crate::secret_store::SecretStore;
use crate::state::{AppContext, UiEvent};

pub struct SettingsView {
    pub root: gtk4::ScrolledWindow,
    account_row: adw::ActionRow,
    sync_row: adw::ActionRow,
    recovery_status: gtk4::Label,
}

impl SettingsView {
    pub fn new(ctx: AppContext) -> Self {
        let scrolled = gtk4::ScrolledWindow::builder()
            .hscrollbar_policy(gtk4::PolicyType::Automatic)
            .propagate_natural_width(false)
            .vexpand(true)
            .hexpand(true)
            .build();

        let clamp = adw::Clamp::new();
        clamp.set_maximum_size(680);
        clamp.set_tightening_threshold(320);
        clamp.set_margin_top(16);
        clamp.set_margin_bottom(32);
        clamp.set_margin_start(14);
        clamp.set_margin_end(14);

        let container = gtk4::Box::new(gtk4::Orientation::Vertical, 20);

        let title = gtk4::Label::new(Some("Impostazioni"));
        title.add_css_class("title-1");
        title.set_halign(gtk4::Align::Start);
        title.set_wrap(true);
        title.set_xalign(0.0);
        container.append(&title);

        // Account group
        let account_group = adw::PreferencesGroup::builder()
            .title("Account Matrix")
            .build();

        let account_row = adw::ActionRow::builder()
            .title("Utente")
            .subtitle("Non connesso")
            .title_lines(0)
            .subtitle_lines(0)
            .build();
        let sync_row = adw::ActionRow::builder()
            .title("Stato sincronizzazione")
            .subtitle("Disconnesso")
            .title_lines(0)
            .subtitle_lines(0)
            .build();
        account_group.add(&account_row);
        account_group.add(&sync_row);
        container.append(&account_group);

        // Mobile pairing group
        let pairing_group = adw::PreferencesGroup::builder()
            .title("Collega telefono (Mobile Pairing)")
            .description("Genera un QR code o link confluo://pair valido 5 minuti per configurare subito Confluo su Android o iOS.")
            .build();
        let pairing_uri_row = adw::ActionRow::builder()
            .title("QR code e link di pairing")
            .subtitle("Premi 'Genera QR' per scansionare dal telefono o copiare il link")
            .build();
        let pair_btn = gtk4::Button::with_label("Genera QR");
        pair_btn.set_valign(gtk4::Align::Center);
        pair_btn.add_css_class("confluo-primary-btn");
        pairing_uri_row.add_suffix(&pair_btn);
        pairing_group.add(&pairing_uri_row);

        let qr_box = gtk4::Box::new(gtk4::Orientation::Vertical, 8);
        qr_box.set_halign(gtk4::Align::Center);
        qr_box.set_margin_top(12);
        qr_box.set_margin_bottom(8);
        qr_box.set_visible(false);
        let qr_picture = gtk4::Picture::new();
        qr_picture.set_size_request(220, 220);
        qr_picture.set_can_shrink(true);
        qr_box.append(&qr_picture);
        let qr_hint = gtk4::Label::new(Some(
            "Scansiona questo QR da Confluo su Android o iOS (valido 5 minuti)",
        ));
        qr_hint.add_css_class("confluo-caption");
        qr_box.append(&qr_hint);
        pairing_group.add(&qr_box);
        container.append(&pairing_group);

        {
            let ctx_pair = ctx.clone();
            let row_ref = pairing_uri_row.clone();
            let qr_box_ref = qr_box.clone();
            let qr_pic_ref = qr_picture.clone();
            let qr_hint_ref = qr_hint.clone();
            pair_btn.connect_clicked(move |btn| {
                let creds = ctx_pair.data.lock().unwrap().credentials.clone();
                let Some(creds) = creds else {
                    ctx_pair.emit(UiEvent::ErrorToast("Effettua prima l'accesso.".into()));
                    return;
                };
                btn.set_sensitive(false);
                let btn_ref = btn.clone();
                let ctx_bg = ctx_pair.clone();
                let row_done = row_ref.clone();
                let qr_box_done = qr_box_ref.clone();
                let qr_pic_done = qr_pic_ref.clone();
                let qr_hint_done = qr_hint_ref.clone();
                let (tx, mut rx) =
                    tokio::sync::mpsc::unbounded_channel::<Option<(String, u64)>>();
                let creds_bg = creds.clone();
                ctx_bg.runtime.spawn(async move {
                    let res = ctx_bg.matrix.request_login_token(&creds_bg).await.ok();
                    let _ = tx.send(res);
                });
                let ctx_ui = ctx_pair.clone();
                gtk4::glib::MainContext::default().spawn_local(async move {
                    let token_opt = rx.recv().await.flatten();
                    btn_ref.set_sensitive(true);
                    let (token_str, ttl_secs, has_token) = match token_opt {
                        Some((tok, expires_ms)) => {
                            let ttl = (expires_ms / 1000).clamp(60, 600);
                            (Some(tok), ttl, true)
                        }
                        None => (None, DEFAULT_PAIRING_TTL_SECS, false),
                    };
                    match build_pairing_uri(
                        &creds.homeserver,
                        &creds.user_id,
                        token_str.as_deref(),
                        None,
                        None,
                        ttl_secs,
                    ) {
                        Ok(uri) => {
                            if has_token {
                                row_done.set_subtitle(
                                    "Accesso diretto senza password attivo (token monouso)",
                                );
                                qr_hint_done.set_text(&format!(
                                    "Scansiona da Confluo su Android o iOS — accesso senza password (valido {} min)",
                                    (ttl_secs / 60).max(1)
                                ));
                            } else {
                                row_done.set_subtitle(&uri);
                                qr_hint_done.set_text(
                                    "Scansiona da Confluo su Android o iOS (richiederà la password)",
                                );
                            }
                            btn_ref.clipboard().set_text(&uri);
                            if let Some(tex) = render_qr_texture(&uri, 6) {
                                qr_pic_done.set_paintable(Some(&tex));
                                qr_box_done.set_visible(true);
                            }
                            ctx_ui.emit(UiEvent::InfoToast(if has_token {
                                "QR monouso generato (accesso diretto senza password)".into()
                            } else {
                                "QR generato e link copiato (valido 5 minuti)".into()
                            }));
                        }
                        Err(err) => {
                            ctx_ui.emit(UiEvent::ErrorToast(err.to_string()));
                        }
                    }
                });
            });
        }

        // E2EE Recovery Key group
        let e2ee_group = adw::PreferencesGroup::builder()
            .title("Cifratura end-to-end (SSSS)")
            .description("Inserisci la tua Matrix Recovery Key (Es...) per verificarla e salvarla nel portachiavi di sistema.")
            .build();

        let recovery_row = adw::PasswordEntryRow::builder()
            .title("Recovery Key (Es...)")
            .build();
        e2ee_group.add(&recovery_row);

        let recovery_actions = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
        recovery_actions.set_margin_top(8);

        let recovery_status = gtk4::Label::new(Some("Nessuna Recovery Key salvata"));
        recovery_status.add_css_class("confluo-caption");
        recovery_status.set_hexpand(true);
        recovery_status.set_halign(gtk4::Align::Start);
        recovery_status.set_xalign(0.0);
        recovery_status.set_wrap(true);

        let save_key_btn = gtk4::Button::with_label("Verifica e salva");
        save_key_btn.add_css_class("confluo-primary-btn");
        recovery_actions.append(&recovery_status);
        recovery_actions.append(&save_key_btn);
        e2ee_group.add(&recovery_actions);
        container.append(&e2ee_group);

        // Load existing recovery key status asynchronously
        {
            let ctx_bg = ctx.clone();
            let status_ref = recovery_status.clone();
            let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Option<String>>();
            ctx_bg.runtime.spawn(async move {
                let key = SecretStore::load_recovery_key().await;
                let _ = tx.send(key);
            });
            gtk4::glib::spawn_future_local(async move {
                if let Some(Some(existing)) = rx.recv().await {
                    let preview: String = format_recovery_key(&existing).chars().take(14).collect();
                    status_ref.set_text(&format!("Chiave salvata nel portachiavi ({preview}…)"));
                }
            });
        }

        {
            let ctx_save = ctx.clone();
            let row_ref = recovery_row.clone();
            let status_ref = recovery_status.clone();
            save_key_btn.connect_clicked(move |_| {
                let raw = row_ref.text().to_string();
                match validate_recovery_key(&raw) {
                    Ok(cleaned) => {
                        row_ref.set_text("");
                        status_ref.set_text("Salvataggio chiave nel portachiavi in corso…");
                        let ctx_bg = ctx_save.clone();
                        let status_done = status_ref.clone();
                        let (tx, mut rx) = tokio::sync::mpsc::unbounded_channel::<Result<(), String>>();
                        ctx_save.runtime.spawn(async move {
                            let res = SecretStore::save_recovery_key(&cleaned)
                                .await
                                .map_err(|e| e.to_string());
                            let _ = tx.send(res);
                        });
                        gtk4::glib::spawn_future_local(async move {
                            if let Some(res) = rx.recv().await {
                                match res {
                                    Ok(()) => {
                                        status_done.set_text("Chiave valida — salvata nel portachiavi di sistema.");
                                        ctx_bg.emit(UiEvent::InfoToast("Recovery Key salvata in sicurezza".into()));
                                    }
                                    Err(err) => {
                                        status_done.set_text(&format!("Errore salvataggio: {err}"));
                                        ctx_bg.emit(UiEvent::ErrorToast(format!(
                                            "Errore salvataggio chiave: {err}"
                                        )));
                                    }
                                }
                            }
                        });
                    }
                    Err(err) => {
                        status_ref.set_text(&format!("Non valida: {err}"));
                    }
                }
            });
        }

        // Desktop Preferences group
        let prefs_group = adw::PreferencesGroup::builder()
            .title("Desktop Linux")
            .build();

        let initial_settings = ctx.data.lock().unwrap().settings.clone();

        let theme_labels: Vec<&str> = ThemeMode::ALL.iter().map(|m| m.label()).collect();
        let theme_model = gtk4::StringList::new(&theme_labels);
        let theme_row = adw::ComboRow::builder()
            .title("Tema")
            .subtitle("Scegli il tema dell'app o segui quello di sistema")
            .model(&theme_model)
            .selected(initial_settings.theme_mode.to_index())
            .build();

        {
            let ctx_theme = ctx.clone();
            theme_row.connect_selected_notify(move |row| {
                let mode = ThemeMode::from_index(row.selected());
                {
                    let mut data = ctx_theme.data.lock().unwrap();
                    if data.settings.theme_mode == mode {
                        return;
                    }
                    data.settings.theme_mode = mode;
                    let _ = data.settings.save();
                }
                crate::apply_theme(mode);
            });
        }

        let notif_row = adw::SwitchRow::builder()
            .title("Notifiche desktop")
            .subtitle("Mostra notifiche di sistema per i nuovi messaggi")
            .active(initial_settings.notifications_enabled)
            .build();
        let autostart_row = adw::SwitchRow::builder()
            .title("Avvia all'accesso")
            .subtitle("Crea voce XDG autostart in ~/.config/autostart/")
            .active(initial_settings.start_on_login)
            .build();
        let tray_row = adw::SwitchRow::builder()
            .title("Riduci a icona in background")
            .subtitle("Mantieni la sincronizzazione attiva alla chiusura della finestra")
            .active(initial_settings.minimize_to_tray)
            .build();
        let incognito_row = adw::SwitchRow::builder()
            .title("Modalità Incognito")
            .subtitle("Leggi i messaggi senza inviare conferme di lettura né stato di scrittura")
            .active(initial_settings.incognito_global)
            .build();

        {
            let ctx_n = ctx.clone();
            notif_row.connect_active_notify(move |row| {
                let mut data = ctx_n.data.lock().unwrap();
                data.settings.notifications_enabled = row.is_active();
                let _ = data.settings.save();
            });
        }
        {
            let ctx_a = ctx.clone();
            autostart_row.connect_active_notify(move |row| {
                let mut data = ctx_a.data.lock().unwrap();
                data.settings.start_on_login = row.is_active();
                let _ = data.settings.save();
                if let Err(err) = data.settings.sync_autostart_entry() {
                    ctx_a.emit(UiEvent::ErrorToast(format!(
                        "Impossibile aggiornare autostart: {err}"
                    )));
                }
            });
        }
        {
            let ctx_t = ctx.clone();
            tray_row.connect_active_notify(move |row| {
                let mut data = ctx_t.data.lock().unwrap();
                data.settings.minimize_to_tray = row.is_active();
                let _ = data.settings.save();
            });
        }
        {
            let ctx_inc = ctx.clone();
            incognito_row.connect_active_notify(move |row| {
                let mut data = ctx_inc.data.lock().unwrap();
                data.settings.incognito_global = row.is_active();
                let _ = data.settings.save();
            });
        }

        prefs_group.add(&theme_row);
        prefs_group.add(&notif_row);
        prefs_group.add(&autostart_row);
        prefs_group.add(&tray_row);
        prefs_group.add(&incognito_row);
        container.append(&prefs_group);

        // STT group
        let stt_group = adw::PreferencesGroup::builder()
            .title("Trascrizione vocali (STT)")
            .description("Trascrive i messaggi vocali usando il servizio STT del backend Confluo.")
            .build();
        let stt_auto_row = adw::SwitchRow::builder()
            .title("Trascrivi automaticamente")
            .subtitle("Avvia la trascrizione appena apri una chat con vocali")
            .active(initial_settings.auto_transcribe_audio)
            .build();
        let stt_url_row = adw::EntryRow::builder()
            .title("URL server STT (vuoto = /_confluo/stt sul tuo server)")
            .show_apply_button(true)
            .build();
        stt_url_row.set_text(&initial_settings.stt_base_url);

        {
            let ctx_stt = ctx.clone();
            stt_auto_row.connect_active_notify(move |row| {
                let mut data = ctx_stt.data.lock().unwrap();
                data.settings.auto_transcribe_audio = row.is_active();
                let _ = data.settings.save();
            });
        }
        {
            let ctx_url = ctx.clone();
            stt_url_row.connect_apply(move |row| {
                let mut data = ctx_url.data.lock().unwrap();
                data.settings.stt_base_url = row.text().trim().to_string();
                let _ = data.settings.save();
                ctx_url.emit(UiEvent::InfoToast("URL server STT salvato".into()));
            });
        }
        stt_group.add(&stt_auto_row);
        stt_group.add(&stt_url_row);
        container.append(&stt_group);

        // Session / Logout group
        let danger_group = adw::PreferencesGroup::builder()
            .title("Sessione")
            .build();

        let logout_btn = gtk4::Button::with_label("Disconnetti account");
        logout_btn.add_css_class("destructive-action");
        logout_btn.set_halign(gtk4::Align::Start);

        {
            let ctx_lo = ctx.clone();
            let btn_ref = logout_btn.clone();
            logout_btn.connect_clicked(move |_| {
                let dialog = adw::AlertDialog::builder()
                    .heading("Disconnettersi da Confluo?")
                    .body("La sessione corrente verrà terminata e le credenziali locali verranno rimosse dal portachiavi.")
                    .default_response("cancel")
                    .close_response("cancel")
                    .build();
                dialog.add_response("cancel", "Annulla");
                dialog.add_response("logout", "Disconnetti");
                dialog.set_response_appearance("logout", adw::ResponseAppearance::Destructive);

                let ctx_confirm = ctx_lo.clone();
                dialog.connect_response(None, move |_dlg, response| {
                    if response == "logout" {
                        let creds = {
                            let mut data = ctx_confirm.data.lock().unwrap();
                            data.sync_generation += 1;
                            data.credentials.clone()
                        };
                        let ctx_bg = ctx_confirm.clone();
                        ctx_confirm.runtime.spawn(async move {
                            if let Some(c) = creds {
                                let _ = ctx_bg.matrix.logout(&c).await;
                            }
                            SecretStore::clear_session().await;
                            SecretStore::clear_recovery_key().await;
                            ctx_bg.emit(UiEvent::LoggedOut);
                        });
                    }
                });

                if let Some(root) = btn_ref.root() {
                    dialog.present(Some(&root));
                }
            });
        }

        danger_group.add(&logout_btn);
        container.append(&danger_group);

        clamp.set_child(Some(&container));
        scrolled.set_child(Some(&clamp));

        let view = Self {
            root: scrolled,
            account_row,
            sync_row,
            recovery_status,
        };
        view.refresh(&ctx);
        view
    }

    pub fn refresh(&self, ctx: &AppContext) {
        let data = ctx.data.lock().unwrap();
        if let Some(ref creds) = data.credentials {
            self.account_row.set_title(&creds.user_id);
            self.account_row
                .set_subtitle(&format!("{} • dispositivo {}", creds.homeserver, creds.device_id));
        } else {
            self.account_row.set_title("Utente");
            self.account_row.set_subtitle("Non connesso");
        }
        self.sync_row.set_subtitle(data.sync_status.label());
        let _ = &self.recovery_status;
    }
}

fn render_qr_rgba(text: &str, module_px: usize) -> Option<(u32, u32, Vec<u8>)> {
    let code = qrcode::QrCode::new(text.as_bytes()).ok()?;
    let width = code.width();
    let quiet = 4usize;
    let total_modules = width + quiet * 2;
    let img_dim = total_modules * module_px;
    let mut rgba = vec![255u8; img_dim * img_dim * 4];

    for y in 0..width {
        for x in 0..width {
            if code[(x, y)] == qrcode::Color::Dark {
                let px_y0 = (y + quiet) * module_px;
                let px_x0 = (x + quiet) * module_px;
                for dy in 0..module_px {
                    let row_start = (px_y0 + dy) * img_dim;
                    for dx in 0..module_px {
                        let idx = (row_start + px_x0 + dx) * 4;
                        rgba[idx] = 0;
                        rgba[idx + 1] = 0;
                        rgba[idx + 2] = 0;
                        rgba[idx + 3] = 255;
                    }
                }
            }
        }
    }

    Some((img_dim as u32, img_dim as u32, rgba))
}

fn render_qr_texture(text: &str, module_px: usize) -> Option<gtk4::gdk::MemoryTexture> {
    let (w, h, rgba) = render_qr_rgba(text, module_px)?;
    let bytes = gtk4::glib::Bytes::from_owned(rgba);
    let stride = (w as usize) * 4;
    Some(gtk4::gdk::MemoryTexture::new(
        w as i32,
        h as i32,
        gtk4::gdk::MemoryFormat::R8g8b8a8,
        &bytes,
        stride,
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn renders_pairing_qr_rgba_with_quiet_zone() {
        let (w, h, rgba) = render_qr_rgba("confluo://pair?v=1&hs=https%3A%2F%2Fexample.it&u=lorenzo", 4)
            .expect("qr should render");
        assert_eq!(w, h);
        assert!(w >= 100);
        assert_eq!(rgba.len(), (w * h * 4) as usize);
        // Top-left corner is inside quiet zone -> white
        assert_eq!(&rgba[0..4], &[255, 255, 255, 255]);
        // Must contain dark modules
        assert!(rgba.chunks_exact(4).any(|px| px == [0, 0, 0, 255]));
    }
}
