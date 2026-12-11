# Confluo Backend — Agent Installation Guide

This document is a step-by-step runbook for AI agents (Claude Code, Codex, Gemini, etc.) tasked with deploying the self-hosted **Confluo** backend on a user's Linux server.

> **Rules for the agent:**
> - **Never** commit `.env`, `registration.yaml`, private keys, or user credentials to git.
> - **Never** log into the user's personal messaging accounts (WhatsApp, Telegram, Signal, Meta, etc.) yourself; leave bridge authentication to the user inside the Confluo app.
> - **Never** deploy with `enable_registration: true` or wildcard (`*`) bridge permissions.
> - Verify each step before moving to the next.

---

## 0. Gather Requirements First

Before running any installation commands, ask the user for the following (in a single concise prompt):

1. **Domains** (DNS A/AAAA records must already point to the server):
   - Matrix server name (`MATRIX_DOMAIN`, e.g. `example.com`)
   - Homeserver subdomain (e.g. `matrix.example.com`)
   - Push subdomain if enabling UnifiedPush (e.g. `ntfy.example.com`)
2. **Initial Matrix admin username** (e.g. `alice`). Federation is **disabled by default** (`federation_domain_whitelist: []`, as `confluo_setup.py` configures it); only ask whether the user explicitly wants to enable it.
3. **Bridges to enable** from `docker-compose.yml` profiles: `whatsapp`, `telegram`, `signal`, `meta` (Messenger), `instagram` (Instagram DM), `discord`.
   - If `telegram` is selected, the user will need a Telegram `api_id` and `api_hash` from <https://my.telegram.org>.
4. **Push notifications** (`push` profile using `ntfy` as UnifiedPush + Matrix push gateway): yes/no (recommended: yes).
5. **AI Assistants** (`ai` profile): which bots to enable (`claudebot`, `chatgptbot`, `grokbot`, `musebot`) and their API keys or local OpenAI-compatible URL (e.g. Ollama).
6. **Marketplace bridges** (`custom` profile, alias `subito`): whether to enable the custom bridge for Subito.it, Vinted and eBay.
7. **Voice message transcription** (`stt` profile): whether to enable `confluo-stt` and which upstream engine to use (`STT_URL` for `whisper.cpp` `/inference` or an OpenAI-compatible `/v1/audio/transcriptions` endpoint, plus optional `STT_API_KEY`).
8. **`ALLOWED_USERS`**: the Matrix IDs allowed to use the AI bots, custom bridge, and STT service (usually just `@<admin_user>:<MATRIX_DOMAIN>`). AI bots and custom-bridge refuse everyone when it is empty.
9. **Reverse proxy**: whether Caddy (recommended, see [`Caddyfile.example`](Caddyfile.example)) or an existing Nginx/Traefik/NPM instance will handle TLS.

---

## 1. Prerequisites Check

Run on the target server:

```bash
docker --version
docker compose version
```

Both Docker and Docker Compose v2 (`docker compose ...`) must be available. Also verify ports `80` and `443` are reachable for TLS termination.

---

## 2. Configure `.env`

From the `backend/` directory:

```bash
cd backend
cp .env.example .env
chmod 600 .env
```

Generate a strong `POSTGRES_PASSWORD` (e.g. `openssl rand -hex 24`) and set at minimum in `.env`:

```dotenv
MATRIX_DOMAIN=example.com
POSTGRES_USER=synapse
POSTGRES_PASSWORD=<generated_strong_password>
POSTGRES_DB=synapse
NTFY_BASE_URL=https://ntfy.example.com
ALLOWED_USERS=@<admin_user>:example.com
```

---

## 3. Generate and Configure Synapse (PostgreSQL + Native Sliding Sync)

1. Generate the initial Synapse configuration:

```bash
docker compose run --rm synapse generate
```

