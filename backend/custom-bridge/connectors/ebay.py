"""eBay member-to-member messaging connector via web session cookies or OAuth 2.0."""

from __future__ import annotations

import base64
import json
import os
import re
import time
from typing import Any
from urllib.parse import urlencode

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
    parse_iso_ms,
    parse_retry_after,
    validate_portal_base_url,
)

EBAY_PROD_API_BASE = "https://api.ebay.com"
EBAY_SANDBOX_API_BASE = "https://api.sandbox.ebay.com"
EBAY_PROD_AUTH_BASE = "https://auth.ebay.com"
EBAY_SANDBOX_AUTH_BASE = "https://auth.sandbox.ebay.com"
EBAY_MESSAGE_SCOPE = "https://api.ebay.com/oauth/api_scope/commerce.message"
DEFAULT_EBAY_WEB_BASE = "https://www.ebay.it"
DEFAULT_EBAY_USER_AGENT = (
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)

_SRT_META_RE = re.compile(
    r'(?:"srt"|name=["\']srt["\'][^>]+value=|x-ebay-csrf-token["\']?\s*[:=]\s*)["\':\s]*([A-Za-z0-9._+/=-]{8,})',
    re.IGNORECASE,
)
_USERNAME_JSON_RE = re.compile(
    r'"(?:userId|username|userName)"\s*:\s*"([^"]+)"'
)
_NEXT_DATA_RE = re.compile(
    r'<script[^>]+id=["\']__NEXT_DATA__["\'][^>]*>(.*?)</script>',
    re.DOTALL | re.IGNORECASE,
)


def _normalize_web_base(raw: str | None) -> str:
    value = (raw or "").strip()
    if not value:
        return DEFAULT_EBAY_WEB_BASE
    if not value.startswith(("http://", "https://")):
        value = f"https://{value}"
    return value.rstrip("/")


def _validated_web_base(raw: str) -> str:
    """`base_url` scelto dall'utente: solo https://(www.)ebay.<tld>."""
    return validate_portal_base_url(raw, "ebay")


def _normalize_cookies(raw: str) -> str:
    cleaned = raw.strip()
    if cleaned.lower().startswith("cookie:"):
        cleaned = cleaned[len("cookie:") :].strip()
    return cleaned


def _looks_like_cookie_header(raw: str) -> bool:
    return "=" in raw and (";" in raw or any(k in raw for k in ("s=", "nonsession=", "dp1=", "ebay=")))


def _as_bool(value: Any) -> bool:
    if isinstance(value, bool):
        return value
    return str(value or "").strip().lower() in {"1", "true", "yes", "on"}


