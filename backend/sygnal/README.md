# Confluo — Gateway Push Sygnal (FCM)

Questo servizio è il gateway push centrale per l'app Confluo distribuita su Play Store.
È **stateless** (nessun database) e riceve dai homeserver degli utenti solo `room_id` ed `event_id` (`event_id_only`), senza alcun contenuto dei messaggi.

## Configurazione

1. In Firebase Console crea/apri il progetto Android per `it.farnararo.confluo`:
   - Scarica `google-services.json` e mettilo in `app/google-services.json` prima della build Play Store (non committarlo).
   - Da **Project Settings → Service accounts → Generate new private key** scarica il JSON del service account e salvalo come `backend/sygnal/config/firebase-service-account.json` (`chmod 600`).
2. Copia la configurazione:
   ```bash
   mkdir -p config
   cp sygnal.yaml.example config/sygnal.yaml
   ```
3. Avvia Sygnal:
   ```bash
   docker compose up -d
   ```
4. Esponi in HTTPS (es. con Caddy) `https://push.getconfluo.it/_matrix/push/v1/notify` verso `127.0.0.1:5000`:
   ```caddyfile
   push.getconfluo.it {
       reverse_proxy 127.0.0.1:5000
   }
   ```

Se usi un dominio diverso da `push.getconfluo.it`, imposta `CONFLUO_SYGNAL_URL=https://<tuo-dominio>/_matrix/push/v1/notify` al momento della build Gradle.
