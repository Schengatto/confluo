"""Read-only IMAP access to the INBOX of one account (one short-lived connection)."""

import imaplib
import re
import ssl
from datetime import date
from typing import Any, Callable

from ..base import ConnectorError, SessionExpiredError
from .oversized_mail import is_oversized, message_size, oversized_notice
from .settings import ALLOWED_IMAP_PORTS, MailAccount
from .xoauth2 import Xoauth2Responder

CONNECTION_TIMEOUT_SECONDS = 20
TRANSIENT_RESPONSE_MARKERS = ("[UNAVAILABLE]", "TOO MANY", "TEMPORARY")
CONTROL_CHARACTERS = re.compile(r"[\x00-\x1f\x7f]")
MAX_THREAD_MESSAGES = 50
MONTH_ABBREVIATIONS = (
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
)


def _imap_date(value: date) -> str:
    return f"{value.day:02d}-{MONTH_ABBREVIATIONS[value.month - 1]}-{value.year}"


def _is_transient_rejection(message: str) -> bool:
    upper = message.upper()
    return any(marker in upper for marker in TRANSIENT_RESPONSE_MARKERS)


def create_mailbox(factory: Callable[[MailAccount], Any], account: MailAccount) -> Any:
    """Build a mailbox, turning an invalid stored configuration into ConnectorError."""
    try:
        return factory(account)
    except ValueError as exc:
        raise ConnectorError(f"Configurazione IMAP non valida: {exc}") from exc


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
        """Connect over TLS, authenticate and select INBOX read-only.

        Raises SessionExpiredError only when the server rejects the credentials;
        connection, transient and mailbox errors raise ConnectorError.
        """
        self._connect()
        self._authenticate()
        self._select_inbox()

    def _connect(self) -> None:
        try:
            self._client = imaplib.IMAP4_SSL(
                self._account.imap_host,
                self._account.imap_port,
                ssl_context=ssl.create_default_context(),
                timeout=CONNECTION_TIMEOUT_SECONDS,
            )
        except (imaplib.IMAP4.error, OSError) as exc:
            raise ConnectorError(f"Connessione IMAP fallita: {exc}") from exc

    def _send_credentials(self) -> None:
        account = self._account
        if account.oauth is None:
            self._connected().login(account.address, account.password)
            return
        responder = Xoauth2Responder(account.address, account.oauth.access_token)
        self._connected().authenticate("XOAUTH2", responder)

    def _authenticate(self) -> None:
        try:
            self._send_credentials()
        except imaplib.IMAP4.abort as exc:
            self.close()
            raise ConnectorError(f"Connessione IMAP interrotta: {exc}") from exc
        except imaplib.IMAP4.error as exc:
            self.close()
            if _is_transient_rejection(str(exc)):
                raise ConnectorError(f"Server IMAP non disponibile: {exc}") from exc
            raise SessionExpiredError(f"Accesso IMAP rifiutato: {exc}") from exc
        except OSError as exc:
            self.close()
            raise ConnectorError(f"Connessione IMAP fallita: {exc}") from exc

    def _select_inbox(self) -> None:
        try:
            status, _ = self._connected().select("INBOX", readonly=True)
        except (imaplib.IMAP4.error, OSError) as exc:
            self.close()
            raise ConnectorError(f"Apertura INBOX fallita: {exc}") from exc
        if status != "OK":
            self.close()
            raise ConnectorError("Apertura INBOX fallita")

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
        """Raw RFC 822 bytes of one message, without setting the \\Seen flag.

        Above MAX_MESSAGE_BYTES only the headers are downloaded and a notice replaces the body.
        """
        size = message_size(self._uid_command("FETCH", str(uid), "(RFC822.SIZE)"))
        if is_oversized(size):
            return oversized_notice(self._fetch_section(uid, "BODY.PEEK[HEADER]"), size)
        return self._fetch_section(uid, "BODY.PEEK[]")

    def _fetch_section(self, uid: int, section: str) -> bytes:
        data = self._uid_command("FETCH", str(uid), f"({section})")
        for item in data:
            if isinstance(item, tuple):
                return item[1]
        raise ConnectorError(f"Messaggio email {uid} non disponibile")

    def search_thread(self, *needles: str) -> list[bytes]:
        """Raw messages whose Message-ID, References or In-Reply-To contain a needle (newest last)."""
        unsafe = [needle for needle in needles if not needle.isascii() or CONTROL_CHARACTERS.search(needle)]
        if not needles or unsafe:
            return []
        keys = [
            ("HEADER", header, _quoted(needle))
            for needle in needles
            for header in ("Message-ID", "References", "In-Reply-To")
        ]
        criteria = [token for key in keys[:-1] for token in ("OR", *key)] + list(keys[-1])
        uids = self._search(*criteria)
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
