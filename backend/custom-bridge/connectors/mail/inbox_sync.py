"""Incremental INBOX polling: UID cursor, de-duplication and thread reply targets."""

from datetime import date, timedelta
from typing import Any, Callable

from ..base import ExternalMessage, ExternalSender, ExternalThread
from .parsing import ParsedMail, parse_mail
from .settings import MailAccount
from .thread_cache import ReplyTarget, reply_target_from


class InboxSync:
    """Tracks what was already emitted so one process never bridges a message twice."""

    def __init__(
        self,
        mailbox_factory: Callable[[MailAccount], Any],
        filter_bulk: bool,
        lookback_days: int,
        max_messages_per_poll: int,
    ) -> None:
        self._mailbox_factory = mailbox_factory
        self._filter_bulk = filter_bulk
        self._lookback_days = lookback_days
        self._max_messages = max_messages_per_poll
        self.reset()

    def reset(self) -> None:
        """Forget cursor, emitted ids and reply targets."""
        self._uid_validity: int | None = None
        self._last_uid: int | None = None
        self._emitted_thread_by_message: dict[str, str] = {}
        self.reply_targets: dict[str, ReplyTarget] = {}

    def invalidate_thread(self, thread_id: str) -> None:
        """Make the next poll re-emit the thread's messages."""
        self.reply_targets.pop(thread_id, None)
        self._emitted_thread_by_message = {
            message_id: root_id
            for message_id, root_id in self._emitted_thread_by_message.items()
            if root_id != thread_id
        }
        self._last_uid = None

    def poll(self, account: MailAccount) -> list[ParsedMail]:
        """Blocking: fetch and parse the new messages (oldest first)."""
        mailbox = self._mailbox_factory(account)
        mailbox.login()
        try:
            uid_validity = mailbox.uid_validity()
            if uid_validity != self._uid_validity:
                self._uid_validity, self._last_uid = uid_validity, None
            uids = self._new_uids(mailbox)[-self._max_messages:]
            mails = [
                parse_mail(mailbox.fetch(uid), f"uid-{uid_validity}-{uid}@confluo")
                for uid in uids
            ]
        finally:
            mailbox.close()
        if uids:
            self._last_uid = max(uids)
        return mails

    def _new_uids(self, mailbox: Any) -> list[int]:
        if self._last_uid is None:
            return mailbox.search_uids_since(date.today() - timedelta(days=self._lookback_days))
        return mailbox.search_uids_after(self._last_uid)

    def bridge(
        self, account: MailAccount, mails: list[ParsedMail]
    ) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        """Convert polled mails to bridge objects and remember reply targets."""
        threads: dict[str, ExternalThread] = {}
        messages: list[ExternalMessage] = []
        for mail in mails:
            if mail.message_id in self._emitted_thread_by_message:
                continue
            if self._filter_bulk and mail.is_bulk:
                continue
            self._emitted_thread_by_message[mail.message_id] = mail.root_id
            is_self = mail.from_address == account.address
            sender = ExternalSender(
                id=mail.from_address,
                display_name=mail.from_name or mail.from_address,
                is_self=is_self,
            )
            messages.append(
                ExternalMessage(mail.message_id, mail.root_id, sender, mail.text, mail.timestamp_ms)
            )
            if not is_self:
                self.reply_targets[mail.root_id] = reply_target_from(mail)
            threads[mail.root_id] = ExternalThread(
                id=mail.root_id,
                title=mail.subject,
                topic=f"{sender.display_name} <{mail.from_address}>",
                participants=[] if is_self else [sender],
            )
        return list(threads.values()), messages
