# Confluo — Server-Side Architecture & Setup

Per replicare l'esperienza completa di messaggistica unificata su **Confluo**, l'app Android comunica esclusivamente via protocollo **Matrix** (con `matrix-rust-sdk` e Sliding Sync). Tutto il bridging verso reti terze, le notifiche push istantanee e i canali AI risiedono lato server.

---

## 1. Homeserver Matrix + Sliding Sync
Confluo utilizza `RoomListService` e `SyncService` (`SlidingSyncVersionBuilder.DISCOVER`).

- **Homeserver consigliato**: **Synapse** (con supporto Sliding Sync nativo MSC3575/MSC4186 abilitato oppure **sliding-sync-proxy** davanti a Synapse) o **Continuwuity** / **Conduit**.
- **Well-known** (`/.well-known/matrix/client`):
  ```json
  {
    "m.homeserver": { "base_url": "https://matrix.example.com" },
    "org.matrix.msc3575.proxy": { "url": "https://slidingsync.example.com" }
  }
  ```

---

## 2. Bridge Mautrix (Canali Messaggistica & Social)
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
Nella schermata **Aggiungi Account & Bridge** di Confluo, premendo **Connetti** viene aperta una DM con il bot del bridge (es. `@whatsappbot:domain`) e nella chat compaiono i comandi rapidi (`help`, `login`, `login-qr`, `list-logins`, `ping`).

---

## 3. Notifiche Push Istantanee (senza Google FCM)
Attualmente Confluo usa `PushSyncWorker` (WorkManager ogni 15 minuti) come fallback locale. Per avere notifiche istantanee:

1. **Sygnal** (Matrix Push Gateway): da configurare come gateway push per l'app ID `it.farnararo.confluo`.
2. **UnifiedPush + ntfy**:
   - Istanza **ntfy** self-hosted (es. `https://ntfy.example.com`).
   - Collegamento di Sygnal verso il server UnifiedPush/ntfy (push HTTP senza passare da Firebase).
   - Registrazione del `Pusher` dal client Matrix verso l'endpoint UnifiedPush configurato nelle Impostazioni.

---

## 4. Canali AI (Claude Duet, ChatGPT, Grok, Muse)
In Confluo i canali AI sono stanze Matrix gestite da bot dedicati. Lato server basta eseguire un piccolo servizio Python/Go (es. con `matrix-nio` o `mautrix-python`) registrato con i seguenti localpart:

- **Claude Duet**: `@claudebot` (API Anthropic Claude)
- **ChatGPT**: `@chatgptbot` (API OpenAI)
- **Grok Bot**: `@grokbot` (API xAI)
- **Muse**: `@musebot` (assistente custom / modello locale via Ollama/vLLM)

Confluo riconosce automaticamente questi bot nella categoria **Assistenti AI**, non li nasconde tra i bot di sistema e li rende accessibili sia dall'Inbox principale sia dalla schermata **Aggiungi Account & Bridge**.
