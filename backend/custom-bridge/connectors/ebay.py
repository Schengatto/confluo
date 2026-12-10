"""eBay member-to-member messaging connector via web session cookies or OAuth 2.0."""

from __future__ import annotations

import base64
from html import unescape
import json
import os
import re
import time
from typing import Any
from urllib.parse import quote, urlencode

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

EBAY_WEB_INBOX_PATH = "/cnt/ViewMessage"
EBAY_WEB_CONVERSATIONS_PATH = "/cnt/ViewMessage/ajax/getAllConversations"
EBAY_WEB_CONVERSATION_DETAIL_PATH = "/cnt/ViewMessage/ajax/conversation"
EBAY_WEB_SEND_PATH = "/cnt/ViewMessage/ajax/send_message"

_SRT_META_RE = re.compile(
    r'(?:"srt"\s*:\s*"|name=["\']srt["\'][^>]+(?:value|content)=["\']|x-ebay-csrf-token["\']?\s*[:=]\s*["\']?)([A-Za-z0-9._+/=-]{8,})',
    re.IGNORECASE,
)
_USERNAME_JSON_RE = re.compile(
    r'"(?:userName|userId|username)"\s*:\s*"([^"]+)"'
)
_HTML_STYLE_SCRIPT_RE = re.compile(r"<(?:script|style|head)[^>]*>.*?</(?:script|style|head)>", re.DOTALL | re.IGNORECASE)
_HTML_BREAK_RE = re.compile(r"<(?:br\s*/?|/p|/div|/tr|/li|/h[1-6])>", re.IGNORECASE)
_HTML_TAG_RE = re.compile(r"<[^>]+>")


def _extract_textual_display(value: Any) -> str:
    """Extracts plain text from eBay's TextualDisplay / TextSpan objects or plain strings."""
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, dict):
        spans = value.get("textSpans")
        if isinstance(spans, list):
            parts = [str(s.get("text") or "") for s in spans if isinstance(s, dict) and s.get("text")]
            joined = " ".join(p.strip() for p in parts if p.strip()).strip()
            if joined:
                return joined
        for key in ("text", "accessibilityText", "value"):
            v = value.get(key)
            if isinstance(v, str) and v.strip():
                return v.strip()
    return ""


def _html_to_plain_text(raw_html: str, *, max_chars: int = 3500) -> str:
    """Converts eBay system message HTML into compact, readable plain text."""
    text = _HTML_STYLE_SCRIPT_RE.sub(" ", raw_html)
    text = _HTML_BREAK_RE.sub("\n", text)
    text = _HTML_TAG_RE.sub(" ", text)
    text = unescape(text)
    lines = [re.sub(r"[ \t\r\f\v]+", " ", line).strip() for line in text.splitlines()]
    compact = "\n".join(line for line in lines if line)
    if len(compact) > max_chars:
        compact = compact[:max_chars].rstrip() + "…"
    return compact


def _extract_posted_time_iso(value: Any) -> str:
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, dict):
        inner = value.get("value")
        if isinstance(inner, dict) and isinstance(inner.get("value"), str):
            return inner["value"].strip()
        if isinstance(inner, str):
            return inner.strip()
    return ""


def _ajax_requires_auth(payload: Any) -> bool:
    if not isinstance(payload, dict):
        return False
    if str(payload.get("error") or "").lower() in {"auth_required", "unauthorized_access"}:
        return True
    if str(payload.get("status") or "").upper() == "REDIRECT":
        return True
    redir = (
        ((payload.get("modules") or {}).get("REDIRECT") or {})
        .get("redirect", {})
        .get("redirectUrl", "")
    )
    return "signin.ebay" in str(redir).lower()


