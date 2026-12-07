# Confluo — Server-Side Architecture & Setup

Confluo parla solo il protocollo **Matrix** (con `matrix-rust-sdk` e Sliding Sync). Il bridging verso le altre reti, le notifiche push e i canali AI stanno lato server. La guida passo passo con Docker Compose è in [`backend/README.md`](backend/README.md).

```text
 Telefono                                   Server
┌──────────────┐  Matrix C-S + Sliding Sync ┌───────────────────────────────┐
│   Confluo    │ ─────────────────────────▶ │ Synapse ──▶ bridge Mautrix     │
│              │                            │    │    └─▶ ai-bot (Claude, …)  │
│  ntfy (UP)   │ ◀───── UnifiedPush ─────── │ ntfy ◀── pusher (gateway push) │
└──────────────┘                            └───────────────────────────────┘
```

---

## 1. Homeserver Matrix + Sliding Sync
Confluo usa `RoomListService` e `SyncService` con `SlidingSyncVersionBuilder.DISCOVER`, che sceglie il **Sliding Sync nativo** (MSC4186) se il server lo annuncia in `/_matrix/client/versions` (`org.matrix.simplified_msc3575`). Il vecchio `sliding-sync-proxy` non è supportato dalla versione attuale del `matrix-rust-sdk`.

- **Homeserver consigliato**: **Synapse** recente (Sliding Sync nativo incluso). Altri server vanno bene se implementano MSC4186.
- **Login**: in Confluo puoi scrivere il server name (`example.com`) oppure l'URL del homeserver; il nome viene risolto tramite `.well-known`.
- **Well-known** (`https://example.com/.well-known/matrix/client`):
  ```json
  { "m.homeserver": { "base_url": "https://matrix.example.com" } }
  ```

---

## 2. Bridge Mautrix (messaggistica e social)
Ogni rete richiede un appservice bridge collegato al homeserver tramite file `registration.yaml`.

### Reti principali (Mautrix Go / Megabridge)
| Rete | Bridge | Bot localpart atteso da Confluo |
|---|---|---|
| WhatsApp | `mautrix-whatsapp` | `@whatsappbot` |
| Instagram & Messenger | `mautrix-meta` | `@instagrambot` / `@metabot` |
| Telegram | `mautrix-telegram` | `@telegrambot` |
| Signal | `mautrix-signal` | `@signalbot` |
| Google Messages (SMS/RCS) | `mautrix-gmessages` | `@gmessagesbot` |
| Discord | `mautrix-discord` | `@discordbot` |
| Slack | `mautrix-slack` | `@slackbot` |
| LinkedIn | `mautrix-linkedin` | `@linkedinbot` |
| Google Chat | `mautrix-googlechat` | `@googlechatbot` |
| Google Voice | `mautrix-gvoice` | `@gvoicebot` |
| X (Twitter) | `mautrix-twitter` | `@twitterbot` |

### Reti secondarie / legacy
Per **Reddit**, **Tumblr**, **LINE**, **Viber**, **Snapchat**, **WeChat**, **GroupMe** esistono bridge community o implementazioni parziali (spesso più fragili per via delle API proprietarie). Confluo è già predisposto in `BridgeNetwork` per riconoscerli automaticamente se presenti.

### Provisioning da app
Nella schermata **Aggiungi Account & Bridge** di Confluo, premendo **Connetti** viene aperta una DM con il bot del bridge (es. `@whatsappbot:example.com`) e nella chat compaiono i comandi rapidi (`help`, `login`, `login-qr`, `list-logins`, `ping`).

---

## 3. Notifiche push istantanee (senza Google FCM)
Confluo usa **UnifiedPush** con **ntfy**, che fa anche da gateway push Matrix: Sygnal non serve.

1. L'app ntfy sul telefono (il *distributore*) dà a Confluo un endpoint, es. `https://ntfy.example.com/upAbC123`.
2. Confluo registra sul homeserver un pusher HTTP con `app_id` `it.farnararo.confluo`, `pushkey` = endpoint e `url` = `https://ntfy.example.com/_matrix/push/v1/notify` (stesso host dell'endpoint, oppure il gateway indicato nelle Impostazioni).
3. A ogni messaggio Synapse chiama il gateway (formato `event_id_only`), ntfy inoltra al telefono, Confluo si sveglia e mostra la notifica leggendo i messaggi non letti dal homeserver.

Il controllo periodico (`PushSyncWorker`, ogni 15 minuti) resta attivo come riserva, ed è l'unico meccanismo se sul telefono non c'è un distributore UnifiedPush.

---

## 4. Canali AI (Claude, ChatGPT, Grok, Muse)
In Confluo i canali AI sono DM con bot Matrix. Il servizio [`backend/ai-bot`](backend/ai-bot/) (Python, `matrix-nio`) li gestisce tutti:

| Bot | Localpart | Modello |
|---|---|---|
| Claude Duet | `@claudebot` | API Anthropic (`claude-opus-5-5` di default) |
| ChatGPT | `@chatgptbot` | API OpenAI |
| Grok Bot | `@grokbot` | API xAI |
| Muse | `@musebot` | modello locale con API compatibile OpenAI (Ollama, vLLM) |

Confluo riconosce automaticamente questi bot nella categoria **Assistenti AI**, non li nasconde tra i bot di sistema e li rende accessibili sia dall'Inbox principale sia dalla schermata **Aggiungi Account & Bridge**.
