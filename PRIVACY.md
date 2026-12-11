# Privacy Policy — Confluo

**Last updated:** 2026-12-11

Confluo is an open-source, self-hosted-first Matrix client for Android (`it.farnararo.confluo`).

## 1. Self-Hosted Backend & Stateless Push Gateway
Confluo does **not** operate any central message storage, analytics, crash reporting, or telemetry services. The app connects directly to the Matrix homeserver explicitly configured by you. If you enable instant notifications on Android or iOS, your homeserver sends stateless wake-up pings (`event_id_only` — room and event IDs only, never message content or sender names) through the Confluo Sygnal push gateway (`push.getconfluo.it`, or a custom Sygnal gateway you configure) to FCM / APNs so the app can wake up and fetch messages directly from your homeserver.

## 2. Data Stored Locally on Your Device
- **Matrix session & encryption keys:** Stored locally in your device's private app storage (`DataStore` and `matrix_data` / `matrix_cache`) so you stay signed in and can decrypt E2EE messages. Android cloud backup (`allowBackup`) is disabled.
- **Push settings:** Your notification preference, push token, and optional custom push gateway URL are stored locally on your device. The push token is also registered as a pusher on your homeserver, and is removed when you turn notifications off or log out.

## 3. Permissions Used
- **Internet (`INTERNET`, `ACCESS_NETWORK_STATE`):** Required to communicate with your Matrix homeserver and optional push endpoint.
- **Microphone (`RECORD_AUDIO`):** Used only when you choose to record a voice message. Audio is sent directly to your Matrix room on your homeserver.
- **Notifications (`POST_NOTIFICATIONS`):** Used to display local/background message notifications on Android 13+.
- **Contacts (`READ_CONTACTS`):** Optional permission used strictly on-device to resolve phone numbers in bridged chats (e.g. WhatsApp, Signal) into local contact display names. Your contacts are never uploaded or shared with any server.

## 4. Third-Party Services
Any third-party messaging bridges (e.g., WhatsApp, Telegram, Signal, Meta, Discord) run on **your** self-hosted Matrix server stack and are governed by your own server configuration and those networks' respective policies.

## 5. Contact
For privacy questions or issues, open an issue on the [Confluo GitHub repository](https://github.com/baldarn/confluo/issues).
