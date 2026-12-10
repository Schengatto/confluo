"""Subito.it connector using Stream Chat REST API and web session credentials."""

from __future__ import annotations

import base64
import json
import os
from typing import Any

import httpx

from connectors.base import (
    BaseConnector,
    ConnectorStatus,
    ExternalMessage,
    ExternalSender,
    ExternalThread,
    RateLimitedError,
    SessionExpiredError,
    parse_iso_ms as _parse_iso_ms,
    parse_retry_after,
    sanitize_localpart_suffix,
)

DEFAULT_STREAM_BASE_URL = "https://chat.stream-io-api.com"
DEFAULT_SUBITO_TOKEN_URL = "https://hades.subito.it/v1/chat/token"


def _decode_jwt_sub(token: str) -> str:
    """Extract `user_id` or `sub` from an unverified JWT payload if present."""
    parts = token.split(".")
    if len(parts) < 2:
        return ""
    payload = parts[1]
    payload += "=" * (-len(payload) % 4)
    try:
        decoded = json.loads(base64.urlsafe_b64decode(payload.encode("ascii")))
        return str(decoded.get("user_id") or decoded.get("sub") or "")
    except Exception:
        return ""


class SubitoConnector(BaseConnector):
    """Bridges Subito.it marketplace conversations via Stream Chat API."""

    name = "subito"
    display_name = "Subito.it"
    bot_localpart = "subitobot"
    ghost_prefix = "subito_"
    bridge_self_messages = True
    login_help = (
        "Invia le credenziali Subito.it con uno di questi formati:\n"
        "- `login {\"api_key\": \"...\", \"token\": \"<jwt>\", \"user_id\": \"...\"}`\n"
        "- `login <jwt_token>` (se SUBITO_STREAM_API_KEY e' impostata nel server)\n"
        "- `login-cookie <Cookie header estratto dal browser>`"
    )

    def __init__(
        self,
        *,
        stream_base_url: str | None = None,
        subito_token_url: str | None = None,
        http_client: httpx.AsyncClient | None = None,
    ) -> None:
        self.stream_base_url = (
            stream_base_url or os.getenv("SUBITO_STREAM_BASE_URL") or DEFAULT_STREAM_BASE_URL
        ).rstrip("/")
        self.subito_token_url = (
            subito_token_url or os.getenv("SUBITO_TOKEN_URL") or DEFAULT_SUBITO_TOKEN_URL
        )
        self._owns_client = http_client is None
        self._client = http_client or httpx.AsyncClient(timeout=20.0)
        self.api_key: str = os.getenv("SUBITO_STREAM_API_KEY", "").strip()
        self.token: str = os.getenv("SUBITO_STREAM_TOKEN", "").strip()
        self.user_id: str = os.getenv("SUBITO_USER_ID", "").strip()
        self.cookies: str = os.getenv("SUBITO_COOKIES", "").strip()

    async def close(self) -> None:
        if self._owns_client:
            await self._client.aclose()

    async def configure(self, session_data: dict[str, Any]) -> None:
        self.api_key = str(session_data.get("api_key") or self.api_key).strip()
        self.token = str(session_data.get("token") or self.token).strip()
        self.user_id = str(session_data.get("user_id") or self.user_id).strip()
        self.cookies = str(session_data.get("cookies") or self.cookies).strip()
        if self.token and not self.user_id:
            self.user_id = _decode_jwt_sub(self.token)

    async def login_with_input(self, raw_input: str) -> dict[str, Any]:
        text = raw_input.strip()
        if not text:
            raise ValueError("Credenziali mancanti.")

        if text.startswith("{"):
            payload = json.loads(text)
            if not isinstance(payload, dict):
                raise ValueError("Il payload JSON deve essere un oggetto.")
            api_key = str(payload.get("api_key") or self.api_key).strip()
            token = str(payload.get("token") or "").strip()
            user_id = str(payload.get("user_id") or _decode_jwt_sub(token)).strip()
            cookies = str(payload.get("cookies") or "").strip()
            if cookies and not token:
                return await self._exchange_cookies_for_session(cookies, api_key)
            if not token or not api_key:
                raise ValueError("Servono `api_key` e `token` (o `cookies`).")
            session = {"api_key": api_key, "token": token, "user_id": user_id, "cookies": cookies}
            await self.configure(session)
            return session

        if text.lower().startswith("cookie:") or "=" in text and "." not in text.split("=", 1)[0]:
            return await self._exchange_cookies_for_session(text, self.api_key)

        token = text.removeprefix("Bearer ").strip()
        user_id = _decode_jwt_sub(token) or self.user_id
        if not self.api_key:
            raise ValueError(
                "SUBITO_STREAM_API_KEY non configurata: passa JSON con `api_key`, `token`, `user_id`."
            )
        if not user_id:
            raise ValueError("Impossibile ricavare `user_id` dal token JWT.")
        session = {"api_key": self.api_key, "token": token, "user_id": user_id, "cookies": ""}
        await self.configure(session)
        return session

    async def _exchange_cookies_for_session(
        self, cookies: str, api_key: str
    ) -> dict[str, Any]:
        """Try exchanging Subito web cookies for a Stream Chat JWT."""
        resp = await self._client.get(
            self.subito_token_url,
            headers={
                "Cookie": cookies,
                "User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36",
                "Accept": "application/json",
            },
        )
        if resp.status_code in (401, 403):
            raise ValueError(
                f"Subito.it ha rifiutato i cookie (HTTP {resp.status_code}). "
                "Estrai `api_key` e `token` Stream Chat dal browser (o usa Playwright fallback)."
            )
        resp.raise_for_status()
        data = resp.json()
        token = str(data.get("token") or data.get("jwt") or "").strip()
        resolved_api_key = str(data.get("api_key") or data.get("apiKey") or api_key).strip()
        user_id = str(data.get("user_id") or data.get("userId") or _decode_jwt_sub(token)).strip()
        if not token or not resolved_api_key:
            raise ValueError("Risposta token Subito incompleta: mancano `token` o `api_key`.")
        session = {
            "api_key": resolved_api_key,
            "token": token,
            "user_id": user_id,
            "cookies": cookies,
        }
        await self.configure(session)
        return session

    async def logout(self) -> None:
        self.token = ""
        self.user_id = ""
        self.cookies = ""

    async def status(self) -> ConnectorStatus:
        if not (self.api_key and self.token and self.user_id):
            return ConnectorStatus(
                connected=False,
                detail="Non autenticato: invia `login` per collegare Subito.it.",
            )
        return ConnectorStatus(
            connected=True,
            account_label=self.user_id,
            detail="Stream Chat JWT configurato.",
        )

    def _stream_headers(self) -> dict[str, str]:
        return {
            "Authorization": self.token,
            "Stream-Auth-Type": "jwt",
            "Content-Type": "application/json",
        }

    async def fetch_updates(self) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        if not (self.api_key and self.token and self.user_id):
            return [], []

        payload = {
            "filter_conditions": {"members": {"$in": [self.user_id]}},
            "sort": [{"last_message_at": -1}],
            "limit": 30,
            "message_limit": 25,
            "watch": False,
            "state": True,
        }
        resp = await self._client.post(
            f"{self.stream_base_url}/channels",
            params={"api_key": self.api_key, "user_id": self.user_id},
            headers=self._stream_headers(),
            json=payload,
        )
        if resp.status_code == 429:
            raise RateLimitedError(
                "Stream Chat ha limitato le richieste (HTTP 429)",
                retry_after_s=parse_retry_after(resp),
            )
        if resp.status_code in (401, 403):
            raise SessionExpiredError(
                f"Token chat Subito.it scaduto o non valido (HTTP {resp.status_code})"
            )
        resp.raise_for_status()
        data = resp.json()
        return self.parse_channels_response(data)

    def parse_channels_response(
        self, data: dict[str, Any]
    ) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        threads: list[ExternalThread] = []
        messages: list[ExternalMessage] = []

        for item in data.get("channels", []):
            channel = item.get("channel") or {}
            cid = str(channel.get("cid") or "").strip()
            if not cid:
                ctype = str(channel.get("type") or "messaging")
                ch_id = str(channel.get("id") or "").strip()
                if not ch_id:
                    continue
                cid = f"{ctype}:{ch_id}"

            members = item.get("members") or []
            participants: list[ExternalSender] = []
            other_names: list[str] = []
            for member in members:
                user = member.get("user") or {}
                uid = str(user.get("id") or member.get("user_id") or "").strip()
                if not uid:
                    continue
                is_self = uid == self.user_id
                name = str(user.get("name") or uid).strip()
                participants.append(ExternalSender(id=uid, display_name=name, is_self=is_self))
                if not is_self:
                    other_names.append(name)

            ad_info = channel.get("ad") or {}
            ad_subject = str(
                ad_info.get("subject")
                or channel.get("ad_title")
                or channel.get("name")
                or ""
            ).strip()
            ad_url = str(ad_info.get("url") or channel.get("ad_url") or "").strip()

            peer_label = ", ".join(other_names) if other_names else "Utente Subito"
            title = f"{peer_label} — {ad_subject}" if ad_subject else peer_label

            threads.append(
                ExternalThread(
                    id=cid,
                    title=title,
                    topic=ad_url,
                    participants=participants,
                )
            )

            raw_messages = item.get("messages") or []
            for msg in raw_messages:
                msg_id = str(msg.get("id") or "").strip()
                text = str(msg.get("text") or "").strip()
                if not msg_id or not text:
                    continue
                user = msg.get("user") or {}
                sender_id = str(user.get("id") or "").strip()
                if not sender_id:
                    continue
                sender_name = str(user.get("name") or sender_id).strip()
                messages.append(
                    ExternalMessage(
                        id=msg_id,
                        thread_id=cid,
                        sender=ExternalSender(
                            id=sender_id,
                            display_name=sender_name,
                            is_self=(sender_id == self.user_id),
                        ),
                        text=text,
                        timestamp_ms=_parse_iso_ms(msg.get("created_at")),
                    )
                )

        messages.sort(key=lambda m: m.timestamp_ms)
        return threads, messages

    async def send_message(self, thread_id: str, text: str) -> str:
        if not (self.api_key and self.token and self.user_id):
            raise RuntimeError("Subito.it non autenticato.")
        if ":" in thread_id:
            channel_type, channel_id = thread_id.split(":", 1)
        else:
            channel_type, channel_id = "messaging", thread_id

        resp = await self._client.post(
            f"{self.stream_base_url}/channels/{channel_type}/{channel_id}/message",
            params={"api_key": self.api_key, "user_id": self.user_id},
            headers=self._stream_headers(),
            json={"message": {"text": text}},
        )
        resp.raise_for_status()
        data = resp.json()
        return str((data.get("message") or {}).get("id") or "")
