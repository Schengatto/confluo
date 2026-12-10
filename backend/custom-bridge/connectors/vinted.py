"""Vinted connector using internal web v2 inbox/conversation endpoints."""

from __future__ import annotations

import base64
import json
import os
import re
from datetime import datetime, timezone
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
    cookie_domain_for,
    load_cookie_header,
    parse_retry_after,
    validate_portal_base_url,
)

DEFAULT_VINTED_BASE_URL = "https://www.vinted.it"
DEFAULT_VINTED_USER_AGENT = (
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)

_CSRF_META_RE = re.compile(
    r'<meta[^>]+name=["\']csrf-token["\'][^>]+content=["\']([^"\']+)["\']',
    re.IGNORECASE,
)
_CSRF_JSON_RE = re.compile(r'\\?"CSRF_TOKEN\\?"\s*:\s*\\?"([^"\\]+)\\?"')


def _normalize_base_url(raw: str | None) -> str:
    value = (raw or "").strip()
    if not value:
        return DEFAULT_VINTED_BASE_URL
    if not value.startswith(("http://", "https://")):
        value = f"https://{value}"
    return value.rstrip("/")


def _validated_base_url(raw: str) -> str:
    """`base_url` scelto dall'utente: solo https://(www.)vinted.<tld>."""
    return validate_portal_base_url(raw, "vinted")


def _normalize_cookies(raw: str) -> str:
    cleaned = raw.strip()
    if cleaned.lower().startswith("cookie:"):
        cleaned = cleaned[len("cookie:") :].strip()
    return cleaned


def _extract_cookie_value(cookie_header: str, name: str) -> str:
    for part in cookie_header.split(";"):
        if "=" not in part:
            continue
        key, val = part.split("=", 1)
        if key.strip() == name:
            return val.strip()
    return ""


def _decode_jwt_sub(token: str) -> str:
    parts = token.split(".")
    if len(parts) < 2:
        return ""
    payload = parts[1]
    payload += "=" * (-len(payload) % 4)
    try:
        decoded = json.loads(base64.urlsafe_b64decode(payload.encode("ascii")))
        return str(decoded.get("sub") or decoded.get("user_id") or "").strip()
    except Exception:
        return ""


def _parse_timestamp_ms(value: Any) -> int:
    if value is None:
        return 0
    if isinstance(value, (int, float)):
        num = int(value)
        return num * 1000 if num < 10_000_000_000 else num
    if isinstance(value, str):
        raw = value.strip()
        if not raw:
            return 0
        if raw.isdigit():
            return _parse_timestamp_ms(int(raw))
        try:
            dt = datetime.fromisoformat(raw.replace("Z", "+00:00"))
            return int(dt.astimezone(timezone.utc).timestamp() * 1000)
        except ValueError:
            return 0
    return 0


def _is_antibot_response(resp: httpx.Response) -> bool:
    if resp.status_code == 429:
        return True
    if resp.status_code != 403:
        return False
    headers_lower = {k.lower(): v.lower() for k, v in resp.headers.items()}
    if "x-datadome" in headers_lower or "cf-mitigated" in headers_lower:
        return True
    body_lower = resp.text[:2000].lower()
    return any(
        marker in body_lower
        for marker in ("datadome", "captcha-delivery", "cloudflare", "attention required")
    )


