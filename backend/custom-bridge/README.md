# Custom Chat Bridges (`custom-bridge`)

Appservice Matrix leggero per integrare piattaforme di chat che non dispongono di un bridge Mautrix ufficiale (a partire da **Subito.it**).

## Architettura

- **`appservice.py`**: server HTTP compatibile con le Matrix Application Service API (`/_matrix/app/v1/transactions/{txnId}`, `/users/{userId}`) + loop di sincronizzazione periodica.
- **`matrix_api.py`**: client Matrix Client-Server API basato su `as_token` e `user_id` masquerading per creare stanze DM e inviare messaggi come ghost user (`@subito_<id>:<domain>`) o bot (`@subitobot:<domain>`).
- **`store.py`**: persistenza SQLite (`/data/bridge.db`) per mappatura `thread <-> room_id`, deduplicazione messaggi e credenziali di sessione.
- **`connectors/base.py`**: interfaccia `BaseConnector` riusabile per aggiungere altri portali (es. Vinted, Wallapop, Immobiliare).
- **`connectors/subito.py`**: connettore per Subito.it (basato sulle API REST di **Stream Chat** usate dalla chat web/mobile di Subito).
- **`connectors/ebay.py`**: connettore per eBay: di default usa la **sessione web** (cookie del browser, `/cnt/ViewMessage` su `www.ebay.<tld>`); in alternativa **OAuth 2.0** con la **Commerce Message API** `/commerce/message/v1` (scope `https://api.ebay.com/oauth/api_scope/commerce.message`).
- **`connectors/vinted.py`**: connettore per **Vinted** (basato sugli endpoint web v2 autenticati `/api/v2/inbox` e `/api/v2/conversations/<id>`).
- **`connectors/wallapop.py`**: connettore per **Wallapop** (basato sugli endpoint BFF `/bff/messaging/inbox` e `/bff/messaging/conversation/<id>` e sull'invio via PubNub REST).
- **`connectors/airbnb.py`**: connettore per **Airbnb** (basato sulla sessione web e gli endpoint `/api/v2/threads` e `/api/v2/messages`).
- **`connectors/mail/`**: connettore **Email** (IMAP in lettura sulla INBOX, SMTP per le risposte).

## Configurazione Synapse (`registration.yaml`)

Lo script `setup.sh` / `setup.bat` con il profilo `custom` (o il suo alias `subito`) fa tutto da solo. A mano:

1. Prepara la cartella dati (il container gira con UID `1000`) e copia il template di registrazione:
   ```bash
   mkdir -p backend/data/bridges/custom
   sudo chown 1000:1000 backend/data/bridges/custom
   cp backend/custom-bridge/registration.yaml.example backend/data/bridges/custom/registration.yaml
   ```
2. Genera due token casuali (es. `openssl rand -hex 32`) e sostituisci `REPLACE_WITH_RANDOM_AS_TOKEN` e `REPLACE_WITH_RANDOM_HS_TOKEN` in `backend/data/bridges/custom/registration.yaml`.
3. Copia il file nella cartella degli appservice di Synapse e registralo in `backend/data/synapse/homeserver.yaml`:
   ```bash
   cp backend/data/bridges/custom/registration.yaml backend/data/synapse/appservices/custom-bridge-registration.yaml
   ```
   ```yaml
   app_service_config_files:
     - /data/appservices/custom-bridge-registration.yaml
   ```
   *(Le due copie contengono gli stessi `as_token`/`hs_token`: tienile leggibili solo dall'utente del container che le usa, `chmod 600`.)*
4. Imposta `ALLOWED_USERS=@tuo_utente:example.com` in `backend/.env` e avvia lo stack:
   ```bash
   docker compose --profile custom up -d --build
   docker compose restart synapse
   ```
   Con `ALLOWED_USERS` vuoto il bridge non risponde a nessuno (all'avvio lo segnala nei log). Il container ha un healthcheck su `/health`: `docker compose ps` deve mostrarlo `healthy`.

## Limiti e sicurezza

- **Un solo utente.** Le sessioni dei portali sono una per connettore, non per utente Matrix: chi fa `login` collega l'account Subito/Vinted/eBay per tutto il bridge, e le stanze delle conversazioni vengono create e invitate solo per il **primo** utente di `ALLOWED_USERS` (in ordine alfabetico). Usa il bridge con un solo account per portale e un solo utente Matrix.
- **Credenziali in chiaro.** Cookie e token dei portali sono salvati in chiaro in `data/bridges/custom/bridge.db` (SQLite): proteggi la cartella (`chmod 700`, backup cifrati).
- **Messaggi di login.** Dopo ogni `login`/`login-cookie` il bot cancella (redact) il messaggio con le credenziali dalla management room. Se il bot non ha i permessi per farlo te lo scrive: in quel caso elimina il messaggio a mano.
- **`base_url`.** Per Vinted, eBay, Airbnb e Wallapop sono accettati solo gli indirizzi `https://` ufficiali (`www.vinted.<tld>`, `www.ebay.<tld>`, `www.airbnb.<tld>`, `it.wallapop.com` / `<cc>.wallapop.com`).
- **Polling.** Ogni `POLL_INTERVAL_SECONDS` (default 20) il bridge controlla i portali; dopo un errore il connettore rallenta con backoff esponenziale (fino a 30 minuti) e, se la sessione sembra scaduta o bloccata dall'anti-bot, il bot avvisa una sola volta nella management room. Il comando `sync` forza un controllo subito.

## Login Subito.it da Confluo

1. In Confluo apri **Aggiungi Account & Bridge → Marketplace → Subito.it → Connetti** (invita `@subitobot:example.com`).
2. Nella chat col bot puoi usare:
   - `login {"api_key": "...", "token": "<jwt>", "user_id": "..."}` (credenziali Stream Chat estratte dalla sessione browser su subito.it)
   - `login-cookie <Cookie header>` (prova a scambiare i cookie web con il token chat; se la protezione anti-bot blocca la chiamata server-side, usa il JSON Stream Chat estratto da browser/Playwright)
   - `status`, `sync`, `logout`, `help`

## Login Vinted da Confluo

1. In Confluo apri **Aggiungi Account & Bridge → Marketplace → Vinted → Connetti** (invita `@vintedbot:example.com`).
2. Nella chat col bot puoi usare:
   - `login {"cookies": "access_token_web=...; _vinted_fr_session=...", "base_url": "https://www.vinted.it"}`
   - `login-cookie <Cookie header estratto dal browser>`
   - `login <access_token_web>`
   - `status`, `sync`, `logout`, `help`

## Login eBay da Confluo

1. In Confluo apri **Aggiungi Account & Bridge → Marketplace → eBay → Connetti** (invita `@ebaybot:example.com`).
2. Nella chat col bot puoi usare:
   - **Sessione web (consigliata)**: accedi con il browser in-app di Confluo oppure invia i cookie del browser:
     - `login {"cookies": "s=...; nonsession=...; ...", "base_url": "https://www.ebay.it"}` (`base_url` facoltativo, default `https://www.ebay.it`; puoi aggiungere `"username"`)
     - `login-cookie <Cookie header estratto dal browser>`
   - **OAuth 2.0** (Commerce Message API, scope `commerce.message`):
     - `login {"access_token": "...", "refresh_token": "...", "client_id": "...", "client_secret": "...", "username": "..."}` (con `refresh_token`, `client_id` e `client_secret` il token scaduto viene rinnovato da solo)
     - `login {"code": "<auth_code>", "redirect_uri": "<RuName>", "client_id": "...", "client_secret": "...", "username": "..."}` (scambia l'authorization code con access/refresh token; se `EBAY_CLIENT_ID` e `EBAY_REDIRECT_URI` sono impostati, `help` mostra il link di autorizzazione)
     - `login <access_token>` (solo il token: niente rinnovo automatico; indica `EBAY_USERNAME` nel server per riconoscere i tuoi messaggi)
   - `status`, `sync`, `logout`, `help`

## Login Airbnb da Confluo

1. In Confluo apri **Aggiungi Account & Bridge → Marketplace → Airbnb → Connetti** (invita `@airbnbbot:example.com`).
2. Nella chat col bot puoi usare il browser in-app oppure inviare i cookie del browser:
   - `login {"cookies": "_airbed_session_id=...; _aat=...", "base_url": "https://www.airbnb.it"}`
   - `login-cookie <Cookie header estratto dal browser>`
   - `status`, `sync`, `logout`, `help`

## Login Wallapop da Confluo

1. In Confluo apri **Aggiungi Account & Bridge → Marketplace → Wallapop → Connetti** (invita `@wallapopbot:example.com`).
2. Nella chat col bot puoi usare il browser in-app oppure inviare i cookie/token web di Wallapop:
   - `login {"cookies": "accessToken=...; __Secure-next-auth.session-token=...", "base_url": "https://it.wallapop.com"}`
   - `login-cookie <Cookie header estratto dal browser>`
   - `login <accessToken JWT>`
   - `status`, `sync`, `logout`, `help`
## Login Email (IMAP/SMTP) da Confluo

Il connettore `connectors/mail/` legge la casella via IMAP e risponde via SMTP: ogni thread email è una stanza Matrix (titolo = oggetto pulito, mittente = ghost `@email_<indirizzo>` con il nome visualizzato).

1. In Confluo apri **Aggiungi Account & Bridge → Email → Connetti** (invita `@emailbot:example.com`).
2. Nella chat col bot puoi usare:
   - `login {"email": "tu@gmail.com", "password": "<password per app>"}` (facoltativi `imap_host`, `imap_port`, `smtp_host`, `smtp_port` per provider non riconosciuti)
   - `login <email> <password per app>`
   - `login microsoft <email>` (Outlook.com, Hotmail, Live, Microsoft 365: vedi sotto)
   - `status`, `sync`, `logout`, `help`

Note:
- **Gmail, iCloud, Yahoo** richiedono una **password per app** (serve la verifica in due passaggi): la password normale dell'account viene rifiutata.
- **Outlook / Hotmail / Live / Microsoft 365** non accettano password: usa `login microsoft <email>` (sezione seguente).
- Viene letta solo la **INBOX**; la cartella Posta inviata non viene considerata.
- La risposta parte verso il **mittente dell'ultimo messaggio ricevuto** nel thread (niente Rispondi a tutti), con `In-Reply-To`, `References` e oggetto `Re: <oggetto>`.
- Gli **allegati non vengono inoltrati**: nella stanza compare solo la riga `[N allegati non mostrati]`; in uscita viene inviato solo testo.
- Il **filtro newsletter/notifiche** è attivo di default (`List-Unsubscribe`, `List-Id`, `Precedence: bulk|list|junk`, `Auto-Submitted`, mittenti `no-reply`, `noreply`, `mailer-daemon`, ecc.). Variabili d'ambiente:
  - `EMAIL_FILTER_BULK` (default `true`): `false` disattiva il filtro
  - `EMAIL_LOOKBACK_DAYS` (default `7`): giorni di posta recuperati alla prima sincronizzazione
  - `EMAIL_MAX_MESSAGES_PER_POLL` (default `50`): massimo di messaggi per ciclo di polling
- La prima sincronizzazione copre gli ultimi `EMAIL_LOOKBACK_DAYS` giorni e al massimo i `EMAIL_MAX_MESSAGES_PER_POLL` messaggi più recenti.
- Le credenziali sono salvate come per gli altri connettori nel SQLite del bridge (`data/bridges/custom/bridge.db`, in chiaro): proteggi la cartella `data/`.

### Account Microsoft (Outlook.com, Hotmail, Microsoft 365)

Microsoft non accetta password per app: il bridge usa il flusso OAuth *device code* con XOAUTH2 (nessuna dipendenza aggiuntiva). Configurazione, una sola volta, a cura di chi gestisce il server:

1. Nel portale Microsoft Entra registra un'app (**App registrations → New registration**). Tipi di account supportati: qualsiasi directory organizzativa e account Microsoft personali (per il tenant `common`).
2. In **Authentication** imposta **Allow public client flows = Yes**.
3. In **API permissions** aggiungi i permessi delegati `IMAP.AccessAsUser.All`, `SMTP.Send` e `offline_access` (Office 365 Exchange Online).
4. Imposta in `.env` `EMAIL_MS_CLIENT_ID` (Application (client) ID dell'app) e, facoltativamente, `EMAIL_MS_TENANT` (`common` di default; oppure `consumers`, `organizations` o l'ID di un tenant). Poi `docker compose up -d custom-bridge`.
5. Per Microsoft 365 l'amministratore deve abilitare **SMTP AUTH** per la casella.

Login: nella chat col bot invia `login microsoft <email>` (oppure `login {"email": "<email>", "provider": "microsoft"}`). Il bot risponde con un indirizzo e un codice: aprilo nel browser, inserisci il codice e approva l'accesso. Il login resta in attesa fino alla scadenza del codice; un nuovo `login` durante l'attesa annulla quello in corso e ne avvia uno nuovo, con un nuovo codice. Il messaggio con il comando viene cancellato subito.

Note:
- Il token di accesso viene rinnovato automaticamente prima della scadenza; se Microsoft revoca la sessione il bridge chiede di ripetere `login microsoft <email>`.
- Con `EMAIL_MS_CLIENT_ID` vuoto il login Microsoft è disattivato e il bot lo segnala. Un `EMAIL_MS_TENANT` non valido lo disattiva e scrive un avviso nel log.
- I token (access e refresh) sono salvati come le altre credenziali; non compaiono mai nei log né nei messaggi Matrix (solo il codice di verifica e l'indirizzo di accesso).
- Le password per app non sono accettate per gli indirizzi Microsoft personali (`outlook.com`, `outlook.it`, `hotmail.com`, `hotmail.it`, `hotmail.co.uk`, `hotmail.fr`, `hotmail.de`, `hotmail.es`, `live.com`, `live.it`, `live.co.uk`, `live.fr`, `msn.com`).

### Aggiornamento di un'installazione esistente

I namespace del bot e dei ghost email non sono presenti nei `registration.yaml` creati prima di questa versione. Aggiungi a `data/bridges/custom/registration.yaml` (e alla copia in `data/synapse/appservices/custom-bridge-registration.yaml`), sotto `namespaces.users`:

```yaml
    - exclusive: true
      regex: "@emailbot:.*"
    - exclusive: true
      regex: "@email_.*:.*"
```

Poi riavvia Synapse e custom-bridge: `docker compose restart synapse custom-bridge`.

## Aggiungere un nuovo portale

1. Crea `connectors/<portale>.py` sottoclassando `BaseConnector` (`bot_localpart`, `ghost_prefix`, `fetch_updates`, `send_message`, `login_with_input`).
2. Aggiungi il namespace del bot e dei ghost user in `registration.yaml`.
3. Registra l'istanza del connettore in `appservice.py` e aggiungi la voce corrispondente in `BridgeNetwork` lato Android (`ConfluoModels.kt`).
