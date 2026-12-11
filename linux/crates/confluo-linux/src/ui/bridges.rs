use confluo_core::{BridgeCategory, BridgeNetwork, MatrixSession};
use gtk4::prelude::*;
use libadwaita as adw;

use crate::state::{AppContext, UiEvent};
use crate::ui::bridge_webview::open_bridge_login_webview;
use crate::ui::network_bg_class;

pub struct BridgesView {
    pub root: gtk4::ScrolledWindow,
    content_box: gtk4::Box,
    ctx: AppContext,
}

impl BridgesView {
    pub fn new(ctx: AppContext) -> Self {
        let scrolled = gtk4::ScrolledWindow::builder()
            .hscrollbar_policy(gtk4::PolicyType::Never)
            .vexpand(true)
            .hexpand(true)
            .build();

        let clamp = adw::Clamp::new();
        clamp.set_maximum_size(980);
        clamp.set_margin_top(20);
        clamp.set_margin_bottom(28);
        clamp.set_margin_start(20);
        clamp.set_margin_end(20);

        let content_box = gtk4::Box::new(gtk4::Orientation::Vertical, 22);
        clamp.set_child(Some(&content_box));
        scrolled.set_child(Some(&clamp));

        let view = Self {
            root: scrolled,
            content_box,
            ctx,
        };
        view.refresh();
        view
    }

    pub fn refresh(&self) {
        while let Some(child) = self.content_box.first_child() {
            self.content_box.remove(&child);
        }

        // Page header
        let header = gtk4::Box::new(gtk4::Orientation::Vertical, 4);
        let title = gtk4::Label::new(Some("Bridge e Reti"));
        title.add_css_class("title-1");
        title.set_halign(gtk4::Align::Start);
        let subtitle = gtk4::Label::new(Some(
            "Gestisci le connessioni ai bridge Mautrix, ai marketplace e agli assistenti AI.",
        ));
        subtitle.add_css_class("confluo-muted");
        subtitle.set_halign(gtk4::Align::Start);
        header.append(&title);
        header.append(&subtitle);
        self.content_box.append(&header);

        let (domain, connected_nets, bot_room_by_net) = {
            let data = self.ctx.data.lock().unwrap();
            let domain = data
                .credentials
                .as_ref()
                .map(|c| c.homeserver_domain().to_string())
                .unwrap_or_default();
            let mut connected = std::collections::HashSet::new();
            let mut bot_rooms = std::collections::HashMap::new();
            for room in data.rooms.values() {
                if room.is_bridge_bot_room {
                    bot_rooms.insert(room.network, room.id.clone());
                } else if room.network != BridgeNetwork::Matrix {
                    connected.insert(room.network);
                }
            }
            (domain, connected, bot_rooms)
        };

        for &category in BridgeCategory::BRIDGE_CATEGORIES {
            let section = gtk4::Box::new(gtk4::Orientation::Vertical, 10);

            let cat_label = gtk4::Label::new(Some(category.label()));
            cat_label.add_css_class("title-3");
            cat_label.set_halign(gtk4::Align::Start);
            section.append(&cat_label);

            let flow = gtk4::FlowBox::new();
            flow.set_selection_mode(gtk4::SelectionMode::None);
            flow.set_column_spacing(12);
            flow.set_row_spacing(12);
            flow.set_min_children_per_line(1);
            flow.set_max_children_per_line(3);
            flow.set_homogeneous(true);

            for &net in BridgeNetwork::ALL
                .iter()
                .filter(|&&n| n.category() == category)
            {
                let is_connected = connected_nets.contains(&net);
                let bot_room_id = bot_room_by_net.get(&net).cloned();
                let card = self.build_bridge_card(net, &domain, is_connected, bot_room_id);
                flow.insert(&card, -1);
            }

            section.append(&flow);
            self.content_box.append(&section);
        }
    }

    fn build_bridge_card(
        &self,
        network: BridgeNetwork,
        domain: &str,
        is_connected: bool,
        bot_room_id: Option<String>,
    ) -> gtk4::Box {
        let card = gtk4::Box::new(gtk4::Orientation::Vertical, 10);
        card.add_css_class("confluo-bridge-card");

        // Top row: badge + name + status pill
        let top = gtk4::Box::new(gtk4::Orientation::Horizontal, 10);
        let badge = gtk4::Label::new(Some(network.short_label()));
        badge.add_css_class("confluo-net-badge");
        badge.add_css_class(&network_bg_class(network));
        badge.set_width_request(34);
        badge.set_height_request(24);

        let name = gtk4::Label::new(Some(network.display_name()));
        name.add_css_class("heading");
        name.set_hexpand(true);
        name.set_halign(gtk4::Align::Start);

        let status = gtk4::Label::new(Some(if is_connected {
            "Attivo"
        } else if bot_room_id.is_some() {
            "Pronto"
        } else {
            "Non collegato"
        }));
        status.add_css_class("confluo-status-pill");
        status.add_css_class(if is_connected {
            "connected"
        } else {
            "disconnected"
        });

        top.append(&badge);
        top.append(&name);
        top.append(&status);
        card.append(&top);

        let bot_id_text = network
            .primary_bot_user_id(domain)
            .unwrap_or_else(|| format!("@{}", network.bot_localpart_prefixes().first().unwrap_or(&"bot")));
        let sub = gtk4::Label::new(Some(&bot_id_text));
        sub.add_css_class("confluo-caption");
        sub.set_halign(gtk4::Align::Start);
        sub.set_ellipsize(gtk4::pango::EllipsizeMode::End);
        card.append(&sub);

        // Action buttons
        let actions = gtk4::Box::new(gtk4::Orientation::Horizontal, 8);
        actions.set_halign(gtk4::Align::End);

        if network.marketplace_login_url().is_some() {
            let web_btn = gtk4::Button::with_label("Browser sicuro");
            web_btn.add_css_class("flat");
            let card_ref = card.clone();
            web_btn.connect_clicked(move |_| {
                if let Some(root) = card_ref.root() {
                    if let Ok(win) = root.downcast::<gtk4::Window>() {
                        open_bridge_login_webview(&win, network);
                    }
                }
            });
            actions.append(&web_btn);
        }

        let chat_btn = gtk4::Button::with_label(if bot_room_id.is_some() {
            "Apri chat bot"
        } else {
            "Avvia bot"
        });
        chat_btn.add_css_class("suggested-action");
        let ctx = self.ctx.clone();
        let domain_owned = domain.to_string();
        chat_btn.connect_clicked(move |_| {
            if let Some(ref existing_room) = bot_room_id {
                ctx.emit(UiEvent::RoomOpened(existing_room.clone()));
                return;
            }
            let Some(bot_uid) = network.primary_bot_user_id(&domain_owned) else {
                ctx.emit(UiEvent::ErrorToast("Homeserver non configurato".into()));
                return;
            };
            let creds = ctx.data.lock().unwrap().credentials.clone();
            if let Some(creds) = creds {
                let ctx_bg = ctx.clone();
                ctx.runtime.spawn(async move {
                    match ctx_bg.matrix.create_direct_room(&creds, &bot_uid).await {
                        Ok(room_id) => {
                            ctx_bg.emit(UiEvent::RoomOpened(room_id));
                        }
                        Err(err) => {
                            ctx_bg.emit(UiEvent::ErrorToast(format!(
                                "Impossibile avviare il bot: {err}"
                            )));
                        }
                    }
                });
            }
        });
        actions.append(&chat_btn);
        card.append(&actions);

        card
    }
}