class VintedConnector(BaseConnector):
    """Bridges Vinted buyer/seller conversations via Vinted web v2 endpoints."""

    name = "vinted"
    display_name = "Vinted"
    bot_localpart = "vintedbot"
    ghost_prefix = "vinted_"
    bridge_self_messages = True
    login_help = (
        "Invia le credenziali Vinted estratte dal browser con uno di questi formati:\n"
        "- `login {\"cookies\": \"access_token_web=...; _vinted_fr_session=...\", \"base_url\": \"https://www.vinted.it\"}`\n"
        "- `login-cookie <Cookie header estratto dal browser>`\n"
        "- `login <access_token_web>`"
    )

    def __init__(
        self,
        *,
        base_url: str | None = None,
        http_client: httpx.AsyncClient | None = None,
    ) -> None:
        self.base_url: str = _normalize_base_url(
            base_url or os.getenv("VINTED_BASE_URL", DEFAULT_VINTED_BASE_URL)
        )
        self._owns_client = http_client is None
        self._client = http_client or httpx.AsyncClient(timeout=20.0, follow_redirects=True)
        # Marcatore "ultimo aggiornamento" per conversazione: evita di riscaricare
        # le conversazioni che non sono cambiate dal poll precedente.
        self._conv_markers: dict[str, str] = {}
        self._session_dirty: bool = False
        self.cookies: str = _normalize_cookies(os.getenv("VINTED_COOKIES", ""))
        self.csrf_token: str = os.getenv("VINTED_CSRF_TOKEN", "").strip()
        self.user_id: str = os.getenv("VINTED_USER_ID", "").strip()
        self.username: str = os.getenv("VINTED_USERNAME", "").strip()
        self.user_agent: str = (
            os.getenv("VINTED_USER_AGENT", DEFAULT_VINTED_USER_AGENT).strip()
            or DEFAULT_VINTED_USER_AGENT
        )
        if not self.user_id and self.cookies:
            self.user_id = _decode_jwt_sub(_extract_cookie_value(self.cookies, "access_token_web"))
        self._sync_cookie_jar()

    def _sync_cookie_jar(self) -> None:
        """I cookie stanno nel jar del client, così sopravvivono ai redirect di httpx."""
        load_cookie_header(self._client.cookies, self.cookies, cookie_domain_for(self.base_url))

    def invalidate_thread(self, thread_id: str) -> None:
        self._conv_markers.pop(thread_id, None)

    def consume_updated_session(self) -> dict[str, Any] | None:
        if not self._session_dirty:
            return None
        self._session_dirty = False
        return self._current_session_dict()

    def _export_cookies_from_jar(self) -> str:
        merged: dict[str, str] = {}
        for part in self.cookies.split(";"):
            if "=" not in part:
                continue
            k, v = part.split("=", 1)
            key = k.strip()
            if key:
                merged[key] = v.strip()
        for cookie in self._client.cookies.jar:
            if cookie.name:
                merged[cookie.name] = cookie.value or ""
        return "; ".join(f"{k}={v}" for k, v in merged.items())

    async def _try_refresh_session(self) -> bool:
        """Prova a rinnovare `access_token_web` usando `refresh_token_web` nel cookie jar."""
        if not _extract_cookie_value(self.cookies, "refresh_token_web"):
            return False
        old_access = _extract_cookie_value(self.cookies, "access_token_web")
        refreshed = False
        try:
            resp = await self._client.post(
                f"{self.base_url}/web/api/auth/refresh",
                headers=self._headers(include_csrf=True),
            )
            if resp.status_code in (200, 204):
                updated = self._export_cookies_from_jar()
                new_access = _extract_cookie_value(updated, "access_token_web")
                if new_access and new_access != old_access:
                    self.cookies = updated
                    self._session_dirty = True
                    refreshed = True
        except Exception:
            pass
        if not refreshed:
            try:
                await self._refresh_csrf_token()
                updated = self._export_cookies_from_jar()
                new_access = _extract_cookie_value(updated, "access_token_web")
                if new_access and new_access != old_access:
                    self.cookies = updated
                    self._session_dirty = True
                    refreshed = True
            except Exception:
                pass
        if refreshed and not self.user_id:
            self.user_id = _decode_jwt_sub(_extract_cookie_value(self.cookies, "access_token_web"))
        return refreshed

    async def close(self) -> None:
        if self._owns_client:
            await self._client.aclose()

    async def configure(self, session_data: dict[str, Any]) -> None:
        if session_data.get("base_url"):
            try:
                self.base_url = _validated_base_url(str(session_data.get("base_url")))
            except ValueError:
                self.base_url = DEFAULT_VINTED_BASE_URL
        if session_data.get("cookies") is not None:
            self.cookies = _normalize_cookies(str(session_data.get("cookies") or ""))
        if session_data.get("csrf_token") is not None:
            self.csrf_token = str(session_data.get("csrf_token") or "").strip()
        if session_data.get("user_id") is not None:
            self.user_id = str(session_data.get("user_id") or "").strip()
        if session_data.get("username") is not None:
            self.username = str(session_data.get("username") or "").strip()
        if session_data.get("user_agent"):
            self.user_agent = str(session_data.get("user_agent")).strip()
        if not self.user_id and self.cookies:
            self.user_id = _decode_jwt_sub(_extract_cookie_value(self.cookies, "access_token_web"))
        self._conv_markers.clear()
        self._sync_cookie_jar()

    def _current_session_dict(self) -> dict[str, Any]:
        return {
            "base_url": self.base_url,
            "cookies": self.cookies,
            "csrf_token": self.csrf_token,
            "user_id": self.user_id,
            "username": self.username,
            "user_agent": self.user_agent,
        }

    def _headers(self, *, include_csrf: bool = False, is_json: bool = False) -> dict[str, str]:
        headers = {
            "User-Agent": self.user_agent,
            "Accept": "application/json, text/plain, */*",
            "X-Requested-With": "XMLHttpRequest",
            "Origin": self.base_url,
            "Referer": f"{self.base_url}/inbox",
        }
        if is_json:
            headers["Content-Type"] = "application/json"
        if include_csrf and self.csrf_token:
            headers["x-csrf-token"] = self.csrf_token
        return headers

    async def login_with_input(self, raw_input: str) -> dict[str, Any]:
        text = raw_input.strip()
        if not text:
            raise ValueError("Credenziali Vinted mancanti.")

        session_patch: dict[str, Any] = {}
        if text.startswith("{"):
            payload = json.loads(text)
            if not isinstance(payload, dict):
                raise ValueError("Il payload JSON deve essere un oggetto.")
            cookies = _normalize_cookies(
                str(payload.get("cookies") or payload.get("cookie") or "")
            )
            access_token = str(payload.get("access_token_web") or "").strip()
            if not cookies and access_token:
                cookies = f"access_token_web={access_token}"
            if not cookies:
                raise ValueError("Servono `cookies` (o `access_token_web`) nel JSON.")
            raw_base = payload.get("base_url") or payload.get("domain")
            session_patch = {
                "cookies": cookies,
                "base_url": _validated_base_url(str(raw_base)) if raw_base else self.base_url,
                "csrf_token": str(payload.get("csrf_token") or "").strip(),
                "user_id": str(payload.get("user_id") or "").strip(),
                "username": str(payload.get("username") or "").strip(),
                "user_agent": str(payload.get("user_agent") or self.user_agent).strip(),
            }
        elif text.lower().startswith("cookie:") or "=" in text:
            cookies = _normalize_cookies(text)
            if not cookies:
                raise ValueError("Cookie Vinted non validi.")
            session_patch = {"cookies": cookies}
        else:
            token = text.removeprefix("Bearer ").strip()
            if token.count(".") < 2:
                raise ValueError(
                    "Formato non riconosciuto: passa `cookies` (header Cookie o JSON) oppure il JWT `access_token_web`."
                )
            session_patch = {"cookies": f"access_token_web={token}"}

        await self.configure(session_patch)
        await self._validate_and_hydrate_session()
        return self._current_session_dict()

    async def _refresh_csrf_token(self) -> str:
        resp = await self._client.get(
            f"{self.base_url}/",
            headers={
                "User-Agent": self.user_agent,
                "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            },
        )
        if _is_antibot_response(resp):
            raise ValueError(
                f"Vinted ha bloccato la richiesta anti-bot (HTTP {resp.status_code}). "
                "Aggiorna i cookie estratti dal browser."
            )
        if resp.status_code == 200:
            header_token = resp.headers.get("x-csrf-token", "").strip()
            if header_token:
                self.csrf_token = header_token
                return header_token
            match = _CSRF_META_RE.search(resp.text) or _CSRF_JSON_RE.search(resp.text)
            if match:
                self.csrf_token = match.group(1).strip()
                return self.csrf_token
        return self.csrf_token

    async def _validate_and_hydrate_session(self) -> None:
        resp = await self._client.get(
            f"{self.base_url}/api/v2/inbox",
            params={"page": 1, "per_page": 1},
            headers=self._headers(),
        )
        if _is_antibot_response(resp):
            raise ValueError(
                f"Vinted ha rifiutato la sessione per protezione anti-bot (HTTP {resp.status_code}). "
                "Estrai nuovamente i cookie completi dal browser (inclusi DataDome/sessione)."
            )
        if resp.status_code in (401, 403):
            raise ValueError(
                f"Vinted ha rifiutato i cookie (HTTP {resp.status_code}). "
                "Verifica che `access_token_web` sia valido e non scaduto."
            )
        resp.raise_for_status()

        if not self.csrf_token:
            try:
                await self._refresh_csrf_token()
            except Exception:
                # Non-fatal during login if inbox itself succeeded; POST send_message can retry.
                pass

    async def logout(self) -> None:
        self.cookies = ""
        self.csrf_token = ""
        self.user_id = ""
        self.username = ""
        self._conv_markers.clear()
        self._client.cookies.clear()

    async def status(self) -> ConnectorStatus:
        if not self.cookies:
            return ConnectorStatus(
                connected=False,
                detail="Non autenticato: invia `login` o `login-cookie` per collegare Vinted.",
            )
        label = self.username or self.user_id or "vinted"
        return ConnectorStatus(
            connected=True,
            account_label=label,
            detail=f"Sessione Vinted configurata ({self.base_url}).",
        )

    async def fetch_updates(self) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        if not self.cookies:
            return [], []

        resp = await self._client.get(
            f"{self.base_url}/api/v2/inbox",
            params={"page": 1, "per_page": 20},
            headers=self._headers(),
        )
        if resp.status_code == 401 and await self._try_refresh_session():
            resp = await self._client.get(
                f"{self.base_url}/api/v2/inbox",
                params={"page": 1, "per_page": 20},
                headers=self._headers(),
            )
        self._raise_for_poll_error(resp, "inbox")
        inbox_data = resp.json()

        conversations = inbox_data.get("conversations") or []
        threads: list[ExternalThread] = []
        messages: list[ExternalMessage] = []

        for conv in conversations:
            thread_id = str(conv.get("id") or "").strip()
            if not thread_id:
                continue

            opposite = conv.get("opposite_user") or conv.get("other_user") or {}
            peer_id = str(opposite.get("id") or "").strip()
            peer_name = str(
                opposite.get("login") or opposite.get("username") or peer_id or "Utente Vinted"
            ).strip()

            item = conv.get("item") or {}
            if not item and isinstance(conv.get("items"), list) and conv["items"]:
                item = conv["items"][0] or {}
            item_title = str(item.get("title") or "").strip()
            raw_url = str(item.get("url") or item.get("path") or "").strip()
            item_url = (
                f"{self.base_url}{raw_url}"
                if raw_url.startswith("/")
                else raw_url
            )

            participants: list[ExternalSender] = []
            if self.user_id:
                participants.append(
                    ExternalSender(
                        id=self.user_id,
                        display_name=self.username or "Tu",
                        is_self=True,
                    )
                )
            if peer_id:
                participants.append(
                    ExternalSender(id=peer_id, display_name=peer_name, is_self=False)
                )

            title = f"{peer_name} — {item_title}" if item_title else peer_name
            threads.append(
                ExternalThread(
                    id=thread_id,
                    title=title,
                    topic=item_url,
                    participants=participants,
                )
            )

            marker = self._conversation_marker(conv)
            if marker and self._conv_markers.get(thread_id) == marker:
                # Nessuna novità dal poll precedente: niente richiesta di dettaglio.
                continue
            raw_messages = await self._fetch_conversation_messages(thread_id, conv)
            if marker:
                self._conv_markers[thread_id] = marker
            for msg in raw_messages:
                parsed = self._parse_message(
                    msg=msg,
                    thread_id=thread_id,
                    peer_id=peer_id,
                    peer_name=peer_name,
                )
                if parsed is not None:
                    messages.append(parsed)

        messages.sort(key=lambda m: m.timestamp_ms)
        return threads, messages

    @staticmethod
    def _raise_for_poll_error(resp: httpx.Response, what: str) -> None:
        if _is_antibot_response(resp):
            raise RateLimitedError(
                f"Vinted ha limitato o bloccato le richieste su {what} (HTTP {resp.status_code})",
                retry_after_s=parse_retry_after(resp),
            )
        if resp.status_code in (401, 403):
            raise SessionExpiredError(
                f"Vinted ha rifiutato la sessione su {what} (HTTP {resp.status_code})"
            )
        resp.raise_for_status()

    @staticmethod
    def _conversation_marker(conv: dict[str, Any]) -> str:
        """Valore che cambia quando la conversazione riceve nuovi messaggi."""
        for key in ("updated_at_ts", "updated_at", "last_message_at"):
            value = conv.get(key)
            if value:
                return f"{key}:{value}"
        last_msg = conv.get("last_message")
        if isinstance(last_msg, dict) and last_msg.get("id"):
            return f"last_message:{last_msg['id']}"
        return ""

    async def _fetch_conversation_messages(
        self, thread_id: str, fallback_conv: dict[str, Any]
    ) -> list[dict[str, Any]]:
        resp = await self._client.get(
            f"{self.base_url}/api/v2/conversations/{thread_id}",
            headers=self._headers(),
        )
        if _is_antibot_response(resp) or resp.status_code in (401, 403):
            self._raise_for_poll_error(resp, "conversazione")
        if resp.status_code == 200:
            data = resp.json()
            conv_obj = data.get("conversation") or data
            msgs = conv_obj.get("messages")
            if isinstance(msgs, list):
                return msgs

        fallback_msgs = fallback_conv.get("messages")
        if isinstance(fallback_msgs, list):
            return fallback_msgs
        last_msg = fallback_conv.get("last_message")
        if isinstance(last_msg, dict) and last_msg:
            return [last_msg]
        return []

    def _parse_message(
        self,
        *,
        msg: dict[str, Any],
        thread_id: str,
        peer_id: str,
        peer_name: str,
    ) -> ExternalMessage | None:
        entity = msg.get("entity") if isinstance(msg.get("entity"), dict) else {}
        entity_type = str(msg.get("entity_type") or "").strip()
        msg_id = str(
            msg.get("id")
            or entity.get("id")
            or entity.get("offer_request_id")
            or ""
        ).strip()

        text = str(msg.get("body") or entity.get("body") or "").strip()
        if not text:
            entity_title = str(entity.get("title") or entity.get("status_title") or "").strip()
            entity_subtitle = str(entity.get("subtitle") or "").strip()
            entity_price = str(entity.get("price_label") or entity.get("price") or "").strip()
            if entity_title and entity_price:
                text = f"[{entity_title}: {entity_price}]"
            elif entity_title and entity_subtitle:
                text = f"[{entity_title}] {entity_subtitle}"
            elif entity_title:
                text = f"[{entity_title}]"
        if not text:
            return None

        ts_raw = msg.get("created_at_ts") or msg.get("created_at") or msg.get("updated_at_ts")
        ts_ms = _parse_timestamp_ms(ts_raw)
        if not msg_id:
            if entity_type and ts_ms:
                msg_id = f"{thread_id}:{entity_type}:{ts_ms}"
            else:
                return None

        user = msg.get("user") if isinstance(msg.get("user"), dict) else {}
        sender_id = str(
            msg.get("user_id")
            or entity.get("user_id")
            or user.get("id")
            or ""
        ).strip()
        if not sender_id:
            sender_id = peer_id or "unknown"

        if self.user_id:
            is_self = sender_id == self.user_id
        elif peer_id:
            is_self = sender_id != peer_id
        else:
            is_self = False

        sender_name = (
            self.username or "Tu"
            if is_self
            else str(user.get("login") or user.get("username") or peer_name or sender_id).strip()
        )
        return ExternalMessage(
            id=msg_id,
            thread_id=thread_id,
            sender=ExternalSender(id=sender_id, display_name=sender_name, is_self=is_self),
            text=text,
            timestamp_ms=ts_ms,
        )

    async def send_message(self, thread_id: str, text: str) -> str:
        if not self.cookies:
            raise RuntimeError("Vinted non autenticato.")
        if not self.csrf_token:
            await self._refresh_csrf_token()

        url = f"{self.base_url}/api/v2/conversations/{thread_id}/replies"
        payload = {"reply": {"body": text, "photo_temp_uuids": None}}
        headers = self._headers(include_csrf=True, is_json=True)
        headers["Referer"] = f"{self.base_url}/inbox/{thread_id}"
        resp = await self._client.post(
            url,
            headers=headers,
            json=payload,
        )
        if resp.status_code == 401 and await self._try_refresh_session():
            headers = self._headers(include_csrf=True, is_json=True)
            headers["Referer"] = f"{self.base_url}/inbox/{thread_id}"
            resp = await self._client.post(
                url,
                headers=headers,
                json=payload,
            )
        if resp.status_code == 403 and not _is_antibot_response(resp):
            await self._refresh_csrf_token()
            headers = self._headers(include_csrf=True, is_json=True)
            headers["Referer"] = f"{self.base_url}/inbox/{thread_id}"
            resp = await self._client.post(
                url,
                headers=headers,
                json=payload,
            )

        if _is_antibot_response(resp) or resp.status_code in (401, 403):
            raise RuntimeError(
                f"Invio su Vinted bloccato (HTTP {resp.status_code}). "
                "Aggiorna la sessione con `login-cookie`."
            )
        resp.raise_for_status()
        data = resp.json()
        msg_obj = data.get("msg") or data.get("reply") or data.get("message") or data
        entity_obj = msg_obj.get("entity") if isinstance(msg_obj.get("entity"), dict) else {}
        ext_id = str(msg_obj.get("id") or entity_obj.get("id") or "").strip()
        if not ext_id:
            # Alcune risposte di /replies non restituiscono l'id del messaggio creato:
            # lo recuperiamo dalla conversazione per evitare che il poll successivo lo duplichi.
            try:
                raw_msgs = await self._fetch_conversation_messages(thread_id, {})
                for raw in reversed(raw_msgs):
                    parsed = self._parse_message(
                        msg=raw, thread_id=thread_id, peer_id="", peer_name=""
                    )
                    if parsed and parsed.sender.is_self and parsed.text == text.strip():
                        ext_id = parsed.id
                        break
            except Exception:
                pass
        return ext_id