2. Edit `./data/synapse/homeserver.yaml`:
   - **Switch database from SQLite to PostgreSQL** (Synapse defaults to SQLite on `generate`—replace the `database:` block):
     ```yaml
     database:
       name: psycopg2
       args:
         user: synapse
         password: <POSTGRES_PASSWORD_FROM_ENV>
         database: synapse
         host: postgres
         cp_min: 5
         cp_max: 10
     ```
   - **Ensure registration is closed**:
     ```yaml
     enable_registration: false
     ```
   - **Enable native Sliding Sync (MSC4186)** (if not already enabled by default in the Synapse version):
     ```yaml
     experimental_features:
       msc4186_enabled: true
     ```
   - **Disable federation** (default for Confluo: private server) and increase the upload limit for media bridges:
     ```yaml
     federation_domain_whitelist: []
     max_upload_size: 100M
     ```
   - Prepare the appservices directory for bridges:
     ```bash
     mkdir -p ./data/synapse/appservices
     ```

3. Start PostgreSQL and Synapse, then verify native Sliding Sync:

```bash
docker compose up -d postgres synapse
```

Wait until Synapse responds, then verify `org.matrix.simplified_msc3575` is advertised:

```bash
curl -fsS http://127.0.0.1:8008/_matrix/client/versions | grep -o 'org.matrix.simplified_msc3575'
```

4. Create the user's Matrix account (non-interactive):

```bash
docker compose exec -T synapse register_new_matrix_user \
  -c /data/homeserver.yaml \
  -u <username> \
  -p <password> \
  -a \
  http://localhost:8008
```

---

## 4. Reverse Proxy & `.well-known`

Configure the reverse proxy to terminate TLS and route traffic (see [`Caddyfile.example`](Caddyfile.example) for a complete Caddy setup):

1. `https://<MATRIX_DOMAIN>/.well-known/matrix/client`:
   - `Content-Type: application/json`
   - `Access-Control-Allow-Origin: *`
   - Body: `{"m.homeserver":{"base_url":"https://matrix.<MATRIX_DOMAIN>"}}`
2. `https://<MATRIX_DOMAIN>/.well-known/matrix/server`: **skip it** with the default setup, where federation is disabled. Only if the user asked for federation (and you removed `federation_domain_whitelist: []`), serve:
   - `Content-Type: application/json`
   - Body: `{"m.server":"matrix.<MATRIX_DOMAIN>:443"}`
3. `https://matrix.<MATRIX_DOMAIN>`:
   - Proxy `/_matrix/*` and `/_synapse/client/*` to `http://127.0.0.1:8008`.
4. `https://ntfy.<MATRIX_DOMAIN>` (if `push` profile is enabled):
   - Proxy all traffic to `http://127.0.0.1:8090` (preserve `Host`, `X-Forwarded-For`, and WebSocket upgrade headers).

Verify external HTTPS endpoints:

```bash
curl -fsS "https://<MATRIX_DOMAIN>/.well-known/matrix/client"
curl -fsS "https://matrix.<MATRIX_DOMAIN>/_matrix/client/versions" | grep -o 'org.matrix.simplified_msc3575'
```

---

## 5. Enable Mautrix Bridges (Go / `bridgev2`)

All bridges in `docker-compose.yml` (`whatsapp`, `telegram`, `signal`, `meta`, `discord`) are modern Go `bridgev2` implementations.

Repeat for **each** requested bridge `<name>`:

1. **Generate initial config**:
   ```bash
   docker compose --profile <name> up -d mautrix-<name>
   sleep 3
   docker compose stop mautrix-<name>
   ```
   This creates `./data/bridges/<name>/config.yaml`.

2. **Edit `./data/bridges/<name>/config.yaml`**:
   - Set homeserver:
     ```yaml
     homeserver:
       address: http://synapse:8008
       domain: <MATRIX_DOMAIN>
     ```
   - Set appservice address to match the container name and bridge default port:
     - `whatsapp`: `http://mautrix-whatsapp:29318`
     - `telegram`: `http://mautrix-telegram:29317`
     - `signal`: `http://mautrix-signal:29328`
     - `meta`: `http://mautrix-meta:29319`
     - `instagram`: `http://mautrix-instagram:29330`
     - `discord`: `http://mautrix-discord:29334`
   - Restrict `bridge.permissions` (remove any `"*": ...` wildcard):
     ```yaml
     bridge:
       permissions:
         "<MATRIX_DOMAIN>": user
         "@<admin_user>:<MATRIX_DOMAIN>": admin
     ```
   - Enable initial chat/history import on login:
     ```yaml
     backfill:
       enabled: true
       max_initial_messages: 50
     ```
   - For **`meta`** and **`instagram`**: set `network.thread_backfill.batch_count: -1` (default `0` only fetches the first inbox page):
     ```yaml
     network:
       thread_backfill:
         batch_count: -1
     ```
   - Enable **double puppeting** (so messages sent from official apps appear as yours): create `./data/synapse/appservices/doublepuppet.yaml` (with `id: doublepuppet`, `url: null`, random `as_token`/`hs_token`, `sender_localpart: doublepuppet`, `namespaces.users` matching `@.*:<MATRIX_DOMAIN>` with `exclusive: false`), register `/data/appservices/doublepuppet.yaml` in `homeserver.yaml`, and add `<MATRIX_DOMAIN>: as_token:<AS_TOKEN>` under `double_puppet.secrets` in each bridge's `config.yaml`.
   - For **`telegram`**: set `telegram.api_id` and `telegram.api_hash` in `config.yaml`.