class EbayConnector(BaseConnector):
    """Bridges eBay buyer/seller conversations via eBay Commerce Message API."""

    name = "ebay"
    display_name = "eBay"
    bot_localpart = "ebaybot"
    ghost_prefix = "ebay_"

    def __init__(
        self,
        *,
        api_base_url: str | None = None,
        http_client: httpx.AsyncClient | None = None,
    ) -> None:
        sandbox = _as_bool(os.getenv("EBAY_SANDBOX", ""))
        default_base = EBAY_SANDBOX_API_BASE if sandbox else EBAY_PROD_API_BASE
        self.api_base_url = (
            api_base_url or os.getenv("EBAY_API_BASE_URL") or default_base
        ).rstrip("/")
        self._owns_client = http_client is None
        self._client = http_client or httpx.AsyncClient(timeout=20.0)
        # Marcatore "ultimo aggiornamento" per conversazione: evita di riscaricare
        # il dettaglio delle conversazioni che non sono cambiate dal poll precedente.
        self._conv_markers: dict[str, str] = {}

        self.access_token: str = os.getenv("EBAY_ACCESS_TOKEN", "").strip()
        self.refresh_token: str = os.getenv("EBAY_REFRESH_TOKEN", "").strip()
        self.client_id: str = os.getenv("EBAY_CLIENT_ID", "").strip()
        self.client_secret: str = os.getenv("EBAY_CLIENT_SECRET", "").strip()
        self.redirect_uri: str = os.getenv("EBAY_REDIRECT_URI", "").strip()
        self.username: str = os.getenv("EBAY_USERNAME", "").strip()
        self.cookies: str = _normalize_cookies(os.getenv("EBAY_COOKIES", ""))
        self.web_base_url: str = _normalize_web_base(os.getenv("EBAY_WEB_BASE_URL"))
        self.csrf_token: str = os.getenv("EBAY_CSRF_TOKEN", "").strip()
        self.sandbox: bool = sandbox
        self._sync_cookie_jar()

    def _sync_cookie_jar(self) -> None:
        """I cookie web stanno nel jar del client, così sopravvivono ai redirect di httpx."""
        load_cookie_header(self._client.cookies, self.cookies, cookie_domain_for(self.web_base_url))

    def invalidate_thread(self, thread_id: str) -> None:
        self._conv_markers.pop(thread_id, None)

    @staticmethod
    def _conversation_marker(conv: dict[str, Any]) -> str:
        """Valore che cambia quando la conversazione riceve nuovi messaggi."""
        for key in ("lastModifiedDate", "lastMessageDate", "updatedAt", "lastUpdated"):
            value = conv.get(key)
            if value:
                return f"{key}:{value}"
        for key in ("latestMessage", "lastMessage"):
            last_msg = conv.get(key)
            if isinstance(last_msg, dict):
                msg_id = last_msg.get("messageId") or last_msg.get("id")
                if msg_id:
                    return f"{key}:{msg_id}"
        return ""

    def oauth_authorize_url(self) -> str | None:
        """Build the eBay OAuth 2.0 authorization URL when client_id and redirect_uri are configured."""
        if not self.client_id or not self.redirect_uri:
            return None
        auth_base = EBAY_SANDBOX_AUTH_BASE if self.sandbox else EBAY_PROD_AUTH_BASE
        query = urlencode(
            {
                "client_id": self.client_id,
                "response_type": "code",
                "redirect_uri": self.redirect_uri,
                "scope": EBAY_MESSAGE_SCOPE,
            }
        )
        return f"{auth_base}/oauth2/authorize?{query}"

    @property
    def login_help(self) -> str:
        auth_url = self.oauth_authorize_url()
        oauth_section = (
            f"OAuth 2.0:\n{auth_url}\n- `login {{\"code\": \"<auth_code>\", \"redirect_uri\": \"<RuName>\"}}`\n\n"
            if auth_url
            else ""
        )
        return (
            "Accedi con il browser in-app oppure invia i cookie web eBay:\n"
            "- `login {\"cookies\": \"...\", \"base_url\": \"https://www.ebay.it\"}`\n"
            "- `login-cookie <Cookie header estratto dal browser>`\n\n"
            f"{oauth_section}"
            "In alternativa (OAuth 2.0):\n"
            "- `login {\"access_token\": \"...\", \"refresh_token\": \"...\", "
            "\"client_id\": \"...\", \"client_secret\": \"...\", \"username\": \"...\"}`"
        )

    async def close(self) -> None:
        if self._owns_client:
            await self._client.aclose()

    def _session_payload(self) -> dict[str, Any]:
        return {
            "access_token": self.access_token,
            "refresh_token": self.refresh_token,
            "client_id": self.client_id,
            "client_secret": self.client_secret,
            "redirect_uri": self.redirect_uri,
            "username": self.username,
            "cookies": self.cookies,
            "web_base_url": self.web_base_url,
            "csrf_token": self.csrf_token,
            "sandbox": self.sandbox,
        }

    def _basic_auth_header(self) -> str:
        raw = f"{self.client_id}:{self.client_secret}".encode("utf-8")
        return f"Basic {base64.b64encode(raw).decode('ascii')}"

    def _auth_headers(self) -> dict[str, str]:
        return {
            "Authorization": f"Bearer {self.access_token}",
            "Accept": "application/json",
            "Content-Type": "application/json",
        }

    async def configure(self, session_data: dict[str, Any]) -> None:
        self.access_token = str(session_data.get("access_token") or self.access_token).strip()
        self.refresh_token = str(session_data.get("refresh_token") or self.refresh_token).strip()
        self.client_id = str(session_data.get("client_id") or self.client_id).strip()
        self.client_secret = str(session_data.get("client_secret") or self.client_secret).strip()
        self.redirect_uri = str(session_data.get("redirect_uri") or self.redirect_uri).strip()
        self.username = str(session_data.get("username") or self.username).strip()
        if session_data.get("cookies"):
            self.cookies = _normalize_cookies(str(session_data["cookies"]))
        if session_data.get("web_base_url") or session_data.get("base_url"):
            try:
                self.web_base_url = _validated_web_base(
                    str(session_data.get("web_base_url") or session_data.get("base_url"))
                )
            except ValueError:
                self.web_base_url = DEFAULT_EBAY_WEB_BASE
        if session_data.get("csrf_token"):
            self.csrf_token = str(session_data["csrf_token"]).strip()
        self._conv_markers.clear()
        self._sync_cookie_jar()
        if "sandbox" in session_data:
            self.sandbox = _as_bool(session_data.get("sandbox"))
            if not os.getenv("EBAY_API_BASE_URL"):
                self.api_base_url = (
                    EBAY_SANDBOX_API_BASE if self.sandbox else EBAY_PROD_API_BASE
                )

    async def login_with_input(self, raw_input: str) -> dict[str, Any]:
        text = raw_input.strip()
        if not text:
            raise ValueError("Credenziali eBay vuote.")

        if text.startswith("{"):
            data = json.loads(text)
            if not isinstance(data, dict):
                raise ValueError("Il JSON delle credenziali deve essere un oggetto.")

            raw_cookies = str(data.get("cookies") or data.get("cookie") or "").strip()
            if raw_cookies:
                self.cookies = _normalize_cookies(raw_cookies)
                self.access_token = ""
                if data.get("base_url") or data.get("web_base_url"):
                    self.web_base_url = _validated_web_base(
                        str(data.get("base_url") or data.get("web_base_url"))
                    )
                self._conv_markers.clear()
                self._sync_cookie_jar()
                if data.get("csrf_token") or data.get("srt"):
                    self.csrf_token = str(data.get("csrf_token") or data.get("srt")).strip()
                if data.get("username"):
                    self.username = str(data["username"]).strip()
                await self._validate_web_session()
                return self._session_payload()

            if "sandbox" in data:
                self.sandbox = _as_bool(data.get("sandbox"))
                self.api_base_url = (
                    EBAY_SANDBOX_API_BASE if self.sandbox else EBAY_PROD_API_BASE
                )

            self.client_id = str(data.get("client_id") or self.client_id).strip()
            self.client_secret = str(data.get("client_secret") or self.client_secret).strip()
            self.username = str(data.get("username") or self.username).strip()
            self.refresh_token = str(data.get("refresh_token") or self.refresh_token).strip()
            self.access_token = str(data.get("access_token") or "").strip()

            auth_code = str(data.get("code") or "").strip()
            redirect_uri = str(
                data.get("redirect_uri") or self.redirect_uri
            ).strip()
            if redirect_uri:
                self.redirect_uri = redirect_uri
            if auth_code and not self.access_token:
                await self._exchange_auth_code(auth_code, redirect_uri)
            elif not self.access_token and self.refresh_token:
                await self._refresh_access_token()
        elif _looks_like_cookie_header(text):
            self.cookies = _normalize_cookies(text)
            self.access_token = ""
            self._conv_markers.clear()
            self._sync_cookie_jar()
            await self._validate_web_session()
            return self._session_payload()
        else:
            self.access_token = text

        if not self.access_token:
            raise ValueError("Credenziali eBay mancanti (cookie web o access_token OAuth).")

        # Validate token against Message API
        await self._request("GET", "/commerce/message/v1/conversation", params={"conversation_type": "FROM_MEMBERS", "limit": "1"})
        return self._session_payload()

    async def logout(self) -> None:
        self.access_token = ""
        self.refresh_token = ""
        self.cookies = ""
        self.csrf_token = ""
        self.username = ""
        self._conv_markers.clear()
        self._client.cookies.clear()

    async def status(self) -> ConnectorStatus:
        if self.cookies and not self.access_token:
            label = self.username or "eBay Web"
            return ConnectorStatus(
                connected=True,
                account_label=label,
                detail=f"eBay Web Session ({self.web_base_url})",
            )
        if not self.access_token:
            return ConnectorStatus(
                connected=False,
                detail="Nessuna sessione eBay configurata.",
            )
        label = self.username or "eBay OAuth"
        env_label = "Sandbox" if self.sandbox else "Production"
        return ConnectorStatus(
            connected=True,
            account_label=label,
            detail=f"eBay Message API ({env_label})",
        )

    async def _exchange_auth_code(self, code: str, redirect_uri: str) -> None:
        if not self.client_id or not self.client_secret or not redirect_uri:
            raise ValueError(
                "Per scambiare l'authorization code servono client_id, client_secret e redirect_uri."
            )
        resp = await self._client.post(
            f"{self.api_base_url}/identity/v1/oauth2/token",
            headers={
                "Authorization": self._basic_auth_header(),
                "Content-Type": "application/x-www-form-urlencoded",
            },
            data={
                "grant_type": "authorization_code",
                "code": code,
                "redirect_uri": redirect_uri,
            },
        )
        if resp.status_code >= 400:
            raise RuntimeError(
                f"Errore scambio authorization code eBay ({resp.status_code}): {resp.text[:250]}"
            )
        payload = resp.json()
        self.access_token = str(payload.get("access_token") or "").strip()
        if payload.get("refresh_token"):
            self.refresh_token = str(payload["refresh_token"]).strip()

    async def _refresh_access_token(self) -> bool:
        if not self.refresh_token or not self.client_id or not self.client_secret:
            return False
        resp = await self._client.post(
            f"{self.api_base_url}/identity/v1/oauth2/token",
            headers={
                "Authorization": self._basic_auth_header(),
                "Content-Type": "application/x-www-form-urlencoded",
            },
            data={
                "grant_type": "refresh_token",
                "refresh_token": self.refresh_token,
                "scope": EBAY_MESSAGE_SCOPE,
            },
        )
        if resp.status_code >= 400:
            return False
        payload = resp.json()
        new_token = str(payload.get("access_token") or "").strip()
        if not new_token:
            return False
        self.access_token = new_token
        if payload.get("refresh_token"):
            self.refresh_token = str(payload["refresh_token"]).strip()
        return True

    async def _request(
        self,
        method: str,
        path: str,
        *,
        params: dict[str, str] | None = None,
        json_body: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        if not self.access_token:
            raise RuntimeError("eBay non autenticato.")

        url = f"{self.api_base_url}{path}"
        resp = await self._client.request(
            method,
            url,
            headers=self._auth_headers(),
            params=params,
            json=json_body,
        )
        if resp.status_code == 401 and await self._refresh_access_token():
            resp = await self._client.request(
                method,
                url,
                headers=self._auth_headers(),
                params=params,
                json=json_body,
            )
        if resp.status_code == 429:
            raise RateLimitedError(
                "eBay API ha limitato le richieste (HTTP 429)",
                retry_after_s=parse_retry_after(resp),
            )
        if resp.status_code == 401:
            raise SessionExpiredError("Token OAuth eBay scaduto o revocato (HTTP 401)")
        if resp.status_code >= 400:
            raise RuntimeError(f"eBay API {resp.status_code}: {resp.text[:250]}")
        if not resp.content:
            return {}
        return resp.json()

    def _is_self_sender(
        self, sender_username: str, peer_usernames: set[str]
    ) -> bool:
        if self.username:
            return sender_username.lower() == self.username.lower()
        if peer_usernames:
            return sender_username.lower() not in peer_usernames
        return False

    def _web_headers(self, *, accept: str = "application/json", content_type: str | None = None) -> dict[str, str]:
        headers = {
            "User-Agent": DEFAULT_EBAY_USER_AGENT,
            "Accept": accept,
            "Origin": self.web_base_url,
            "Referer": f"{self.web_base_url}/mesg/inbox",
        }
        if content_type:
            headers["Content-Type"] = content_type
        if self.csrf_token:
            headers["X-EBAY-CSRF-TOKEN"] = self.csrf_token
        return headers

    def _extract_web_metadata(self, html: str) -> None:
        if not self.csrf_token:
            m = _SRT_META_RE.search(html)
            if m:
                self.csrf_token = m.group(1).strip()
        if not self.username:
            m = _USERNAME_JSON_RE.search(html)
            if m:
                self.username = m.group(1).strip()

    async def _validate_web_session(self) -> None:
        if not self.cookies:
            raise ValueError("Cookie eBay mancanti.")
        resp = await self._client.get(
            f"{self.web_base_url}/mesg/inbox",
            headers=self._web_headers(accept="text/html,application/xhtml+xml,application/json"),
            follow_redirects=True,
        )
        final_url = str(getattr(resp, "url", "") or "").lower()
        if resp.status_code in (401, 403) or "signin.ebay" in final_url:
            raise RuntimeError("Sessione web eBay non valida o scaduta. Ripeti il login.")
        if resp.status_code >= 400:
            raise RuntimeError(f"Errore verifica sessione eBay ({resp.status_code}): {resp.text[:250]}")
        self._extract_web_metadata(resp.text)

    def _parse_web_thread(self, raw_thread: dict[str, Any]) -> tuple[ExternalThread | None, list[ExternalMessage]]:
        thread_id = str(
            raw_thread.get("threadId")
            or raw_thread.get("conversationId")
            or raw_thread.get("id")
            or ""
        ).strip()
        if not thread_id:
            return None, []

        peer_name = str(
            raw_thread.get("otherPartyUsername")
            or raw_thread.get("peerUsername")
            or raw_thread.get("senderName")
            or ""
        ).strip()
        participants: list[ExternalSender] = []
        peer_usernames: set[str] = set()
        for p in raw_thread.get("participants") or []:
            uname = str(p.get("username") or p.get("userName") or p.get("id") or "").strip()
            if not uname:
                continue
            is_self = bool(self.username and uname.lower() == self.username.lower())
            if not is_self:
                peer_usernames.add(uname.lower())
            participants.append(ExternalSender(id=uname, display_name=uname, is_self=is_self))

        if peer_name and peer_name.lower() not in peer_usernames:
            peer_usernames.add(peer_name.lower())
            participants.append(ExternalSender(id=peer_name, display_name=peer_name, is_self=False))

        item_title = str(raw_thread.get("itemTitle") or raw_thread.get("subject") or "").strip()
        item_id = str(raw_thread.get("itemId") or "").strip()
        title_base = peer_name or ", ".join(p.display_name for p in participants if not p.is_self) or thread_id
        title = f"{title_base} · {item_title}" if item_title else title_base
        topic = f"eBay item {item_id}".strip() if item_id else "eBay Message"

        thread = ExternalThread(
            id=thread_id,
            title=title,
            topic=topic,
            participants=participants,
        )

        msgs: list[ExternalMessage] = []
        raw_msgs = raw_thread.get("messages") or []
        if not raw_msgs and raw_thread.get("lastMessage"):
            lm = raw_thread["lastMessage"]
            if isinstance(lm, dict):
                raw_msgs = [lm]

        for msg in raw_msgs:
            msg_id = str(msg.get("messageId") or msg.get("id") or "").strip()
            body = str(msg.get("messageText") or msg.get("body") or msg.get("text") or "").strip()
            if not msg_id or not body:
                continue
            sender_obj = msg.get("sender")
            if isinstance(sender_obj, dict):
                sender_username = str(sender_obj.get("username") or sender_obj.get("userName") or "").strip()
            else:
                sender_username = str(
                    msg.get("senderUsername") or msg.get("senderName") or peer_name or ""
                ).strip()
            if not sender_username:
                continue
            is_self = bool(msg.get("isSelf")) or self._is_self_sender(sender_username, peer_usernames)
            ts_ms = parse_iso_ms(msg.get("sentDate") or msg.get("createdAt") or msg.get("timestamp"))
            msgs.append(
                ExternalMessage(
                    id=msg_id,
                    thread_id=thread_id,
                    sender=ExternalSender(id=sender_username, display_name=sender_username, is_self=is_self),
                    text=body,
                    timestamp_ms=ts_ms,
                )
            )
        return thread, msgs

    async def _web_fetch_updates(self) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        resp = await self._client.get(
            f"{self.web_base_url}/mesg/api/threads",
            headers=self._web_headers(),
            params={"limit": "50"},
            follow_redirects=True,
        )
        raw_threads: list[dict[str, Any]] = []
        if resp.status_code == 429:
            raise RateLimitedError(
                "eBay ha limitato le richieste (HTTP 429)",
                retry_after_s=parse_retry_after(resp),
            )
        if resp.status_code == 200 and "application/json" in resp.headers.get("content-type", "").lower():
            payload = resp.json()
            raw_threads = list(payload.get("threads") or payload.get("conversations") or [])
        else:
            if resp.status_code in (401, 403):
                raise SessionExpiredError("Sessione web eBay scaduta (401/403). Ripeti il login.")
            inbox_resp = await self._client.get(
                f"{self.web_base_url}/mesg/inbox",
                headers=self._web_headers(accept="text/html,application/xhtml+xml,application/json"),
                follow_redirects=True,
            )
            if inbox_resp.status_code in (401, 403) or "signin.ebay" in str(getattr(inbox_resp, "url", "")).lower():
                raise SessionExpiredError("Sessione web eBay scaduta. Ripeti il login.")
            if inbox_resp.status_code >= 400:
                raise RuntimeError(f"eBay Web {inbox_resp.status_code}: {inbox_resp.text[:250]}")
            self._extract_web_metadata(inbox_resp.text)
            m = _NEXT_DATA_RE.search(inbox_resp.text)
            if m:
                next_data = json.loads(m.group(1))
                page_props = ((next_data.get("props") or {}).get("pageProps")) or {}
                raw_threads = list(page_props.get("threads") or page_props.get("conversations") or [])

        threads: list[ExternalThread] = []
        messages: list[ExternalMessage] = []
        for raw in raw_threads:
            thread, thread_msgs = self._parse_web_thread(raw)
            if not thread:
                continue
            threads.append(thread)
            marker = self._conversation_marker(raw)
            if marker and self._conv_markers.get(thread.id) == marker:
                # Nessuna novità dal poll precedente.
                continue
            if not thread_msgs:
                detail_resp = await self._client.get(
                    f"{self.web_base_url}/mesg/api/threads/{thread.id}",
                    headers=self._web_headers(),
                    follow_redirects=True,
                )
                if detail_resp.status_code in (401, 403):
                    raise SessionExpiredError("Sessione web eBay scaduta (401/403). Ripeti il login.")
                if detail_resp.status_code == 429:
                    raise RateLimitedError(
                        "eBay ha limitato le richieste (HTTP 429)",
                        retry_after_s=parse_retry_after(detail_resp),
                    )
                if detail_resp.status_code == 200:
                    detail_data = detail_resp.json()
                    _, thread_msgs = self._parse_web_thread({**raw, "messages": detail_data.get("messages") or []})
            if marker:
                self._conv_markers[thread.id] = marker
            messages.extend(thread_msgs)

        messages.sort(key=lambda m: m.timestamp_ms)
        return threads, messages

    async def _web_send_message(self, thread_id: str, text: str) -> str:
        if not self.csrf_token:
            await self._validate_web_session()
        body: dict[str, Any] = {
            "threadId": thread_id,
            "conversationId": thread_id,
            "messageText": text,
        }
        if self.csrf_token:
            body["srt"] = self.csrf_token
        resp = await self._client.post(
            f"{self.web_base_url}/mesg/api/send",
            headers=self._web_headers(content_type="application/json"),
            json=body,
            follow_redirects=True,
        )
        if resp.status_code in (401, 403):
            raise RuntimeError("Sessione web eBay scaduta durante l'invio. Ripeti il login.")
        if resp.status_code >= 400:
            raise RuntimeError(f"eBay Web send {resp.status_code}: {resp.text[:250]}")
        payload = resp.json() if resp.content else {}
        msg_id = str(payload.get("messageId") or payload.get("id") or "").strip()
        return msg_id or f"ebay-web-out-{int(time.time() * 1000)}"

    async def fetch_updates(self) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        if self.cookies and not self.access_token:
            return await self._web_fetch_updates()
        data = await self._request(
            "GET",
            "/commerce/message/v1/conversation",
            params={"conversation_type": "FROM_MEMBERS", "limit": "50"},
        )
        conversations = data.get("conversations") or []

        threads: list[ExternalThread] = []
        messages: list[ExternalMessage] = []

        for conv in conversations:
            conv_id = str(conv.get("conversationId") or "").strip()
            if not conv_id:
                continue

            raw_participants = conv.get("participants") or []
            peer_usernames: set[str] = set()
            participants: list[ExternalSender] = []
            for p in raw_participants:
                uname = str(p.get("username") or "").strip()
                if not uname:
                    continue
                is_self = bool(self.username and uname.lower() == self.username.lower())
                if not is_self:
                    peer_usernames.add(uname.lower())
                participants.append(
                    ExternalSender(id=uname, display_name=uname, is_self=is_self)
                )

            ref = conv.get("reference") or {}
            ref_type = str(ref.get("referenceType") or "").strip()
            ref_id = str(ref.get("referenceId") or "").strip()
            peer_names = [p.display_name for p in participants if not p.is_self]
            title_base = ", ".join(peer_names) if peer_names else conv_id
            title = f"{title_base} · #{ref_id}" if ref_id else title_base
            topic = f"eBay {ref_type.lower()} {ref_id}".strip() if ref_id else "eBay Message"

            threads.append(
                ExternalThread(
                    id=conv_id,
                    title=title,
                    topic=topic,
                    participants=participants,
                )
            )

            marker = self._conversation_marker(conv)
            if marker and self._conv_markers.get(conv_id) == marker:
                # Nessuna novità dal poll precedente: niente richiesta di dettaglio.
                continue
            detail = await self._request(
                "GET",
                f"/commerce/message/v1/conversation/{conv_id}",
                params={"conversation_type": "FROM_MEMBERS"},
            )
            if marker:
                self._conv_markers[conv_id] = marker
            for msg in detail.get("messages") or []:
                msg_id = str(msg.get("messageId") or "").strip()
                body = str(msg.get("messageText") or "").strip()
                if not msg_id or not body:
                    continue
                sender_obj = msg.get("sender") or {}
                sender_username = str(sender_obj.get("username") or "").strip()
                if not sender_username:
                    continue
                is_self = self._is_self_sender(sender_username, peer_usernames)
                messages.append(
                    ExternalMessage(
                        id=msg_id,
                        thread_id=conv_id,
                        sender=ExternalSender(
                            id=sender_username,
                            display_name=sender_username,
                            is_self=is_self,
                        ),
                        text=body,
                        timestamp_ms=parse_iso_ms(msg.get("sentDate")),
                    )
                )

        messages.sort(key=lambda m: m.timestamp_ms)
        return threads, messages

    async def send_message(self, thread_id: str, text: str) -> str:
        if self.cookies and not self.access_token:
            return await self._web_send_message(thread_id, text)
        payload = await self._request(
            "POST",
            "/commerce/message/v1/send_message",
            json_body={
                "conversationId": thread_id,
                "messageText": text,
            },
        )
        msg_id = str(payload.get("messageId") or "").strip()
        if msg_id:
            return msg_id
        return f"ebay-out-{int(time.time() * 1000)}"
