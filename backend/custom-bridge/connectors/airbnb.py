"""Airbnb connector using web session cookies and Airbnb v3 Viaduct GraphQL endpoints."""

from __future__ import annotations

import base64
import json
import os
import re
import uuid
from datetime import datetime, timezone
from typing import Any
from urllib.parse import urlsplit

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

DEFAULT_AIRBNB_BASE_URL = "https://www.airbnb.it"
DEFAULT_AIRBNB_API_KEY = "d306zoyjsyarp7ifhu67rjxn52tv0t20"
DEFAULT_AIRBNB_USER_AGENT = (
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)

# Persisted GraphQL operations used by Airbnb Web Messaging (Niobe / Viaduct).
OP_VIADUCT_INBOX = "ViaductInboxData"
DEFAULT_INBOX_HASH = "e0849129230dd0ca7556e719936bb39872a967fb97e908fe526c67876fa75761"

OP_VIADUCT_THREAD = "ViaductGetThreadAndDataQuery"
DEFAULT_THREAD_HASH = "8cc6d3a01c8936d78b4e897b22e5013b9b8f160b80f8cee8af741c23ea090a3a"

OP_CREATE_BULK_MESSAGES = "CreateBulkMessagesMutation"
DEFAULT_SEND_HASH = "88b4ad8a7274384624e1b53b624b7ca4ae833343967f155dd27d590c42f6ac82"

_CSRF_META_RE = re.compile(
    r'<meta[^>]+name=["\']csrf-token["\'][^>]+content=["\']([^"\']+)["\']',
    re.IGNORECASE,
)
_CSRF_JSON_RE = re.compile(r'\\?"csrf_token\\?"\s*:\s*\\?"([^"\\]+)\\?"', re.IGNORECASE)
_API_KEY_META_RE = re.compile(
    r'<meta[^>]+name=["\']airbnb-api-key["\'][^>]+content=["\']([^"\']+)["\']',
    re.IGNORECASE,
)
_API_KEY_JSON_RE = re.compile(
    r'\\?"(?:api_config|apiConfig)\\?"\s*:\s*\{[^{}]*?\\?"key\\?"\s*:\s*\\?"([A-Za-z0-9_-]{12,})\\?"',
    re.IGNORECASE,
)
_API_KEY_HEADER_JSON_RE = re.compile(
    r'\\?"x-airbnb-api-key\\?"\s*:\s*\\?"([A-Za-z0-9_-]{12,})\\?"',
    re.IGNORECASE,
)


def _normalize_base_url(raw: str | None) -> str:
    value = (raw or "").strip()
    if not value:
        return DEFAULT_AIRBNB_BASE_URL
    if not value.startswith(("http://", "https://")):
        value = f"https://{value}"
    return value.rstrip("/")


def _validated_base_url(raw: str) -> str:
    """`base_url` scelto dall'utente: solo https://(www.)airbnb.<tld>."""
    return validate_portal_base_url(raw, "airbnb")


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


def _decode_relay_id(raw_id: str) -> str:
    """Decode Airbnb Relay global IDs like `Vmlld2VyOjE4NTg3ODA0` -> `18587804`."""
    value = raw_id.strip()
    if not value:
        return ""
    if value.isdigit():
        return value
    try:
        padded = value + "=" * (-len(value) % 4)
        decoded = base64.b64decode(padded.encode("ascii")).decode("utf-8")
        if ":" in decoded:
            suffix = decoded.rsplit(":", 1)[1].strip()
            if suffix:
                return suffix
    except Exception:
        pass
    return value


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


def _is_login_redirect(resp: httpx.Response) -> bool:
    final_url = str(getattr(resp, "url", "") or "").lower()
    if not final_url:
        return False
    path = urlsplit(final_url).path.lower()
    return path.startswith("/login") or path.startswith("/authenticate") or "/signin" in path


def _is_antibot_response(resp: httpx.Response) -> bool:
    final_url = str(getattr(resp, "url", "") or "").lower()
    if "/challenge" in final_url or "captcha" in final_url:
        return True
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
        for marker in (
            "arkose",
            "funcaptcha",
            "captcha",
            "datadome",
            "cloudflare",
            "access denied",
            "security check",
            "verify you are human",
        )
    )