3. **Generate `registration.yaml`**:
   Start the bridge briefly so it writes `./data/bridges/<name>/registration.yaml`, then stop it:
   ```bash
   docker compose --profile <name> up -d mautrix-<name>
   sleep 3
   docker compose stop mautrix-<name>
   ```

4. **Register the appservice in Synapse**:
   ```bash
   cp ./data/bridges/<name>/registration.yaml ./data/synapse/appservices/<name>.yaml
   # Contains the appservice tokens: readable only by the Synapse user (owner of ./data/synapse).
   sudo chown --reference=./data/synapse ./data/synapse/appservices/<name>.yaml
   chmod 600 ./data/synapse/appservices/<name>.yaml
   ```
   Add `/data/appservices/<name>.yaml` under `app_service_config_files:` in `./data/synapse/homeserver.yaml`:
   ```yaml
   app_service_config_files:
     - /data/appservices/<name>.yaml
   ```

5. **Restart Synapse and start the bridge**:
   ```bash
   docker compose restart synapse
   docker compose --profile <name> up -d mautrix-<name>
   ```

6. Check logs to confirm the bridge started cleanly and connected to Synapse:
   ```bash
   docker compose logs --tail=20 mautrix-<name>
   ```

> **Note for the user:** To link each messaging account, open Confluo → **Add Account & Bridge** → **Connect** on the desired network and follow the bot's login prompt (`login` / `login-qr`).

---

## 6. Instant Push Notifications (`--profile push`)

`ntfy` acts as both the UnifiedPush server and the Matrix push gateway (`/_matrix/push/v1/notify`). Sygnal and Firebase are not needed.

1. Ensure `NTFY_BASE_URL=https://ntfy.<MATRIX_DOMAIN>` is set in `.env`.
2. Start `ntfy`:
   ```bash
   docker compose --profile push up -d
   ```
3. Verify health externally:
   ```bash
   curl -fsS "https://ntfy.<MATRIX_DOMAIN>/v1/health"
   ```

> **Note for the user:** On the Android phone, install **ntfy** (F-Droid or Play Store), set its default server to `https://ntfy.<MATRIX_DOMAIN>`, then enable **Background notifications** in Confluo Settings.

---

## 7. AI Assistants (`--profile ai`, Optional)

The `ai-bot` service runs `@claudebot`, `@chatgptbot`, `@grokbot`, and `@musebot` in a single process. Bots without a password + API key/URL in `.env` are automatically skipped.

1. Register Matrix users (`--no-admin`) for each bot you want to enable:
   ```bash
   docker compose exec -T synapse register_new_matrix_user \
     -c /data/homeserver.yaml \
     --no-admin \
     -u <bot_localpart> \
     -p <bot_password> \
     http://localhost:8008
   ```
   Valid `<bot_localpart>` values: `claudebot`, `chatgptbot`, `grokbot`, `musebot`.

2. Create the state directory with writable permissions for the container user (`1000`):
   ```bash
   mkdir -p ./data/ai-bot
   sudo chown 1000:1000 ./data/ai-bot
   chmod 700 ./data/ai-bot
   ```

3. Update `.env` with `ALLOWED_USERS=@<admin_user>:<MATRIX_DOMAIN>` and the credentials/keys for the enabled bots (`CLAUDE_BOT_PASSWORD` + `ANTHROPIC_API_KEY`, etc.).

