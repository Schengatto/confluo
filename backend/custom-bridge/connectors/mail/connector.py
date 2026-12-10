"""Email connector: reads the INBOX over IMAP and replies over SMTP."""

import asyncio
from typing import Any, Callable

from ..base import BaseConnector, ConnectorError, ConnectorStatus, ExternalMessage, ExternalThread
from .env_options import env_flag, env_positive_int
from .imap_mailbox import ImapMailbox, create_mailbox
from .inbox_sync import InboxSync
from .login_texts import login_help_text, unauthenticated_detail
from .microsoft_session import MicrosoftSessions, default_microsoft_sessions
from .microsoft_settings import parse_microsoft_login_input
from .parsing import NO_SUBJECT, parse_mail
from .settings import MailAccount, parse_login_input
from .smtp_sender import SmtpSender
from .thread_cache import ReplyTarget, latest_peer_message, reply_target_from
from .thread_ids import mails_in_thread, outgoing_id_needle

DEFAULT_LOOKBACK_DAYS = 7
DEFAULT_MAX_MESSAGES_PER_POLL = 50


class EmailConnector(BaseConnector):
    """Bridges one IMAP/SMTP mailbox: one email thread is one chat."""

    name = "email"
    display_name = "Email"
    bot_localpart = "emailbot"
    ghost_prefix = "email_"

    def __init__(
        self,
        mailbox_factory: Callable[[MailAccount], Any] = ImapMailbox,
        sender_factory: Callable[[MailAccount], Any] = SmtpSender,
        microsoft: MicrosoftSessions | None = None,
    ) -> None:
        self._mailbox_factory = mailbox_factory
        self._sender_factory = sender_factory
        self._microsoft = microsoft if microsoft is not None else default_microsoft_sessions()
        self._inbox = InboxSync(
            mailbox_factory,
            filter_bulk=env_flag("EMAIL_FILTER_BULK", True),
            lookback_days=env_positive_int("EMAIL_LOOKBACK_DAYS", DEFAULT_LOOKBACK_DAYS),
            max_messages_per_poll=env_positive_int(
                "EMAIL_MAX_MESSAGES_PER_POLL", DEFAULT_MAX_MESSAGES_PER_POLL
            ),
        )
        self._account: MailAccount | None = None
        self._updated_session: dict[str, Any] | None = None

    @property
    def login_help(self) -> str:
        return login_help_text(self._microsoft.configured)

    def runs_login_in_background(self, raw_input: str) -> bool:
        if not self._microsoft.configured:
            return False
        try:
            return parse_microsoft_login_input(raw_input) is not None
        except ValueError:
            return False

    async def configure(self, session_data: dict[str, Any]) -> None:
        self._inbox.reset()
        try:
            self._account = MailAccount.from_session(session_data)
        except (KeyError, TypeError, ValueError):
            self._account = None

    async def login_with_input(self, raw_input: str) -> dict[str, Any]:
        microsoft_address = parse_microsoft_login_input(raw_input)
        if microsoft_address is None:
            account = parse_login_input(raw_input)
        else:
            account = await self._microsoft.sign_in(microsoft_address, self.notify_login_progress)
        await asyncio.to_thread(self._verify_credentials, account)
        self._inbox.reset()
        self._account = account
        self._updated_session = None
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
        self._updated_session = None
        self._microsoft.forget_refreshed_tokens()
        self._inbox.reset()

    async def status(self) -> ConnectorStatus:
        if self._account is None:
            return ConnectorStatus(
                connected=False,
                detail=unauthenticated_detail(self._microsoft.configured),
            )
        return ConnectorStatus(
            connected=True,
            account_label=self._account.address,
            detail=f"Casella email configurata ({self._account.imap_host}).",
        )

    async def fetch_updates(self) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        if self._account is None:
            return [], []
        account = await self._fresh_account()
        batch = await asyncio.to_thread(self._inbox.poll, account)
        return self._inbox.bridge(account, batch)

    async def send_message(self, thread_id: str, text: str) -> str:
        if self._account is None:
            raise ConnectorError("Email non autenticata")
        account = await self._fresh_account()
        target = self._inbox.reply_targets.get(thread_id)
        if target is None:
            target = await self._rebuild_reply_target(account, thread_id)
        return await asyncio.to_thread(
            self._create_sender(account).send,
            target.peer_address,
            "" if target.subject == NO_SUBJECT else f"Re: {target.subject}",
            text,
            target.last_message_id,
            target.reply_references(),
            thread_id,
        )

    async def _fresh_account(self) -> MailAccount:
        current = self._account
        account = await self._microsoft.ensure_fresh(current)
        if account is not current and self._account is current:
            self._account = account
            self._updated_session = account.to_session()
        return account

    def consume_updated_session(self) -> dict[str, Any] | None:
        session, self._updated_session = self._updated_session, None
        return session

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
