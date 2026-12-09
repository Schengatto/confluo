"""eBay member-to-member messaging connector using eBay OAuth 2.0 and Message API."""

from __future__ import annotations

import base64
import json
import os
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
    parse_iso_ms,
)

EBAY_PROD_API_BASE = "https://api.ebay.com"
EBAY_SANDBOX_API_BASE = "https://api.sandbox.ebay.com"
EBAY_PROD_AUTH_BASE = "https://auth.ebay.com"
EBAY_SANDBOX_AUTH_BASE = "https://auth.sandbox.ebay.com"
EBAY_MESSAGE_SCOPE = "https://api.ebay.com/oauth/api_scope/commerce.message"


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

        self.access_token: str = os.getenv("EBAY_ACCESS_TOKEN", "").strip()
        self.refresh_token: str = os.getenv("EBAY_REFRESH_TOKEN", "").strip()
        self.client_id: str = os.getenv("EBAY_CLIENT_ID", "").strip()
        self.client_secret: str = os.getenv("EBAY_CLIENT_SECRET", "").strip()
        self.redirect_uri: str = os.getenv("EBAY_REDIRECT_URI", "").strip()
        self.username: str = os.getenv("EBAY_USERNAME", "").strip()
        self.sandbox: bool = sandbox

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
            f"Apri questo link per autorizzare eBay:\n{auth_url}\n\n"
            if auth_url
            else "Configura `EBAY_CLIENT_ID`, `EBAY_CLIENT_SECRET` e `EBAY_REDIRECT_URI` sul server per il login in-app.\n\n"
        )
        return (
            f"{oauth_section}"
            "Invia le credenziali OAuth 2.0 eBay (scope `commerce.message`) con uno di questi formati:\n"
            "- `login {\"code\": \"<auth_code>\", \"redirect_uri\": \"<RuName>\"}`\n"
            "- `login {\"access_token\": \"...\", \"refresh_token\": \"...\", "
            "\"client_id\": \"...\", \"client_secret\": \"...\", \"username\": \"...\"}`\n"
            "- `login <access_token>` (se EBAY_USERNAME / EBAY_CLIENT_ID sono configurati nel server)"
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
        else:
            self.access_token = text

        if not self.access_token:
            raise ValueError("access_token eBay mancante (o code/refresh_token non validi).")

        # Validate token against Message API
        await self._request("GET", "/commerce/message/v1/conversation", params={"conversation_type": "FROM_MEMBERS", "limit": "1"})
        return self._session_payload()

    async def logout(self) -> None:
        self.access_token = ""
        self.refresh_token = ""
        self.username = ""

    async def status(self) -> ConnectorStatus:
        if not self.access_token:
            return ConnectorStatus(
                connected=False,
                detail="Nessun token OAuth eBay configurato.",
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

    async def fetch_updates(self) -> tuple[list[ExternalThread], list[ExternalMessage]]:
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

            detail = await self._request(
                "GET",
                f"/commerce/message/v1/conversation/{conv_id}",
                params={"conversation_type": "FROM_MEMBERS"},
            )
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