4. Build and start (only after step 1: a bot whose user does not exist keeps retrying the login with backoff):
   ```bash
   docker compose --profile ai up -d --build
   docker compose logs --tail=20 ai-bot
   ```

---

## 7b. Marketplace Bridges (`--profile custom`, Optional)

The `custom-bridge` service is a Matrix Application Service for Subito.it (`@subitobot`), Vinted (`@vintedbot`) and eBay (`@ebaybot`). See [`custom-bridge/README.md`](custom-bridge/README.md).

1. Prepare the data directory and registration (random tokens):
   ```bash
   mkdir -p ./data/bridges/custom
   sudo chown 1000:1000 ./data/bridges/custom
   cp custom-bridge/registration.yaml.example ./data/bridges/custom/registration.yaml
   sed -i "s/REPLACE_WITH_RANDOM_AS_TOKEN/$(openssl rand -hex 32)/; s/REPLACE_WITH_RANDOM_HS_TOKEN/$(openssl rand -hex 32)/" ./data/bridges/custom/registration.yaml
   cp ./data/bridges/custom/registration.yaml ./data/synapse/appservices/custom-bridge-registration.yaml
   ```
   Make both copies readable only by the container user that reads them (`custom-bridge` runs as `1000`, Synapse as the owner of `./data/synapse`).
2. Register `/data/appservices/custom-bridge-registration.yaml` under `app_service_config_files:` in `homeserver.yaml`.
3. Make sure `ALLOWED_USERS` is set in `.env`: with an empty value the bridge ignores every user (the startup log warns about it), and new chat rooms are always created for the **first** user in the list (sessions are per bridge, not per user).
4. Start and check the health:
   ```bash
   docker compose restart synapse
   docker compose --profile custom up -d --build
   docker compose ps custom-bridge   # should become "healthy"
   ```

> **Note for the user:** the bridge stores portal cookies/tokens in plaintext in `./data/bridges/custom/bridge.db`. Login messages are redacted from the management room when the bot has permission; otherwise the user must delete them.

---

## 7c. Voice Message Transcription (`--profile stt`, Optional)

The `confluo-stt` service exposes `/_confluo/stt/*` on `127.0.0.1:8092`, authenticates requests against Synapse, forwards decrypted audio to `whisper.cpp` (`/inference`) or an OpenAI-compatible `/v1/audio/transcriptions` endpoint, and caches transcriptions per Matrix user in `./data/stt/transcriptions.db`.

1. Prepare the data directory owned by UID `1000`:
   ```bash
   mkdir -p ./data/stt
   sudo chown 1000:1000 ./data/stt
   chmod 700 ./data/stt
   ```
2. Set `STT_URL` (and optionally `STT_PROVIDER`, `STT_API_KEY`, `STT_MODEL`, `STT_LANGUAGE`) in `.env`.
3. Proxy `/_confluo/stt/*` to `http://127.0.0.1:8092` on `https://matrix.<MATRIX_DOMAIN>` (see [`Caddyfile.example`](Caddyfile.example)).
4. Start and verify:
   ```bash
   docker compose --profile stt up -d --build
   curl -fsS "http://127.0.0.1:8092/health"
   ```

---

## 8. Final Verification Checklist

Run these checks before reporting completion to the user:

- [ ] All selected containers are `Up` (and `healthy` where applicable): `docker compose ps`
- [ ] `.well-known/matrix/client` returns valid JSON over HTTPS with `base_url` pointing to `https://matrix.<MATRIX_DOMAIN>`
- [ ] `/_matrix/client/versions` advertises `org.matrix.simplified_msc3575`
- [ ] `enable_registration: false` is set in `data/synapse/homeserver.yaml`
- [ ] Every enabled bridge has restricted `permissions` (no `*` wildcard) and no errors in `docker compose logs`
- [ ] `ntfy` health endpoint returns `{"healthy":true}` (if `push` enabled)
- [ ] `ALLOWED_USERS` is set in `.env` (if `ai`, `custom`, or `stt` enabled) and `custom-bridge` / `confluo-stt` are `healthy`
- [ ] `.env` has `chmod 600` and `git status` shows no untracked secrets
