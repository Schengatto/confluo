"""Incremental INBOX polling: UID cursor, de-duplication and thread reply targets."""

import logging
import threading
from dataclasses import dataclass
from datetime import date, timedelta
from typing import Any, Callable

from ..base import ExternalMessage, ExternalSender, ExternalThread
from .imap_mailbox import create_mailbox
from .parsing import ParsedMail, parse_mail
from .settings import MailAccount
from .thread_cache import ReplyTarget, reply_target_from
from .thread_ids import resolve_thread

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class PollBatch:
    """Mails fetched by one poll, tagged with the state generation they belong to."""

    generation: int
    mails: list[ParsedMail]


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
        self._state_lock = threading.Lock()
        self._generation = 0
        self.reset()

    def reset(self) -> None:
        """Forget cursor, emitted ids and reply targets; in-flight polls become stale."""
        with self._state_lock:
            self._generation += 1
            self._uid_validity: int | None = None
            self._last_uid: int | None = None
            self._emitted_thread_by_message: dict[str, str] = {}
            self.reply_targets: dict[str, ReplyTarget] = {}

    def invalidate_thread(self, thread_id: str) -> None:
        """Make the next poll re-emit the thread's messages."""
        with self._state_lock:
            self._generation += 1
            self.reply_targets.pop(thread_id, None)
            self._emitted_thread_by_message = {
                message_id: root_id
                for message_id, root_id in self._emitted_thread_by_message.items()
                if root_id != thread_id
            }
            self._last_uid = None

    def poll(self, account: MailAccount) -> PollBatch:
        """Blocking: fetch and parse new messages (oldest first); transport errors propagate."""
        with self._state_lock:
            generation, known_validity, last_uid = (
                self._generation, self._uid_validity, self._last_uid,
            )
        mailbox = create_mailbox(self._mailbox_factory, account)
        mailbox.login()
        try:
            uid_validity = mailbox.uid_validity()
            if uid_validity != known_validity:
                last_uid = None
            uids = self._select_uids(mailbox, last_uid)
            mails = self._fetch_mails(mailbox, uids, uid_validity)
        finally:
            mailbox.close()
        with self._state_lock:
            if generation == self._generation:
                self._uid_validity = uid_validity
                self._last_uid = max(uids) if uids else last_uid
        return PollBatch(generation, mails)

    def _select_uids(self, mailbox: Any, last_uid: int | None) -> list[int]:
        if last_uid is None:
            since = date.today() - timedelta(days=self._lookback_days)
            return sorted(mailbox.search_uids_since(since))[-self._max_messages:]
        return sorted(mailbox.search_uids_after(last_uid))[: self._max_messages]

    @staticmethod
    def _fetch_mails(mailbox: Any, uids: list[int], uid_validity: int) -> list[ParsedMail]:
        mails: list[ParsedMail] = []
        for uid in uids:
            raw = mailbox.fetch(uid)
            try:
                mails.append(parse_mail(raw, f"uid-{uid_validity}-{uid}@confluo"))
            except Exception:
                logger.warning("Skipping unparseable email with UID %s", uid)
        return mails

    def bridge(
        self, account: MailAccount, batch: PollBatch
    ) -> tuple[list[ExternalThread], list[ExternalMessage]]:
        """Convert polled mails to bridge objects and remember reply targets."""
        if batch.generation != self._generation:
            return [], []
        threads: dict[str, ExternalThread] = {}
        messages: list[ExternalMessage] = []
        for mail in batch.mails:
            if mail.message_id in self._emitted_thread_by_message:
                continue
            if self._filter_bulk and mail.is_bulk:
                continue
            if not mail.text:
                logger.info("Skipping email %s without any text to bridge", mail.message_id)
                continue
            thread_id = resolve_thread(mail, self._emitted_thread_by_message)
            self._emitted_thread_by_message[mail.message_id] = thread_id
            is_self = mail.from_address == account.address
            sender = ExternalSender(
                id=mail.from_address,
                display_name=mail.from_name or mail.from_address,
                is_self=is_self,
            )
            messages.append(
                ExternalMessage(mail.message_id, thread_id, sender, mail.text, mail.timestamp_ms)
            )
            if is_self:
                continue
            if mail.from_address:
                self.reply_targets[thread_id] = reply_target_from(mail, account.address)
            threads[thread_id] = ExternalThread(
                id=thread_id,
                title=mail.subject,
                topic=f"{sender.display_name} <{mail.from_address}>",
            )
        return list(threads.values()), messages
