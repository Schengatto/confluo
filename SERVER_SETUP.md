# Confluo — Server-Side Architecture & Setup

Confluo parla solo il protocollo **Matrix** (con `matrix-rust-sdk` e Sliding Sync). Il bridging verso le altre reti, le notifiche push e i canali AI stanno lato server. La guida passo passo con Docker Compose è in [`backend/README.md`](backend/README.md).

```text
 Telefono                                   Server
┌──────────────┐  Matrix C-S + Sliding Sync ┌───────────────────────────────┐
│   Confluo    │ ─────────────────────────▶ │ Synapse ──▶ bridge Mautrix     │
│              │                            │    │    └─▶ ai-bot (Claude, …)  │
│  FCM / APNs  │ ◀── Sygnal (event_id_only) ┘    │                           │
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

### Credenziali API per Telegram
Per attivare `mautrix-telegram` ogni utente deve creare una propria app gratuita su [https://my.telegram.org/apps](https://my.telegram.org/apps) (una sola volta):
1. Accedi su `my.telegram.org/apps` col tuo numero Telegram (con prefisso, es. `+39...`) e inserisci il codice ricevuto nell'app Telegram.
2. Apri **API development tools**, inserisci **App title** (es. `Confluo`), **Short name** (es. `confluo`), seleziona **Platform: Desktop** e premi **Create application** (se compare `ERROR`, disattiva temporaneamente eventuali VPN/ad-blocker).
3. Copia **App api_id** e **App api_hash** nella configurazione del bridge (wizard desktop, `./setup.sh`, add-on Home Assistant o `data/bridges/telegram/config.yaml`).

---

## 3. Notifiche push istantanee (FCM / APNs via Sygnal)
Non serve installare nulla lato server dell'utente:

1. L'app Confluo registra automaticamente sul tuo homeserver un pusher HTTP (`app_id` `it.farnararo.confluo`) verso il gateway **Sygnal** (`https://push.getconfluo.it/_matrix/push/v1/notify`, oppure un gateway Sygnal personalizzato indicato nelle Impostazioni).
2. A ogni messaggio Synapse invia a Sygnal solo una sveglia silenziosa (`event_id_only`, mai il testo o il mittente).
3. Sygnal inoltra la sveglia a FCM/APNs, l'app si sveglia e legge i messaggi non letti direttamente dal tuo homeserver.

Il controllo periodico (`PushSyncWorker`, ogni 15 minuti) resta attivo come riserva se sul dispositivo non sono disponibili i servizi push. Per chi compila l'app in autonomia con le proprie chiavi Firebase/Apple, lo stack di riferimento è in [`backend/sygnal/`](backend/sygnal/README.md).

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
