"""Email connector: reads the INBOX over IMAP and replies over SMTP."""

import asyncio
import os
from typing import Any, Callable

from ..base import (
    BaseConnector,
    ConnectorError,
    ConnectorStatus,
    ExternalMessage,
    ExternalThread,
)
from .imap_mailbox import ImapMailbox, create_mailbox
from .inbox_sync import InboxSync
from .parsing import NO_SUBJECT, parse_mail
from .settings import MailAccount, parse_login_input
from .smtp_sender import SmtpSender
from .thread_cache import ReplyTarget, latest_peer_message, reply_target_from
from .thread_ids import mails_in_thread, outgoing_id_needle

DEFAULT_LOOKBACK_DAYS = 7
DEFAULT_MAX_MESSAGES_PER_POLL = 50
FALSE_VALUES = frozenset({"0", "false", "no", "off"})


def _env_flag(name: str, default: bool) -> bool:
    raw = os.getenv(name)
    return default if raw is None else raw.strip().lower() not in FALSE_VALUES


def _env_positive_int(name: str, default: int) -> int:
    raw = os.getenv(name, "").strip()
    return int(raw) if raw.isdigit() and int(raw) > 0 else default


class EmailConnector(BaseConnector):
    """Bridges one IMAP/SMTP mailbox: one email thread is one chat."""

    name = "email"
    display_name = "Email"
    bot_localpart = "emailbot"
    ghost_prefix = "email_"
    login_help = (
        "Invia le credenziali della casella email (usa una password per app, non quella "
        "dell'account; Outlook/Microsoft 365 non e' supportato):\n"
        "- `login <email> <password per app>`\n"
        "- `login {\"email\": \"...\", \"password\": \"...\", \"imap_host\": \"...\", "
        "\"imap_port\": 993, \"smtp_host\": \"...\", \"smtp_port\": 465}` "
        "(host e porte sono opzionali; SMTP: 465 o 587)"
    )

    def __init__(
        self,
        mailbox_factory: Callable[[MailAccount], Any] = ImapMailbox,
        sender_factory: Callable[[MailAccount], Any] = SmtpSender,
    ) -> None:
        self._mailbox_factory = mailbox_factory
        self._sender_factory = sender_factory
        self._inbox = InboxSync(
            mailbox_factory,
            filter_bulk=_env_flag("EMAIL_FILTER_BULK", True),
            lookback_days=_env_positive_int("EMAIL_LOOKBACK_DAYS", DEFAULT_LOOKBACK_DAYS),
            max_messages_per_poll=_env_positive_int(
                "EMAIL_MAX_MESSAGES_PER_POLL", DEFAULT_MAX_MESSAGES_PER_POLL
            ),
        )
        self._account: MailAccount | None = None

    async def configure(self, session_data: dict[str, Any]) -> None:
        self._inbox.reset()
        try:
            self._account = MailAccount.from_session(session_data)
        except (KeyError, TypeError, ValueError):
            self._account = None

    async def login_with_input(self, raw_input: str) -> dict[str, Any]:
        account = parse_login_input(raw_input)
        await asyncio.to_thread(self._verify_credentials, account)
        self._inbox.reset()
        self._account = account
        return account.to_session()

    def _verify_credentials(self, account: MailAccount) -> None:
        mailbox = create_mailbox(self._mailbox_factory, account)
        try:
            mailbox.login()
        finally:
            mailbox.close()
        self._create_sender(account).verify_login()

    async def logout(self) -> None:
        self._account = None
        self._inbox.reset()

    async def status(self) -> ConnectorStatus:
        if self._account is None:
            return ConnectorStatus(
                connected=False,
                detail="Non autenticato: invia `login <email> <password per app>` per collegare l'email.",
            )
        return ConnectorStatus(
            connected=True,
            account_label=self._account.address,
            detail=f"Casella email configurata ({self._account.imap_host}).",
        )

    async def fetch_updates(self) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        if self._account is None:
            return [], []
        batch = await asyncio.to_thread(self._inbox.poll, self._account)
        return self._inbox.bridge(self._account, batch)

    async def send_message(self, thread_id: str, text: str) -> str:
        if self._account is None:
            raise ConnectorError("Email non autenticata")
        target = self._inbox.reply_targets.get(thread_id)
        if target is None:
            target = await self._rebuild_reply_target(self._account, thread_id)
        return await asyncio.to_thread(
            self._create_sender(self._account).send,
            target.peer_address,
            "" if target.subject == NO_SUBJECT else f"Re: {target.subject}",
            text,
            target.last_message_id,
            target.reply_references(),
            thread_id,
        )

    async def _rebuild_reply_target(self, account: MailAccount, thread_id: str) -> ReplyTarget:
        raw_messages = await asyncio.to_thread(self._load_thread, account, thread_id)
        mails = [parse_mail(raw, f"thread-{index}@confluo") for index, raw in enumerate(raw_messages)]
        latest = latest_peer_message(mails_in_thread(mails, thread_id), account.address)
        if latest is None:
            raise ConnectorError("Thread email non trovato")
        target = reply_target_from(latest, account.address)
        self._inbox.reply_targets[thread_id] = target
        return target

    def _create_sender(self, account: MailAccount) -> Any:
        try:
            return self._sender_factory(account)
        except ValueError as exc:
            raise ConnectorError(f"Configurazione SMTP non valida: {exc}") from exc

    def _load_thread(self, account: MailAccount, thread_id: str) -> list[bytes]:
        mailbox = create_mailbox(self._mailbox_factory, account)
        mailbox.login()
        try:
            return mailbox.search_thread(thread_id, outgoing_id_needle(thread_id))
        finally:
            mailbox.close()

    def invalidate_thread(self, thread_id: str) -> None:
        self._inbox.invalidate_thread(thread_id)

    async def close(self) -> None:
        return None
