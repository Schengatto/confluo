# Confluo Relay

Optional zero-config HTTPS reverse tunnel for self-hosted Confluo backends.

- **Free 30-day trial** (no credit card required), then **€2.99/month** or **€29/year**.
- **Bridge traffic never touches the relay:** Mautrix bridges stay on the user's home network and exit from the user's residential IP.
- **Strict allowlist:** only Matrix client-server endpoints (`/_matrix/client/*`, `/_matrix/media/*`, `/.well-known/matrix/client`) and Speech-to-Text (`/_confluo/stt/*`) are forwarded. Matrix federation and arbitrary web hosting are blocked (`403`).

## Running the Relay Server (VPS)

Place behind a wildcard HTTPS reverse proxy (e.g. Caddy for `relay.confluo.app` and `*.relay.confluo.app`):

```bash
RELAY_BASE_DOMAIN=relay.confluo.app \
RELAY_DATA_FILE=/var/lib/confluo-relay/accounts.json \
RELAY_WEBHOOK_SECRET=your-hmac-secret \
confluo-relay server --listen :8443
```

### Billing webhook

`POST /api/v1/webhooks/billing` with a JSON body
`{"event_id": "...", "slug": "...", "event": "subscription.active|subscription.renewed|subscription.canceled|account.suspended", "paid_until": "RFC3339, optional"}`
and two headers:

- `X-Confluo-Timestamp`: Unix time in seconds when the request was signed (accepted within ±5 minutes).
- `X-Confluo-Signature`: `sha256=` + hex HMAC-SHA256 of `"<timestamp>.<raw body>"` with `RELAY_WEBHOOK_SECRET`.

`event_id` must be unique per event: a repeated ID is acknowledged with `{"duplicate": true}` and not applied again.

## Running the Relay Client (User's Home Stack)

Enabled automatically via `--access-mode relay` in `backend/confluo_setup.py` (Docker Compose profile `relay`).
