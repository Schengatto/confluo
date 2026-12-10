"""Read-only IMAP access to the INBOX of one account (one short-lived connection)."""

import imaplib
import ssl
from datetime import date

from ..base import ConnectorError, SessionExpiredError
from .settings import ALLOWED_IMAP_PORTS, MailAccount

CONNECTION_TIMEOUT_SECONDS = 20
MAX_THREAD_MESSAGES = 50
MONTH_ABBREVIATIONS = (
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
)


def _imap_date(value: date) -> str:
    return f"{value.day:02d}-{MONTH_ABBREVIATIONS[value.month - 1]}-{value.year}"


def _quoted(value: str) -> str:
    escaped = value.replace("\\", "\\\\").replace('"', '\\"')
    return f'"{escaped}"'


class ImapMailbox:
    """INBOX opened read-only; every method is blocking."""

    def __init__(self, account: MailAccount) -> None:
        if account.imap_port not in ALLOWED_IMAP_PORTS:
            raise ValueError(f"Porta IMAP {account.imap_port} non consentita.")
        self._account = account
        self._client: imaplib.IMAP4_SSL | None = None

    def login(self) -> None:
        """Connect over TLS, authenticate and select INBOX read-only."""
        try:
            client = imaplib.IMAP4_SSL(
                self._account.imap_host,
                self._account.imap_port,
                ssl_context=ssl.create_default_context(),
                timeout=CONNECTION_TIMEOUT_SECONDS,
            )
            self._client = client
            client.login(self._account.address, self._account.password)
            client.select("INBOX", readonly=True)
        except imaplib.IMAP4.error as exc:
            self.close()
            raise SessionExpiredError(f"Accesso IMAP rifiutato: {exc}") from exc
        except OSError as exc:
            self.close()
            raise ConnectorError(f"Connessione IMAP fallita: {exc}") from exc

    def uid_validity(self) -> int:
        """UIDVALIDITY of the selected INBOX."""
        _, data = self._connected().response("UIDVALIDITY")
        try:
            return int(data[0])
        except (TypeError, ValueError, IndexError):
            raise ConnectorError("UIDVALIDITY IMAP non disponibile") from None

    def search_uids_since(self, since: date) -> list[int]:
        """UIDs of messages received on or after the given date."""
        return self._search("SINCE", _imap_date(since))

    def search_uids_after(self, last_uid: int) -> list[int]:
        """UIDs strictly greater than last_uid (IMAP `n:*` always returns the last message)."""
        found = self._search("UID", f"{last_uid + 1}:*")
        return [uid for uid in found if uid > last_uid]

    def fetch(self, uid: int) -> bytes:
        """Raw RFC 822 bytes of one message, without setting the \\Seen flag."""
        data = self._uid_command("FETCH", str(uid), "(BODY.PEEK[])")
        for item in data:
            if isinstance(item, tuple):
                return item[1]
        raise ConnectorError(f"Messaggio email {uid} non disponibile")

    def search_thread(self, root_id: str) -> list[bytes]:
        """Raw messages whose Message-ID or References contain root_id (newest last)."""
        if not root_id.isascii():
            return []
        needle = _quoted(root_id)
        uids = self._search("OR", "HEADER", "Message-ID", needle, "HEADER", "References", needle)
        return [self.fetch(uid) for uid in uids[-MAX_THREAD_MESSAGES:]]

    def close(self) -> None:
        """Log out and drop the connection, ignoring errors."""
        client, self._client = self._client, None
        if client is None:
            return
        try:
            client.logout()
        except (imaplib.IMAP4.error, OSError):
            pass

    def _connected(self) -> imaplib.IMAP4_SSL:
        if self._client is None:
            raise ConnectorError("Connessione IMAP non aperta")
        return self._client

    def _uid_command(self, command: str, *arguments: str) -> list:
        try:
            status, data = self._connected().uid(command, *arguments)
        except (imaplib.IMAP4.error, OSError) as exc:
            raise ConnectorError(f"Errore IMAP: {exc}") from exc
        if status != "OK":
            raise ConnectorError(f"Comando IMAP fallito: {status}")
        return data

    def _search(self, *criteria: str) -> list[int]:
        data = self._uid_command("SEARCH", *criteria)
        return sorted(int(token) for token in (data[0] or b"").split())
