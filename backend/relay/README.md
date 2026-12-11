# Confluo Relay

Optional zero-config HTTPS reverse tunnel for self-hosted Confluo backends.

- **Free 30-day trial** (no credit card required), then **€2.99/month** or **€29/year**.
- **Bridge traffic never touches the relay:** Mautrix bridges stay on the user's home network and exit from the user's residential IP.
- **Strict allowlist:** only Matrix client-server endpoints (`/_matrix/client/*`, `/_matrix/media/*`, `/.well-known/matrix/client`), UnifiedPush (`/_confluo/push/*`), and Speech-to-Text (`/_confluo/stt/*`) are forwarded. Matrix federation and arbitrary web hosting are blocked (`403`).

## Running the Relay Server (VPS)

Place behind a wildcard HTTPS reverse proxy (e.g. Caddy for `relay.confluo.app` and `*.relay.confluo.app`):

```bash
RELAY_BASE_DOMAIN=relay.confluo.app \
RELAY_DATA_FILE=/var/lib/confluo-relay/accounts.json \
RELAY_WEBHOOK_SECRET=your-hmac-secret \
confluo-relay server --listen :8443
```

## Running the Relay Client (User's Home Stack)

Enabled automatically via `--access-mode relay` in `backend/confluo_setup.py` (Docker Compose profile `relay`).
