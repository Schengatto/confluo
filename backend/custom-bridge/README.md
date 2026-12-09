# Custom Chat Bridges (`custom-bridge`)

Appservice Matrix leggero per integrare piattaforme di chat che non dispongono di un bridge Mautrix ufficiale (a partire da **Subito.it**).

## Architettura

- **`appservice.py`**: server HTTP compatibile con le Matrix Application Service API (`/_matrix/app/v1/transactions/{txnId}`, `/users/{userId}`) + loop di sincronizzazione periodica.
- **`matrix_api.py`**: client Matrix Client-Server API basato su `as_token` e `user_id` masquerading per creare stanze DM e inviare messaggi come ghost user (`@subito_<id>:<domain>`) o bot (`@subitobot:<domain>`).
- **`store.py`**: persistenza SQLite (`/data/bridge.db`) per mappatura `thread <-> room_id`, deduplicazione messaggi e credenziali di sessione.
- **`connectors/base.py`**: interfaccia `BaseConnector` riusabile per aggiungere altri portali (es. Vinted, Wallapop, Immobiliare).
- **`connectors/subito.py`**: connettore per Subito.it (basato sulle API REST di **Stream Chat** usate dalla chat web/mobile di Subito).
- **`connectors/ebay.py`**: connettore per eBay (basato su eBay **OAuth 2.0** e **Commerce Message API** `/commerce/message/v1`, scope `https://api.ebay.com/oauth/api_scope/commerce.message`).
- **`connectors/vinted.py`**: connettore per **Vinted** (basato sugli endpoint web v2 autenticati `/api/v2/inbox` e `/api/v2/conversations/<id>`).

## Configurazione Synapse (`registration.yaml`)

1. Prepara la cartella dati e copia il template di registrazione:
   ```bash
   mkdir -p backend/data/bridges/custom
   cp backend/custom-bridge/registration.yaml.example backend/data/bridges/custom/registration.yaml
   ```
2. Genera due token casuali (es. `openssl rand -hex 32`) e sostituisci `REPLACE_WITH_RANDOM_AS_TOKEN` e `REPLACE_WITH_RANDOM_HS_TOKEN` in `backend/data/bridges/custom/registration.yaml`.
3. Registra il file in `backend/data/synapse/homeserver.yaml` (visibile a Synapse sotto `/data/` o montando il file):
   ```yaml
   # Copia o monta registration.yaml dentro data/synapse/ (es. data/synapse/custom-bridge-registration.yaml)
   app_service_config_files:
     - /data/custom-bridge-registration.yaml
   ```
   *(Assicurati che il file sia leggibile dal container `synapse` e che `as_token`/`hs_token` coincidano con quelli in `data/bridges/custom/registration.yaml`.)*
4. Imposta `ALLOWED_USERS=@tuo_utente:example.com` in `backend/.env` e avvia lo stack:
   ```bash
   docker compose --profile subito up -d --build
   docker compose restart synapse
   ```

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
   - `login {"access_token": "...", "refresh_token": "...", "client_id": "...", "client_secret": "...", "username": "..."}` (OAuth 2.0 User Access Token con scope `commerce.message`)
   - `login {"code": "<auth_code>", "redirect_uri": "<RuName>", "client_id": "...", "client_secret": "...", "username": "..."}` (scambia l'authorization code con access/refresh token)
   - `login <access_token>` (se `EBAY_USERNAME` / `EBAY_CLIENT_ID` sono configurati nel server)
   - `status`, `sync`, `logout`, `help`

## Aggiungere un nuovo portale

1. Crea `connectors/<portale>.py` sottoclassando `BaseConnector` (`bot_localpart`, `ghost_prefix`, `fetch_updates`, `send_message`, `login_with_input`).
2. Aggiungi il namespace del bot e dei ghost user in `registration.yaml`.
3. Registra l'istanza del connettore in `appservice.py` e aggiungi la voce corrispondente in `BridgeNetwork` lato Android (`ConfluoModels.kt`).