def _graphql_has_auth_error(payload: Any) -> bool:
    if not isinstance(payload, dict):
        return False
    errors = payload.get("errors")
    if not isinstance(errors, list):
        return False
    for err in errors:
        if not isinstance(err, dict):
            continue
        msg = str(err.get("message") or "").lower()
        ext = err.get("extensions") if isinstance(err.get("extensions"), dict) else {}
        code = str(ext.get("code") or ext.get("errorType") or "").lower()
        status = ext.get("statusCode") or ext.get("httpStatusCode")
        if status in (401, 403):
            return True
        if any(tok in msg or tok in code for tok in ("unauthenticated", "unauthorized", "forbidden", "login_required")):
            return True
    return False


def _format_user_name(user: dict[str, Any], fallback: str = "") -> str:
    for key in ("smartName", "smart_name", "displayName", "display_name", "fullName", "name"):
        v = str(user.get(key) or "").strip()
        if v:
            return v
    first = str(user.get("firstName") or user.get("first_name") or "").strip()
    last = str(user.get("lastName") or user.get("last_name") or "").strip()
    full = f"{first} {last}".strip()
    if full:
        return full
    username = str(user.get("username") or user.get("login") or "").strip()
    return username or fallback


def _extract_message_text(msg: dict[str, Any]) -> str:
    for key in ("body", "message", "text", "content"):
        val = msg.get(key)
        if isinstance(val, str) and val.strip():
            return val.strip()
        if isinstance(val, dict):
            nested = str(val.get("body") or val.get("text") or "").strip()
            if nested:
                return nested
    hydrated = msg.get("hydratedContent")
    if isinstance(hydrated, dict):
        for key in ("body", "text", "content"):
            val = hydrated.get(key)
            if isinstance(val, str) and val.strip():
                return val.strip()
            if isinstance(val, dict):
                nested = str(val.get("body") or val.get("text") or "").strip()
                if nested:
                    return nested
    status = str(msg.get("status") or "").strip()
    if status:
        return f"[{status}]"
    return ""


