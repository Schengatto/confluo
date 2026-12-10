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

## Aggiungere un nuovo portale

1. Crea `connectors/<portale>.py` sottoclassando `BaseConnector` (`bot_localpart`, `ghost_prefix`, `fetch_updates`, `send_message`, `login_with_input`).
2. Aggiungi il namespace del bot e dei ghost user in `registration.yaml`.
3. Registra l'istanza del connettore in `appservice.py` e aggiungi la voce corrispondente in `BridgeNetwork` lato Android (`ConfluoModels.kt`).
