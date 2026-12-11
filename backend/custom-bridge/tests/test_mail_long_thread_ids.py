from __future__ import annotations

import asyncio

from connectors.mail.parsing import parse_mail
from connectors.mail.thread_ids import (
    MAX_ENCODED_THREAD_ID_LENGTH,
    outgoing_id_needle,
    outgoing_message_id,
    resolve_thread,
    thread_of_outgoing_id,
)
from test_mail_connector import (  # noqa: F401
    MailboxState,
    RecordingSmtp,
    raw_mail,
    reset_sender,
    smtp_recorder,
)
from test_mail_thread_resolution import LUCA, login, smtp_connector

LONG_ROOT_ID = "<" + "x" * MAX_ENCODED_THREAD_ID_LENGTH + "@mail.example.org>"
SMTP_LOCAL_PART_LIMIT = 64


def reply_citing_only(message_id: str):
    return parse_mail(raw_mail(sender=LUCA, message_id="<reply@x>", In_Reply_To=message_id), "fallback@x")


def test_long_thread_id_is_hashed_into_a_short_local_part():
    first, second = (outgoing_message_id(LONG_ROOT_ID, "example.org") for _ in range(2))

    assert first != second
    assert len(first.strip("<>").rpartition("@")[0]) <= SMTP_LOCAL_PART_LIMIT
    assert first.startswith("<" + outgoing_id_needle(LONG_ROOT_ID))
    assert second.startswith("<" + outgoing_id_needle(LONG_ROOT_ID))
    assert thread_of_outgoing_id(first) is None


def test_short_thread_id_stays_reversible_without_state():
    sent_id = outgoing_message_id("<a@x>", "example.org")

    assert resolve_thread(reply_citing_only(sent_id), {}) == "<a@x>"


def test_reply_to_hashed_id_finds_a_known_thread():
    sent_id = outgoing_message_id(LONG_ROOT_ID, "example.org")
    known_threads = {LONG_ROOT_ID: LONG_ROOT_ID, "<other@x>": "<other@x>"}

    assert resolve_thread(reply_citing_only(sent_id), known_threads) == LONG_ROOT_ID


def test_reply_to_hashed_id_of_an_unknown_thread_starts_its_own_thread():
    sent_id = outgoing_message_id(LONG_ROOT_ID, "example.org")

    assert resolve_thread(reply_citing_only(sent_id), {}) == sent_id


def test_peer_reply_citing_only_sent_mail_of_long_thread_stays_in_thread(smtp_recorder):
    state = MailboxState({1: raw_mail(message_id=LONG_ROOT_ID)})
    connector = smtp_connector(state)

    async def scenario():
        await login(connector)
        await connector.fetch_updates()
        sent_id = await connector.send_message(LONG_ROOT_ID, "ok")
        state.messages[2] = raw_mail(sender=LUCA, subject="Re: Cena", message_id="<c@x>", In_Reply_To=sent_id)
        return await connector.fetch_updates()

    _, messages = asyncio.run(scenario())
    assert [(message.id, message.thread_id) for message in messages] == [("<c@x>", LONG_ROOT_ID)]