class AirbnbConnector(BaseConnector):
    """Bridges Airbnb host/guest conversations via Airbnb web v3 Viaduct GraphQL endpoints."""

    name = "airbnb"
    display_name = "Airbnb"
    bot_localpart = "airbnbbot"
    ghost_prefix = "airbnb_"
    bridge_self_messages = True
    login_help = (
        "Accedi con il browser in-app oppure invia i cookie web Airbnb:\n"
        "- `login {\"cookies\": \"_airbed_session_id=...; _aat=...\", \"base_url\": \"https://www.airbnb.it\"}`\n"
        "- `login-cookie <Cookie header estratto dal browser>`"
    )

    def __init__(
        self,
        *,
        base_url: str | None = None,
        http_client: httpx.AsyncClient | None = None,
    ) -> None:
        self.base_url: str = _normalize_base_url(
            base_url or os.getenv("AIRBNB_BASE_URL", DEFAULT_AIRBNB_BASE_URL)
        )
        self._owns_client = http_client is None
        self._client = http_client or httpx.AsyncClient(timeout=20.0, follow_redirects=True)
        # Marcatore "ultimo aggiornamento" per thread: evita di riscaricare
        # i dettagli delle conversazioni invariate dal poll precedente.
        self._conv_markers: dict[str, str] = {}
        self.cookies: str = _normalize_cookies(os.getenv("AIRBNB_COOKIES", ""))
        self.api_key: str = os.getenv("AIRBNB_API_KEY", "").strip() or DEFAULT_AIRBNB_API_KEY
        self.csrf_token: str = os.getenv("AIRBNB_CSRF_TOKEN", "").strip()
        self.user_id: str = os.getenv("AIRBNB_USER_ID", "").strip()
        self.username: str = os.getenv("AIRBNB_USERNAME", "").strip()
        self.user_agent: str = (
            os.getenv("AIRBNB_USER_AGENT", DEFAULT_AIRBNB_USER_AGENT).strip()
            or DEFAULT_AIRBNB_USER_AGENT
        )
        self.inbox_hash: str = os.getenv("AIRBNB_INBOX_HASH", "").strip() or DEFAULT_INBOX_HASH
        self.thread_hash: str = os.getenv("AIRBNB_THREAD_HASH", "").strip() or DEFAULT_THREAD_HASH
        self.send_hash: str = os.getenv("AIRBNB_SEND_HASH", "").strip() or DEFAULT_SEND_HASH
        self._hydrate_from_cookies()
        self._sync_cookie_jar()

    def _hydrate_from_cookies(self) -> None:
        if not self.cookies:
            return
        if not self.csrf_token:
            self.csrf_token = _extract_cookie_value(self.cookies, "_csrf_token")
        if not self.user_id:
            aat = _extract_cookie_value(self.cookies, "_aat")
            if aat:
                self.user_id = _decode_jwt_sub(aat)

    def _sync_cookie_jar(self) -> None:
        """I cookie stanno nel jar del client, così sopravvivono ai redirect di httpx."""
        load_cookie_header(self._client.cookies, self.cookies, cookie_domain_for(self.base_url))

    def invalidate_thread(self, thread_id: str) -> None:
        self._conv_markers.pop(thread_id, None)

    async def close(self) -> None:
        if self._owns_client:
            await self._client.aclose()

    async def configure(self, session_data: dict[str, Any]) -> None:
        if session_data.get("base_url"):
            try:
                self.base_url = _validated_base_url(str(session_data.get("base_url")))
            except ValueError:
                self.base_url = DEFAULT_AIRBNB_BASE_URL
        if session_data.get("cookies") is not None:
            self.cookies = _normalize_cookies(str(session_data.get("cookies") or ""))
        if session_data.get("api_key"):
            self.api_key = str(session_data.get("api_key")).strip() or DEFAULT_AIRBNB_API_KEY
        if session_data.get("csrf_token") is not None:
            self.csrf_token = str(session_data.get("csrf_token") or "").strip()
        if session_data.get("user_id") is not None:
            self.user_id = str(session_data.get("user_id") or "").strip()
        if session_data.get("username") is not None:
            self.username = str(session_data.get("username") or "").strip()
        if session_data.get("user_agent"):
            self.user_agent = str(session_data.get("user_agent")).strip() or DEFAULT_AIRBNB_USER_AGENT
        if session_data.get("inbox_hash"):
            self.inbox_hash = str(session_data.get("inbox_hash")).strip() or DEFAULT_INBOX_HASH
        if session_data.get("thread_hash"):
            self.thread_hash = str(session_data.get("thread_hash")).strip() or DEFAULT_THREAD_HASH
        if session_data.get("send_hash"):
            self.send_hash = str(session_data.get("send_hash")).strip() or DEFAULT_SEND_HASH
        self._hydrate_from_cookies()
        self._conv_markers.clear()
        self._sync_cookie_jar()

    def _current_session_dict(self) -> dict[str, Any]:
        return {
            "base_url": self.base_url,
            "cookies": self.cookies,
            "api_key": self.api_key,
            "csrf_token": self.csrf_token,
            "user_id": self.user_id,
            "username": self.username,
            "user_agent": self.user_agent,
            "inbox_hash": self.inbox_hash,
            "thread_hash": self.thread_hash,
            "send_hash": self.send_hash,
        }

    def _headers(
        self,
        *,
        include_csrf: bool = False,
        is_json: bool = False,
        referer: str | None = None,
    ) -> dict[str, str]:
        headers = {
            "User-Agent": self.user_agent,
            "Accept": "application/json, text/plain, */*",
            "X-Requested-With": "XMLHttpRequest",
            "Origin": self.base_url,
            "Referer": referer or f"{self.base_url}/guest/messages",
            "x-airbnb-api-key": self.api_key or DEFAULT_AIRBNB_API_KEY,
            "x-airbnb-graphql-platform": "web",
            "x-airbnb-graphql-platform-client": "minimalist-niobe",
        }
        if is_json:
            headers["Content-Type"] = "application/json"
        if include_csrf and self.csrf_token:
            headers["x-csrf-token"] = self.csrf_token
            headers["x-airbnb-csrf-token"] = self.csrf_token
        return headers

    def _inbox_query_params(self, *, limit: int = 20, msg_limit: int = 15) -> dict[str, str]:
        variables = {
            "getParticipants": True,
            "numRequestedThreads": limit,
            "numPriorityThreads": limit,
            "getPriorityInbox": True,
            "useUserThreadTag": True,
            "originType": "USER_INBOX",
            "threadVisibility": "UNARCHIVED",
            "threadTagFilters": [],
            "priorityThreadTagFilters": [{"userThreadTagName": "priority"}],
            "query": None,
            "getLastReads": True,
            "getThreadState": True,
            "skipThreadInteractiveFields": False,
            "numRequestedMessages": msg_limit,
            "getInboxFields": True,
            "getInboxOnlyFields": True,
            "getMessageFields": True,
            "getThreadOnlyFields": True,
            "includeAiaThreadPills": True,
        }
        extensions = {
            "persistedQuery": {
                "version": 1,
                "sha256Hash": self.inbox_hash,
            }
        }
        return {
            "operationName": OP_VIADUCT_INBOX,
            "locale": "it",
            "currency": "EUR",
            "variables": json.dumps(variables, separators=(",", ":")),
            "extensions": json.dumps(extensions, separators=(",", ":")),
        }

    async def login_with_input(self, raw_input: str) -> dict[str, Any]:
        text = raw_input.strip()
        if not text:
            raise ValueError("Credenziali Airbnb mancanti.")

        session_patch: dict[str, Any] = {}
        if text.startswith("{"):
            payload = json.loads(text)
            if not isinstance(payload, dict):
                raise ValueError("Il payload JSON deve essere un oggetto.")
            cookies = _normalize_cookies(
                str(payload.get("cookies") or payload.get("cookie") or "")
            )
            if not cookies:
                raise ValueError("Servono `cookies` nel JSON.")
            raw_base = payload.get("base_url") or payload.get("domain")
            session_patch = {
                "cookies": cookies,
                "base_url": _validated_base_url(str(raw_base)) if raw_base else self.base_url,
                "api_key": str(payload.get("api_key") or self.api_key or DEFAULT_AIRBNB_API_KEY).strip(),
                "csrf_token": str(payload.get("csrf_token") or "").strip(),
                "user_id": str(payload.get("user_id") or "").strip(),
                "username": str(payload.get("username") or "").strip(),
                "user_agent": str(payload.get("user_agent") or self.user_agent).strip(),
                "inbox_hash": str(payload.get("inbox_hash") or self.inbox_hash).strip(),
                "thread_hash": str(payload.get("thread_hash") or self.thread_hash).strip(),
                "send_hash": str(payload.get("send_hash") or self.send_hash).strip(),
            }
        elif text.lower().startswith("cookie:") or "=" in text:
            cookies = _normalize_cookies(text)
            if not cookies:
                raise ValueError("Cookie Airbnb non validi.")
            session_patch = {"cookies": cookies}
        else:
            raise ValueError(
                "Formato non riconosciuto: passa `cookies` (header Cookie o JSON) estratti dal browser."
            )

        await self.configure(session_patch)
        await self._validate_and_hydrate_session()
        return self._current_session_dict()

    async def _refresh_web_tokens(self) -> None:
        """Fetch Airbnb homepage to extract `x-airbnb-api-key` and CSRF token."""
        resp = await self._client.get(
            f"{self.base_url}/",
            headers={
                "User-Agent": self.user_agent,
                "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
            },
        )
        if _is_antibot_response(resp):
            raise ValueError(
                f"Airbnb ha bloccato la richiesta anti-bot (HTTP {resp.status_code}). "
                "Aggiorna i cookie estratti dal browser."
            )
        if resp.status_code == 200:
            header_csrf = (
                resp.headers.get("x-csrf-token")
                or resp.headers.get("x-airbnb-csrf-token")
                or ""
            ).strip()
            if header_csrf:
                self.csrf_token = header_csrf
            else:
                match = _CSRF_META_RE.search(resp.text) or _CSRF_JSON_RE.search(resp.text)
                if match:
                    self.csrf_token = match.group(1).strip()

            key_match = (
                _API_KEY_META_RE.search(resp.text)
                or _API_KEY_JSON_RE.search(resp.text)
                or _API_KEY_HEADER_JSON_RE.search(resp.text)
            )
            if key_match:
                self.api_key = key_match.group(1).strip()

    async def _validate_and_hydrate_session(self) -> None:
        if not self.csrf_token or not self.api_key:
            try:
                await self._refresh_web_tokens()
            except ValueError:
                raise
            except Exception:
                pass

        resp = await self._client.get(
            f"{self.base_url}/api/v3/{OP_VIADUCT_INBOX}/{self.inbox_hash}",
            params=self._inbox_query_params(limit=1, msg_limit=1),
            headers=self._headers(),
        )
        if _is_antibot_response(resp):
            raise ValueError(
                f"Airbnb ha rifiutato la sessione per protezione anti-bot (HTTP {resp.status_code}). "
                "Estrai nuovamente i cookie completi dal browser."
            )
        if resp.status_code in (401, 403) or _is_login_redirect(resp):
            raise ValueError(
                f"Airbnb ha rifiutato i cookie (HTTP {resp.status_code}). "
                "Verifica che la sessione web sia valida e non scaduta."
            )
        resp.raise_for_status()

        data = resp.json() if resp.content else {}
        if _graphql_has_auth_error(data):
            raise ValueError(
                "Airbnb ha rifiutato la sessione (non autenticato). "
                "Accedi nuovamente dal browser in-app."
            )
        node = (data.get("data") or {}).get("node") if isinstance(data, dict) else None
        if not isinstance(node, dict) or not node.get("messagingInbox"):
            raise ValueError(
                "Sessione Airbnb non autenticata (inbox non disponibile). "
                "Accedi nuovamente dal browser in-app."
            )
        viewer_id = _decode_relay_id(str(node.get("id") or ""))
        if viewer_id and not self.user_id:
            self.user_id = viewer_id
        self._hydrate_identity_from_inbox(node.get("messagingInbox") or {})

    def _hydrate_identity_from_inbox(self, inbox: dict[str, Any]) -> None:
        for thread in self._extract_inbox_threads(inbox):
            for user in self._extract_participants(thread):
                uid = _decode_relay_id(str(user.get("id") or user.get("userId") or ""))
                if user.get("isCurrentUser") or user.get("is_current_user") or (
                    self.user_id and uid == self.user_id
                ):
                    if uid and not self.user_id:
                        self.user_id = uid
                    name = _format_user_name(user)
                    if name and not self.username:
                        self.username = name
                    return

    async def logout(self) -> None:
        self.cookies = ""
        self.api_key = DEFAULT_AIRBNB_API_KEY
        self.csrf_token = ""
        self.user_id = ""
        self.username = ""
        self.user_agent = DEFAULT_AIRBNB_USER_AGENT
        self._conv_markers.clear()
        self._client.cookies.clear()

    async def status(self) -> ConnectorStatus:
        if not self.cookies:
            return ConnectorStatus(
                connected=False,
                detail="Non autenticato: invia `login` o `login-cookie` per collegare Airbnb.",
            )
        label = self.username or self.user_id or "airbnb"
        return ConnectorStatus(
            connected=True,
            account_label=label,
            detail=f"Sessione Airbnb configurata ({self.base_url}).",
        )

    @staticmethod
    def _extract_inbox_threads(inbox: dict[str, Any]) -> list[dict[str, Any]]:
        seen: set[str] = set()
        result: list[dict[str, Any]] = []
        for bucket_key in ("priorityItems", "inboxItems"):
            bucket = inbox.get(bucket_key)
            if not isinstance(bucket, dict):
                continue
            edges = bucket.get("edges")
            if not isinstance(edges, list):
                continue
            for edge in edges:
                if not isinstance(edge, dict):
                    continue
                node = edge.get("node")
                if not isinstance(node, dict):
                    continue
                tid = str(node.get("id") or node.get("threadId") or "").strip()
                if not tid or tid in seen:
                    continue
                seen.add(tid)
                result.append(node)
        return result

    @staticmethod
    def _extract_participants(thread: dict[str, Any]) -> list[dict[str, Any]]:
        for key in ("participants", "users"):
            raw = thread.get(key)
            if isinstance(raw, list):
                return [u for u in raw if isinstance(u, dict)]
            if isinstance(raw, dict):
                edges = raw.get("edges") or raw.get("nodes")
                if isinstance(edges, list):
                    out: list[dict[str, Any]] = []
                    for item in edges:
                        if isinstance(item, dict):
                            node = item.get("node") if isinstance(item.get("node"), dict) else item
                            out.append(node)
                    return out
        return []

    @staticmethod
    def _extract_inline_messages(thread: dict[str, Any]) -> list[dict[str, Any]]:
        for key in ("messages", "posts", "latestMessages"):
            raw = thread.get(key)
            if isinstance(raw, list):
                return [m for m in raw if isinstance(m, dict)]
            if isinstance(raw, dict):
                edges = raw.get("edges") or raw.get("nodes") or raw.get("items")
                if isinstance(edges, list):
                    out: list[dict[str, Any]] = []
                    for item in edges:
                        if isinstance(item, dict):
                            node = item.get("node") if isinstance(item.get("node"), dict) else item
                            out.append(node)
                    return out
        return []

    async def fetch_updates(self) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        if not self.cookies:
            return [], []

        resp = await self._client.get(
            f"{self.base_url}/api/v3/{OP_VIADUCT_INBOX}/{self.inbox_hash}",
            params=self._inbox_query_params(limit=20, msg_limit=15),
            headers=self._headers(),
        )
        self._raise_for_poll_error(resp, "inbox")
        payload = resp.json()
        if _graphql_has_auth_error(payload):
            raise SessionExpiredError("Airbnb ha rifiutato la sessione su inbox (UNAUTHENTICATED)")

        node = (payload.get("data") or {}).get("node") if isinstance(payload, dict) else None
        if not isinstance(node, dict) or not isinstance(node.get("messagingInbox"), dict):
            raise SessionExpiredError("Airbnb inbox non disponibile (sessione scaduta)")

        viewer_id = _decode_relay_id(str(node.get("id") or ""))
        if viewer_id and not self.user_id:
            self.user_id = viewer_id

        inbox = node["messagingInbox"]
        raw_threads = self._extract_inbox_threads(inbox)
        if not self.username:
            self._hydrate_identity_from_inbox(inbox)

        threads: list[ExternalThread] = []
        messages: list[ExternalMessage] = []

        for conv in raw_threads:
            thread_id = str(conv.get("id") or conv.get("threadId") or "").strip()
            if not thread_id:
                continue

            users_by_id: dict[str, dict[str, Any]] = {}
            for u in self._extract_participants(conv):
                uid = _decode_relay_id(str(u.get("id") or u.get("userId") or ""))
                if uid:
                    users_by_id[uid] = u

            peer_id, peer_name = self._resolve_peer(conv, users_by_id)

            listing = conv.get("listing") if isinstance(conv.get("listing"), dict) else {}
            listing_name = str(
                listing.get("name")
                or conv.get("listingName")
                or conv.get("subtitle")
                or conv.get("subject")
                or ""
            ).strip()
            listing_id = _decode_relay_id(
                str(listing.get("id") or conv.get("listingId") or "")
            )
            raw_url = str(listing.get("url") or "").strip()
            if raw_url.startswith("/"):
                listing_url = f"{self.base_url}{raw_url}"
            elif raw_url:
                listing_url = raw_url
            elif listing_id:
                listing_url = f"{self.base_url}/rooms/{listing_id}"
            else:
                listing_url = ""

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

            title = f"{peer_name} — {listing_name}" if listing_name else peer_name
            threads.append(
                ExternalThread(
                    id=thread_id,
                    title=title,
                    topic=listing_url,
                    participants=participants,
                )
            )

            marker = self._conversation_marker(conv)
            if marker and self._conv_markers.get(thread_id) == marker:
                continue

            raw_messages = self._extract_inline_messages(conv)
            if not raw_messages:
                raw_messages = await self._fetch_thread_messages(thread_id)
            if marker:
                self._conv_markers[thread_id] = marker

            for msg in raw_messages:
                parsed = self._parse_message(
                    msg=msg,
                    thread_id=thread_id,
                    peer_id=peer_id,
                    peer_name=peer_name,
                    users_by_id=users_by_id,
                )
                if parsed is not None:
                    messages.append(parsed)

        messages.sort(key=lambda m: m.timestamp_ms)
        return threads, messages

    def _resolve_peer(
        self, conv: dict[str, Any], users_by_id: dict[str, dict[str, Any]]
    ) -> tuple[str, str]:
        other = conv.get("otherUser") or conv.get("other_user")
        if isinstance(other, dict):
            pid = _decode_relay_id(str(other.get("id") or other.get("userId") or ""))
            pname = _format_user_name(other, fallback=pid or "Utente Airbnb")
            return pid, pname

        for uid, user in users_by_id.items():
            if user.get("isCurrentUser") or user.get("is_current_user"):
                continue
            if self.user_id and uid == self.user_id:
                continue
            return uid, _format_user_name(user, fallback=uid or "Utente Airbnb")

        fallback_title = str(conv.get("title") or "").strip()
        return "", fallback_title or "Utente Airbnb"

    @staticmethod
    def _raise_for_poll_error(resp: httpx.Response, what: str) -> None:
        if _is_antibot_response(resp):
            raise RateLimitedError(
                f"Airbnb ha limitato o bloccato le richieste su {what} (HTTP {resp.status_code})",
                retry_after_s=parse_retry_after(resp),
            )
        if resp.status_code in (401, 403) or _is_login_redirect(resp):
            raise SessionExpiredError(
                f"Airbnb ha rifiutato la sessione su {what} (HTTP {resp.status_code})"
            )
        resp.raise_for_status()

    @classmethod
    def _conversation_marker(cls, conv: dict[str, Any]) -> str:
        """Valore che cambia quando il thread riceve nuovi messaggi."""
        for key in ("lastMessageSentAt", "last_message_sent_at", "updatedAt", "updated_at"):
            value = conv.get(key)
            if value:
                return f"{key}:{value}:{conv.get('unread', conv.get('unreadCount', ''))}"
        inline = cls._extract_inline_messages(conv)
        if inline:
            last_id = inline[-1].get("id") or inline[-1].get("uuid")
            if last_id:
                return f"last_msg:{last_id}"
        return ""

    async def _fetch_thread_messages(self, thread_id: str) -> list[dict[str, Any]]:
        variables = {
            "id": thread_id,
            "numRequestedMessages": 20,
            "getThreadState": True,
            "getParticipants": True,
            "getInboxFields": False,
            "getInboxOnlyFields": False,
            "getMessageFields": True,
            "getThreadOnlyFields": True,
        }
        extensions = {
            "persistedQuery": {
                "version": 1,
                "sha256Hash": self.thread_hash,
            }
        }
        resp = await self._client.get(
            f"{self.base_url}/api/v3/{OP_VIADUCT_THREAD}/{self.thread_hash}",
            params={
                "operationName": OP_VIADUCT_THREAD,
                "locale": "it",
                "currency": "EUR",
                "variables": json.dumps(variables, separators=(",", ":")),
                "extensions": json.dumps(extensions, separators=(",", ":")),
            },
            headers=self._headers(),
        )
        if _is_antibot_response(resp) or resp.status_code in (401, 403) or _is_login_redirect(resp):
            self._raise_for_poll_error(resp, "conversazione")
        if resp.status_code == 200:
            data = resp.json()
            if _graphql_has_auth_error(data):
                raise SessionExpiredError("Airbnb ha rifiutato la sessione su conversazione")
            thread_obj = (data.get("data") or {}).get("threadData") if isinstance(data, dict) else None
            if isinstance(thread_obj, dict):
                return self._extract_inline_messages(thread_obj)
        return []

    def _parse_message(
        self,
        *,
        msg: dict[str, Any],
        thread_id: str,
        peer_id: str,
        peer_name: str,
        users_by_id: dict[str, dict[str, Any]],
    ) -> ExternalMessage | None:
        msg_id = str(
            msg.get("id") or msg.get("uuid") or msg.get("messageId") or ""
        ).strip()

        text = _extract_message_text(msg)
        if not text:
            return None

        ts_raw = (
            msg.get("createdAt")
            or msg.get("created_at")
            or msg.get("sentAt")
            or msg.get("sent_at")
            or msg.get("timestamp")
        )
        ts_ms = _parse_timestamp_ms(ts_raw)
        if not msg_id:
            if ts_ms:
                msg_id = f"{thread_id}:{ts_ms}"
            else:
                return None

        sender_obj = (
            msg.get("sender")
            or msg.get("author")
            or msg.get("user")
            or {}
        )
        if not isinstance(sender_obj, dict):
            sender_obj = {}

        raw_sender_id = str(
            msg.get("senderId")
            or msg.get("userId")
            or msg.get("user_id")
            or sender_obj.get("id")
            or sender_obj.get("userId")
            or ""
        ).strip()
        sender_id = _decode_relay_id(raw_sender_id)
        if not sender_id:
            sender_id = peer_id or "unknown"

        if self.user_id:
            is_self = sender_id == self.user_id
        elif peer_id:
            is_self = sender_id != peer_id
        else:
            is_self = False

        if is_self:
            sender_name = self.username or "Tu"
        else:
            known_user = sender_obj or users_by_id.get(sender_id) or {}
            sender_name = _format_user_name(known_user, fallback=peer_name or sender_id)

        return ExternalMessage(
            id=msg_id,
            thread_id=thread_id,
            sender=ExternalSender(id=sender_id, display_name=sender_name, is_self=is_self),
            text=text,
            timestamp_ms=ts_ms,
        )

    async def send_message(self, thread_id: str, text: str) -> str:
        if not self.cookies:
            raise RuntimeError("Airbnb non autenticato.")
        if not self.csrf_token:
            await self._refresh_web_tokens()

        url = f"{self.base_url}/api/v3/{OP_CREATE_BULK_MESSAGES}/{self.send_hash}"
        params = {
            "operationName": OP_CREATE_BULK_MESSAGES,
            "locale": "it",
            "currency": "EUR",
        }
        client_uuid = str(uuid.uuid4())
        payload = {
            "operationName": OP_CREATE_BULK_MESSAGES,
            "variables": {
                "actAs": "PARTICIPANT",
                "businessJustification": {"feature": "USER_INBOX"},
                "originType": "USER_INBOX",
                "senderPlatform": "WEB",
                "messageThreadId": thread_id,
                "messages": [
                    {
                        "uuid": client_uuid,
                        "text": {"body": text},
                    }
                ],
            },
            "extensions": {
                "persistedQuery": {
                    "version": 1,
                    "sha256Hash": self.send_hash,
                }
            },
        }
        referer = f"{self.base_url}/guest/messages/{_decode_relay_id(thread_id)}"
        headers = self._headers(include_csrf=True, is_json=True, referer=referer)

        resp = await self._client.post(url, params=params, headers=headers, json=payload)
        if resp.status_code == 403 and not _is_antibot_response(resp):
            await self._refresh_web_tokens()
            headers = self._headers(include_csrf=True, is_json=True, referer=referer)
            resp = await self._client.post(url, params=params, headers=headers, json=payload)

        if _is_antibot_response(resp) or resp.status_code in (401, 403) or _is_login_redirect(resp):
            raise RuntimeError(
                f"Invio su Airbnb bloccato (HTTP {resp.status_code}). "
                "Aggiorna la sessione con `login-cookie`."
            )
        resp.raise_for_status()

        data = resp.json() if resp.content else {}
        if _graphql_has_auth_error(data):
            raise RuntimeError("Sessione Airbnb scaduta durante l'invio.")

        created_msgs = (
            ((data.get("data") or {}).get("createBulkMessages") or {}).get("messages")
            if isinstance(data, dict)
            else None
        )
        if isinstance(created_msgs, list) and created_msgs:
            first = created_msgs[0]
            if isinstance(first, dict):
                ext_id = str(first.get("id") or first.get("uuid") or "").strip()
                if ext_id:
                    return ext_id
        return client_uuid