def _is_antibot_response(resp: httpx.Response) -> bool:
    final_url = str(getattr(resp, "url", "") or "").lower()
    if "/splashui" in final_url or "captcha" in final_url:
        return True
    if resp.status_code == 429:
        return True
    if resp.status_code != 403:
        return False
    body_lower = resp.text[:2000].lower()
    return any(
        marker in body_lower
        for marker in (
            "splashui",
            "captcha",
            "security measure",
            "misura di sicurezza",
            "akamai",
            "access denied",
            "reference #",
        )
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
        self.user_agent: str = os.getenv("EBAY_USER_AGENT", "").strip() or DEFAULT_EBAY_USER_AGENT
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
        posted_iso = _extract_posted_time_iso(conv.get("messagePostedTime"))
        if posted_iso:
            return f"posted:{posted_iso}:{conv.get('unreadMessageCount', '')}"
        for key in ("lastModifiedDate", "lastMessageDate", "updatedAt", "lastUpdated"):
            value = conv.get(key)
            if value:
                return f"{key}:{value}"
        for key in ("latestMessage", "lastMessage"):
            last_msg = conv.get(key)
            if isinstance(last_msg, dict):
                msg_id = last_msg.get("messageId") or last_msg.get("id")
                created = last_msg.get("createdDate") or last_msg.get("sentDate")
                if msg_id:
                    return f"{key}:{msg_id}:{created or ''}"
        created = conv.get("createdDate")
        if created:
            return f"createdDate:{created}:{conv.get('unreadCount', '')}"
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
            "user_agent": self.user_agent,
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
        if session_data.get("user_agent"):
            self.user_agent = str(session_data["user_agent"]).strip() or DEFAULT_EBAY_USER_AGENT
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
                if data.get("user_agent"):
                    self.user_agent = str(data["user_agent"]).strip() or DEFAULT_EBAY_USER_AGENT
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
        self.user_agent = DEFAULT_EBAY_USER_AGENT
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

    def _web_headers(
        self,
        *,
        accept: str = "*/*",
        content_type: str | None = "application/json",
        include_srt: bool = False,
    ) -> dict[str, str]:
        headers = {
            "User-Agent": self.user_agent or DEFAULT_EBAY_USER_AGENT,
            "Accept": accept,
            "Origin": self.web_base_url,
            "Referer": f"{self.web_base_url}{EBAY_WEB_INBOX_PATH}",
        }
        if content_type:
            headers["Content-Type"] = content_type
        if self.csrf_token and include_srt:
            headers["srt"] = self.csrf_token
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
            f"{self.web_base_url}{EBAY_WEB_INBOX_PATH}",
            headers=self._web_headers(
                accept="text/html,application/xhtml+xml,application/json",
                content_type=None,
            ),
            follow_redirects=True,
        )
        final_url = str(getattr(resp, "url", "") or "").lower()
        if _is_antibot_response(resp):
            raise RuntimeError(
                "eBay ha bloccato la richiesta con una verifica anti-bot (Akamai/CAPTCHA). "
                "Riprova tra qualche minuto oppure usa OAuth 2.0."
            )
        if resp.status_code in (401, 403) or "signin.ebay" in final_url or "accounts.ebay" in final_url:
            raise RuntimeError("Sessione web eBay non valida o scaduta. Ripeti il login.")
        if "/n/error" in final_url or resp.status_code >= 400:
            raise RuntimeError(f"Errore verifica sessione eBay ({resp.status_code}): {resp.text[:250]}")
        self._extract_web_metadata(resp.text)

    def _parse_web_conversation_card(
        self,
        raw_conv: dict[str, Any],
    ) -> tuple[ExternalThread | None, dict[str, str]]:
        conv_id = str(
            raw_conv.get("conversationId")
            or raw_conv.get("threadId")
            or raw_conv.get("id")
            or ""
        ).strip()
        if not conv_id:
            return None, {}

        conv_type = str(raw_conv.get("conversationType") or "FROM_MEMBERS").strip()
        group_type = str(raw_conv.get("groupType") or "CORE").strip()
        title_text = _extract_textual_display(raw_conv.get("conversationTitle"))
        if not title_text:
            title_text = str(
                raw_conv.get("otherPartyUsername")
                or raw_conv.get("itemTitle")
                or conv_id
            ).strip()

        if conv_type == "FROM_EBAY":
            sender = ExternalSender(id="ebay_system", display_name="eBay", is_self=False)
            participants = [sender]
            title = f"eBay · {title_text}" if title_text and not title_text.lower().startswith("ebay") else (title_text or "eBay")
            topic = "eBay Notifica"
        else:
            peer_name = str(raw_conv.get("otherPartyUsername") or title_text or conv_id).strip()
            participants = [ExternalSender(id=peer_name, display_name=peer_name, is_self=False)]
            title = title_text or peer_name
            topic = "eBay Message"

        action_params = (raw_conv.get("action") or {}).get("params")
        if isinstance(action_params, dict) and action_params.get("conversation_id"):
            detail_params = {str(k): str(v) for k, v in action_params.items() if v is not None}
        else:
            detail_params = {
                "conversation_id": conv_id,
                "conversation_type": conv_type,
                "group_type": group_type,
                "action_type": "ACT",
            }

        return (
            ExternalThread(
                id=conv_id,
                title=title,
                topic=topic,
                participants=participants,
            ),
            detail_params,
        )

    def _parse_web_conversation_detail(
        self,
        thread: ExternalThread,
        detail_payload: dict[str, Any],
        *,
        fallback_ts_ms: int = 0,
    ) -> list[ExternalMessage]:
        modules = detail_payload.get("modules") or {}
        if not isinstance(modules, dict):
            return []

        msgs: list[ExternalMessage] = []
        peer_fallback = next((p.display_name for p in thread.participants if not p.is_self), thread.title)

        # 1. Member-to-member chat messages (MESSAGES_MODULE)
        messages_mod = modules.get("MESSAGES_MODULE") or {}
        raw_msgs = messages_mod.get("messages") if isinstance(messages_mod, dict) else None
        if isinstance(raw_msgs, list):
            for idx, msg in enumerate(raw_msgs):
                if not isinstance(msg, dict):
                    continue
                body = _extract_textual_display(msg.get("messageText")) or str(msg.get("messageBody") or "").strip()
                attachments = msg.get("attachments") or []
                if isinstance(attachments, list):
                    att_lines: list[str] = []
                    for att in attachments:
                        if not isinstance(att, dict):
                            continue
                        a_url = str(att.get("mediaUrl") or att.get("url") or att.get("URL") or "").strip()
                        a_name = str(att.get("mediaName") or att.get("name") or "allegato").strip()
                        if a_url:
                            att_lines.append(f"[{a_name}]({a_url})")
                    if att_lines:
                        body = "\n".join(part for part in (body, *att_lines) if part)
                if not body:
                    continue

                posted_iso = _extract_posted_time_iso(msg.get("messagePostedTime")) or str(
                    msg.get("createdDate") or msg.get("sentDate") or ""
                )
                ts_ms = parse_iso_ms(posted_iso) or fallback_ts_ms
                msg_id = str(msg.get("messageId") or msg.get("id") or "").strip()
                if not msg_id:
                    msg_id = f"{thread.id}:{ts_ms or idx}:{hash(body) & 0xFFFFFFFF:x}"

                alignment = str(msg.get("messageAlignment") or "").upper()
                contact_name = _extract_textual_display(msg.get("contactName"))
                sender_name = (
                    contact_name
                    or str(msg.get("senderUsername") or msg.get("senderUserName") or "").strip()
                    or (self.username if alignment == "RIGHT" else peer_fallback)
                    or "eBay"
                )
                is_self = (
                    alignment == "RIGHT"
                    or bool(msg.get("isSelf"))
                    or (bool(self.username) and sender_name.lower() == self.username.lower())
                )
                msgs.append(
                    ExternalMessage(
                        id=msg_id,
                        thread_id=thread.id,
                        sender=ExternalSender(id=sender_name, display_name=sender_name, is_self=is_self),
                        text=body,
                        timestamp_ms=ts_ms,
                    )
                )

        # 2. System notification from eBay (SYSTEM_MESSAGES_MODULE)
        sys_mod = modules.get("SYSTEM_MESSAGES_MODULE")
        if not msgs and isinstance(sys_mod, dict):
            raw_html = str(sys_mod.get("messageText") or "").strip()
            plain = _html_to_plain_text(raw_html) if raw_html else ""
            if plain:
                msgs.append(
                    ExternalMessage(
                        id=f"ebay-sys-{thread.id}",
                        thread_id=thread.id,
                        sender=ExternalSender(id="ebay_system", display_name="eBay", is_self=False),
                        text=plain,
                        timestamp_ms=fallback_ts_ms,
                    )
                )

        return msgs

    async def _web_fetch_updates(self) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        resp = await self._client.get(
            f"{self.web_base_url}{EBAY_WEB_CONVERSATIONS_PATH}",
            headers=self._web_headers(),
            params={
                "folder_id": "0",
                "conversation_type": "ALL",
                "group_type": "CORE",
                "limit": "50",
                "offset": "0",
            },
            follow_redirects=True,
        )
        final_url = str(getattr(resp, "url", "") or "").lower()
        if _is_antibot_response(resp):
            raise RateLimitedError(
                "eBay ha richiesto una verifica anti-bot (Akamai/CAPTCHA)",
                retry_after_s=parse_retry_after(resp) or 300.0,
            )
        if resp.status_code in (401, 403) or "signin.ebay" in final_url or "accounts.ebay" in final_url:
            raise SessionExpiredError("Sessione web eBay scaduta. Ripeti il login.")
        if resp.status_code >= 400:
            raise RuntimeError(f"eBay Web {resp.status_code}: {resp.text[:250]}")

        payload = resp.json() if resp.content else {}
        if _ajax_requires_auth(payload):
            raise SessionExpiredError("Sessione web eBay scaduta. Ripeti il login.")
        if payload.get("userName") and not self.username:
            self.username = str(payload["userName"]).strip()

        conv_mod = ((payload.get("modules") or {}).get("CONVERSATIONS_MODULE")) or {}
        raw_convs = list(conv_mod.get("conversations") or [])

        threads: list[ExternalThread] = []
        messages: list[ExternalMessage] = []
        for raw in raw_convs:
            if not isinstance(raw, dict):
                continue
            thread, detail_params = self._parse_web_conversation_card(raw)
            if not thread:
                continue
            threads.append(thread)

            marker = self._conversation_marker(raw)
            if marker and self._conv_markers.get(thread.id) == marker:
                continue

            detail_resp = await self._client.get(
                f"{self.web_base_url}{EBAY_WEB_CONVERSATION_DETAIL_PATH}",
                headers=self._web_headers(),
                params=detail_params,
                follow_redirects=True,
            )
            detail_final = str(getattr(detail_resp, "url", "") or "").lower()
            if _is_antibot_response(detail_resp):
                raise RateLimitedError(
                    "eBay ha limitato le richieste (anti-bot/429)",
                    retry_after_s=parse_retry_after(detail_resp) or 300.0,
                )
            if detail_resp.status_code in (401, 403) or "signin.ebay" in detail_final:
                raise SessionExpiredError("Sessione web eBay scaduta. Ripeti il login.")
            if detail_resp.status_code == 200 and detail_resp.content:
                detail_data = detail_resp.json()
                if _ajax_requires_auth(detail_data):
                    raise SessionExpiredError("Sessione web eBay scaduta. Ripeti il login.")
                fallback_ts = parse_iso_ms(_extract_posted_time_iso(raw.get("messagePostedTime")))
                thread_msgs = self._parse_web_conversation_detail(
                    thread,
                    detail_data,
                    fallback_ts_ms=fallback_ts,
                )
                messages.extend(thread_msgs)
            if marker:
                self._conv_markers[thread.id] = marker

        messages.sort(key=lambda m: m.timestamp_ms)
        return threads, messages

    async def _web_send_message(self, thread_id: str, text: str) -> str:
        if not self.csrf_token:
            await self._validate_web_session()
        body: dict[str, Any] = {
            "groupType": "CORE",
            "messageText": text,
            "sendCopyToEmail": False,
            "conversationId": thread_id,
        }
        resp = await self._client.post(
            f"{self.web_base_url}{EBAY_WEB_SEND_PATH}",
            headers=self._web_headers(include_srt=True),
            json=body,
            follow_redirects=True,
        )
        if _is_antibot_response(resp):
            raise RuntimeError("eBay ha bloccato l'invio con una verifica anti-bot.")
        if resp.status_code in (401, 403):
            raise RuntimeError("Sessione web eBay scaduta durante l'invio. Ripeti il login.")
        if resp.status_code >= 400:
            raise RuntimeError(f"eBay Web send {resp.status_code}: {resp.text[:250]}")
        payload = resp.json() if resp.content else {}
        if _ajax_requires_auth(payload):
            raise RuntimeError("Sessione web eBay scaduta durante l'invio. Ripeti il login.")
        if str(payload.get("status") or "").upper() == "FAILURE":
            raise RuntimeError(f"eBay Web send fallito: {str(payload)[:250]}")
        frag_msgs = (
            ((payload.get("moduleFragments") or {}).get("MessagesModuleFragment") or {})
            .get("messages")
            or []
        )
        if frag_msgs and isinstance(frag_msgs[0], dict):
            msg_id = str(frag_msgs[0].get("messageId") or frag_msgs[0].get("id") or "").strip()
            if msg_id:
                return msg_id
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

            peer_usernames: set[str] = set()
            seen_participants: set[str] = set()
            participants: list[ExternalSender] = []

            def _add_participant(uname: str) -> None:
                clean = uname.strip()
                if not clean:
                    return
                key = clean.lower()
                if key in seen_participants:
                    return
                seen_participants.add(key)
                is_self = bool(self.username and key == self.username.lower())
                if not is_self:
                    peer_usernames.add(key)
                participants.append(
                    ExternalSender(id=clean, display_name=clean, is_self=is_self)
                )

            for p in conv.get("participants") or []:
                if isinstance(p, dict):
                    _add_participant(str(p.get("username") or p.get("userName") or ""))

            latest_msg = conv.get("latestMessage")
            if isinstance(latest_msg, dict):
                _add_participant(str(latest_msg.get("senderUsername") or latest_msg.get("senderUserName") or ""))
                _add_participant(str(latest_msg.get("recipientUsername") or latest_msg.get("recipientUserName") or ""))

            ref = conv.get("reference") if isinstance(conv.get("reference"), dict) else {}
            ref_type = str(conv.get("referenceType") or ref.get("referenceType") or "").strip()
            ref_id = str(conv.get("referenceId") or ref.get("referenceId") or "").strip()
            conv_title = str(conv.get("conversationTitle") or "").strip()

            marker = self._conversation_marker(conv)
            raw_messages: list[dict[str, Any]] = []
            if not (marker and self._conv_markers.get(conv_id) == marker):
                detail = await self._request(
                    "GET",
                    f"/commerce/message/v1/conversation/{quote(conv_id, safe='')}",
                    params={"conversation_type": "FROM_MEMBERS", "limit": "50"},
                )
                if marker:
                    self._conv_markers[conv_id] = marker
                if not conv_title:
                    conv_title = str(detail.get("conversationTitle") or "").strip()
                raw_messages = list(detail.get("messages") or [])

            for msg in raw_messages:
                msg_id = str(msg.get("messageId") or "").strip()
                body = str(msg.get("messageBody") or msg.get("messageText") or "").strip()
                media_lines: list[str] = []
                for media in msg.get("messageMedia") or []:
                    if not isinstance(media, dict):
                        continue
                    m_url = str(media.get("mediaUrl") or "").strip()
                    m_name = str(media.get("mediaName") or media.get("mediaType") or "allegato").strip()
                    if m_url:
                        media_lines.append(f"[{m_name}]({m_url})")
                if media_lines:
                    body = "\n".join([part for part in (body, *media_lines) if part])
                if not msg_id or not body:
                    continue

                sender_obj = msg.get("sender") if isinstance(msg.get("sender"), dict) else {}
                sender_username = str(
                    msg.get("senderUsername")
                    or msg.get("senderUserName")
                    or sender_obj.get("username")
                    or ""
                ).strip()
                recipient_obj = msg.get("recipient") if isinstance(msg.get("recipient"), dict) else {}
                recipient_username = str(
                    msg.get("recipientUsername")
                    or msg.get("recipientUserName")
                    or recipient_obj.get("username")
                    or ""
                ).strip()
                if not sender_username:
                    continue

                _add_participant(sender_username)
                if recipient_username:
                    _add_participant(recipient_username)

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
                        timestamp_ms=parse_iso_ms(msg.get("createdDate") or msg.get("sentDate")),
                    )
                )

            peer_names = [p.display_name for p in participants if not p.is_self]
            title_base = ", ".join(peer_names) if peer_names else (conv_title or conv_id)
            if conv_title and conv_title.lower() != title_base.lower() and title_base.lower() not in conv_title.lower():
                title = f"{title_base} · {conv_title}"
            elif ref_id and ref_id not in title_base:
                title = f"{title_base} · #{ref_id}"
            else:
                title = title_base
            topic = f"eBay {ref_type.lower()} {ref_id}".strip() if ref_id else "eBay Message"

            threads.append(
                ExternalThread(
                    id=conv_id,
                    title=title,
                    topic=topic,
                    participants=participants,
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
