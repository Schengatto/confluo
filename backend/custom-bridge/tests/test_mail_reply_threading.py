from __future__ import annotations

import asyncio

import pytest

from connectors.mail.parsing import parse_mail
from connectors.mail.settings import parse_login_input
from test_mail_connector import LOGIN, FakeSender, MailboxState, make_connector, raw_mail, reset_sender  # noqa: F401
from test_mail_parsing import build_raw


def test_references_fall_back_to_in_reply_to():
    parsed = parse_mail(build_raw(Message_ID="<b@x>", In_Reply_To="<a@x>"), "fb")
    assert parsed.references == ("<a@x>",)
    assert parsed.root_id == "<a@x>"


def test_reply_to_addresses_are_all_lowercased():
    parsed = parse_mail(build_raw(Reply_To="Ufficio <Desk@Example.org>, other@example.org"), "fb")
    assert parsed.reply_to_addresses == ("desk@example.org", "other@example.org")
    assert parsed.from_address == "marta@example.org"
    assert parse_mail(build_raw(), "fb").reply_to_addresses == ()


def test_in_reply_to_only_mail_keeps_thread_root():
    state = MailboxState({
        1: raw_mail(message_id="<a@x>"),
        2: raw_mail(subject="Re: Cena", message_id="<b@x>", In_Reply_To="<a@x>"),
    })
    connector = make_connector(state)

    async def scenario():
        await connector.configure(await connector.login_with_input(LOGIN))
        await connector.fetch_updates()
        await connector.send_message("<a@x>", "ok")
        peer_references = " ".join((*FakeSender.sent[0][4], "<sent@example.org>"))
        state.messages[3] = raw_mail(subject="Re: Cena", message_id="<c@x>", References=peer_references)
        return await connector.fetch_updates()

    threads, messages = asyncio.run(scenario())
    assert FakeSender.sent[0][3:] == ("<b@x>", ("<a@x>", "<b@x>"))
    assert [(m.id, m.thread_id) for m in messages] == [("<c@x>", "<a@x>")]
    assert [t.id for t in threads] == ["<a@x>"]


def test_send_message_answers_reply_to_address():
    state = MailboxState({1: raw_mail(message_id="<m1@x>", Reply_To="Ufficio <Desk@Example.org>")})
    connector = make_connector(state)

    async def scenario():
        await connector.configure(await connector.login_with_input(LOGIN))
        updates = await connector.fetch_updates()
        await connector.send_message("<m1@x>", "ok")
        return updates

    threads, messages = asyncio.run(scenario())
    assert FakeSender.sent[0][0] == "desk@example.org"
    assert (messages[0].sender.id, messages[0].sender.display_name) == ("marta@example.org", "Marta Rossi")
    assert threads[0].topic == "Marta Rossi <marta@example.org>"


@pytest.mark.parametrize("fetch_first", [True, False])
def test_send_message_answers_latest_non_self_peer(fetch_first):
    state = MailboxState({
        1: raw_mail(message_id="<root@x>", Date="Mon, 01 Jan 2024 10:00:00 +0000"),
        2: raw_mail(sender="Luca Bianchi <luca@example.org>", subject="Re: Cena", message_id="<luca@x>",
                    References="<root@x>", Date="Mon, 01 Jan 2024 11:00:00 +0000"),
        3: raw_mail(sender="me@example.org", subject="Re: Cena", message_id="<own@x>",
                    References="<root@x> <luca@x>", Date="Mon, 01 Jan 2024 12:00:00 +0000"),
    })
    connector = make_connector(state)

    async def scenario():
        await connector.configure(parse_login_input(LOGIN).to_session())
        if fetch_first:
            await connector.fetch_updates()
        await connector.send_message("<root@x>", "ok")

    asyncio.run(scenario())
    assert FakeSender.sent == [
        ("luca@example.org", "Re: Cena", "ok", "<luca@x>", ("<root@x>", "<luca@x>"))
    ]


def test_logout_then_login_rebuilds_reply_target_and_cursor():
    state = MailboxState({1: raw_mail(message_id="<m1@x>")})
    connector = make_connector(state)

    async def scenario():
        await connector.configure(await connector.login_with_input(LOGIN))
        await connector.fetch_updates()
        await connector.logout()
        state.messages[2] = raw_mail(sender="Luca <luca@example.org>", subject="Re: Cena",
                                     message_id="<m2@x>", References="<m1@x>")
        await connector.configure(await connector.login_with_input(LOGIN))
        await connector.send_message("<m1@x>", "ok")
        return await connector.fetch_updates()

    _, messages = asyncio.run(scenario())
    assert state.thread_searches == ["<m1@x>"]
    assert FakeSender.sent[0][0] == "luca@example.org"
    assert state.since_calls == 2
    assert [m.id for m in messages] == ["<m1@x>", "<m2@x>"]
