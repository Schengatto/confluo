"""Base interface for custom third-party chat portal connectors."""

from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from collections.abc import Awaitable, Callable
from datetime import datetime, timezone
import re
from typing import Any
from urllib.parse import urlsplit

import httpx

LoginNotifier = Callable[[str], Awaitable[None]]


def sanitize_localpart_suffix(raw_id: str) -> str:
    """Normalize an external user ID into a safe Matrix localpart suffix."""
    cleaned = re.sub(r"[^a-z0-9._=-]", "_", raw_id.strip().lower())
    return cleaned or "unknown"


def parse_iso_ms(value: str | None) -> int:
    """Parse an ISO-8601 timestamp string into UTC epoch milliseconds."""
    if not value:
        return 0
    try:
        dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
        return int(dt.astimezone(timezone.utc).timestamp() * 1000)
    except ValueError:
        return 0


class ConnectorError(RuntimeError):
    """Errore di un connettore durante il polling o l'invio."""


class SessionExpiredError(ConnectorError):
    """La sessione sul portale è scaduta o revocata: serve un nuovo login."""


class RateLimitedError(ConnectorError):
    """Il portale limita o blocca le richieste (HTTP 429, protezione anti-bot)."""

    def __init__(self, message: str, retry_after_s: float | None = None) -> None:
        super().__init__(message)
        self.retry_after_s = retry_after_s


def parse_retry_after(resp: httpx.Response) -> float | None:
    """Legge l'header Retry-After (solo in secondi) di una risposta 429/503."""
    raw = resp.headers.get("retry-after", "").strip()
    if raw.isdigit():
        return float(raw)
    return None


def validate_portal_base_url(raw: str, brand: str) -> str:
    """Accetta solo URL https dei domini ufficiali `<brand>.<tld>` (es. www.vinted.it, ebay.co.uk).

    Impedisce che un `base_url` passato al login faccia inviare cookie o richieste
    a host arbitrari (SSRF).
    """
    value = raw.strip()
    if not value.startswith(("http://", "https://")):
        value = f"https://{value}"
    parts = urlsplit(value)
    host = (parts.hostname or "").lower()
    pattern = rf"(?:www\.)?{re.escape(brand)}\.[a-z]{{2,3}}(?:\.[a-z]{{2}})?"
    if (
        parts.scheme != "https"
        or not re.fullmatch(pattern, host)
        or parts.port not in (None, 443)
        or parts.username
        or parts.password
        or parts.path not in ("", "/")
        or parts.query
    ):
        raise ValueError(
            f"`base_url` non valido: usa l'indirizzo https ufficiale di {brand} (es. https://www.{brand}.it)."
        )
    return f"https://{host}"


def cookie_domain_for(base_url: str) -> str:
    """Dominio del cookie jar per un sito: `www.vinted.it` -> `.vinted.it`."""
    host = (urlsplit(base_url).hostname or "").lower()
    if host.startswith("www."):
        host = host[len("www.") :]
    return f".{host}" if host else ""


def load_cookie_header(jar: httpx.Cookies, cookie_header: str, domain: str) -> None:
    """Carica un header `Cookie` copiato dal browser nel cookie jar del client httpx.

    Con i cookie nel jar (e non in un header `Cookie` manuale) httpx li reinvia anche
    dopo i redirect, mentre l'header manuale viene scartato al primo redirect.
    """
    jar.clear()
    for part in cookie_header.split(";"):
        if "=" not in part:
            continue
        name, value = part.split("=", 1)
        name = name.strip()
        if name:
            jar.set(name, value.strip(), domain=domain, path="/")


@dataclass(frozen=True)
class ExternalSender:
    id: str
    display_name: str
    is_self: bool = False


@dataclass(frozen=True)
class ExternalMessage:
    id: str
    thread_id: str
    sender: ExternalSender
    text: str
    timestamp_ms: int = 0


@dataclass(frozen=True)
class ExternalThread:
    id: str
    title: str
    topic: str = ""
    participants: list[ExternalSender] = field(default_factory=list)


@dataclass(frozen=True)
class ConnectorStatus:
    connected: bool
    account_label: str = ""
    detail: str = ""


class BaseConnector(ABC):
    """Abstract connector that bridges a third-party chat portal into Matrix."""

    name: str
    display_name: str
    bot_localpart: str
    ghost_prefix: str
    bridge_self_messages: bool = False
    login_help: str
    _login_notifier: LoginNotifier | None = None

    @abstractmethod
    async def configure(self, session_data: dict[str, Any]) -> None:
        """Load persisted or environment-provided session credentials."""

    @abstractmethod
    async def login_with_input(self, raw_input: str) -> dict[str, Any]:
        """Authenticate using user-supplied credentials/cookies and return session data."""

    @abstractmethod
    async def logout(self) -> None:
        """Clear active session credentials."""

    @abstractmethod
    async def status(self) -> ConnectorStatus:
        """Return current connection status."""

    @abstractmethod
    async def fetch_updates(self) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        """Fetch active threads and recent messages from the portal."""

    @abstractmethod
    async def send_message(self, thread_id: str, text: str) -> str:
        """Send a text message to an external thread and return its external message ID."""

    def invalidate_thread(self, thread_id: str) -> None:
        """Forget cached per-thread state so the next poll fetches the thread again.

        Called by the bridge when a message of the thread could not be delivered to Matrix.
        """
        return None

    def set_login_notifier(self, notifier: LoginNotifier | None) -> None:
        self._login_notifier = notifier

    async def notify_login_progress(self, text: str) -> None:
        if self._login_notifier is not None:
            await self._login_notifier(text)

    def runs_login_in_background(self, raw_input: str) -> bool:
        return False

    def consume_updated_session(self) -> dict[str, Any] | None:
        """Return updated session data to persist if the connector refreshed credentials."""
        return None

    async def close(self) -> None:
        """Release any underlying HTTP/WebSocket resources."""
        return None
