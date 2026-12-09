"""Base interface for custom third-party chat portal connectors."""

from __future__ import annotations

from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from datetime import datetime, timezone
import re
from typing import Any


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

    async def close(self) -> None:
        """Release any underlying HTTP/WebSocket resources."""
        return None
