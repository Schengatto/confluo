# Confluo — Guida Self-Hosting Backend

Confluo non usa server centralizzati: ogni utente gestisce il proprio homeserver Matrix, Sliding Sync e i bridge desiderati.

## Prerequisiti
- Un server Linux / VPS con Docker e Docker Compose v2
- Un dominio con record DNS puntati al server (es. `matrix.example.com`, `slidingsync.example.com`)
- Un reverse proxy HTTPS (es. Caddy o Nginx)

## 1. Configurazione iniziale
```bash
cd backend
cp .env.example .env
# Modifica .env impostando MATRIX_DOMAIN, POSTGRES_PASSWORD e SYNCV3_SECRET
```

Genera la configurazione iniziale di Synapse:
```bash
docker compose run --rm synapse generate
```

Crea il database `slidingsync` in PostgreSQL (la prima volta):
```bash
docker compose up -d postgres
docker compose exec postgres psql -U synapse -c "CREATE DATABASE slidingsync;"
```

Avvia il core (Synapse + Sliding Sync):
```bash
docker compose up -d
```

Crea il tuo utente Matrix:
```bash
docker compose exec synapse register_new_matrix_user -c /data/homeserver.yaml http://localhost:8008
```

## 2. Reverse Proxy & `.well-known`
Confluo usa `SlidingSyncVersionBuilder.DISCOVER`, quindi il tuo dominio deve esporre `/.well-known/matrix/client` con l'URL del homeserver e del proxy Sliding Sync.
Vedi [`Caddyfile.example`](Caddyfile.example) per una configurazione pronta con Caddy.

## 3. Abilitare i Bridge Mautrix
Avvia solo i bridge che ti servono usando i profili Docker Compose:
```bash
docker compose --profile whatsapp --profile telegram up -d
```
Profili disponibili: `whatsapp`, `telegram`, `signal`, `meta`, `discord`, `push` (`ntfy`).

Per ogni bridge:
1. Avvialo una prima volta per generare `./data/bridges/<rete>/config.yaml`.
2. Configura l'URL del homeserver (`http://synapse:8008`) e il dominio nel `config.yaml` del bridge.
3. Genera `registration.yaml` e registralo in `./data/synapse/homeserver.yaml` sotto `app_service_config_files`.
4. Riavvia Synapse e il bridge.

Una volta collegato, apri **Aggiungi Account & Bridge** nell'app Confluo e premi **Connetti** per avviare la chat col bot (es. `@whatsappbot:matrix.example.com`) e fare il login (QR / codice).

## 4. Notifiche Push (opzionale)
Confluo supporta il polling in background tramite WorkManager oppure endpoint **UnifiedPush / ntfy** configurabili nelle Impostazioni dell'app (vedi anche [`../SERVER_SETUP.md`](../SERVER_SETUP.md) per Sygnal con app ID `it.farnararo.confluo`).
