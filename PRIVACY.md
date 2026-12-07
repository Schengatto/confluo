# Privacy Policy — Confluo

**Last updated:** 2026-12-07

Confluo is an open-source, self-hosted-first Matrix client for Android (`it.farnararo.confluo`).

## 1. No Developer-Operated Servers
Confluo does **not** operate any central backend servers, analytics, crash reporting, or telemetry services. The app connects exclusively to the Matrix homeserver (and optional UnifiedPush / ntfy endpoint) explicitly configured by you.

## 2. Data Stored Locally on Your Device
- **Matrix session & encryption keys:** Stored locally in your device's private app storage (`DataStore` and `matrix_data` / `matrix_cache`) so you stay signed in and can decrypt E2EE messages. Android cloud backup (`allowBackup`) is disabled.
- **Push settings:** Your background notification preference and optional ntfy/UnifiedPush URL are stored locally on your device.

## 3. Permissions Used
- **Internet (`INTERNET`, `ACCESS_NETWORK_STATE`):** Required to communicate with your Matrix homeserver and optional push endpoint.
- **Microphone (`RECORD_AUDIO`):** Used only when you choose to record a voice message. Audio is sent directly to your Matrix room on your homeserver.
- **Notifications (`POST_NOTIFICATIONS`):** Used to display local/background message notifications on Android 13+.

## 4. Third-Party Services
Any third-party messaging bridges (e.g., WhatsApp, Telegram, Signal, Meta, Discord) run on **your** self-hosted Matrix server stack and are governed by your own server configuration and those networks' respective policies.

## 5. Contact
For privacy questions or issues, open an issue on the [Confluo GitHub repository](https://github.com/baldarn/confluo/issues).
