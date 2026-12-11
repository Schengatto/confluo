from __future__ import annotations

import asyncio

import pytest

from connectors.mail.connector import EmailConnector
from connectors.mail.imap_mailbox import ImapMailbox
from connectors.mail.smtp_sender import SmtpSender
from connectors.mail.thread_ids import outgoing_message_id, thread_of_outgoing_id
from test_mail_connector import (  # noqa: F401
    LOGIN,
    FakeSender,
    MailboxState,
    RecordingImap,
    RecordingSmtp,
    imap_recorder,
    make_connector,
    raw_mail,
    reset_sender,
    smtp_account,
    smtp_recorder,
)

LUCA = "Luca <luca@example.org>"


def smtp_connector(state):
    return EmailConnector(mailbox_factory=state.factory, sender_factory=SmtpSender)


def sent_messages():
    return [call[1] for client in RecordingSmtp.instances for call in client.calls if call[0] == "send"]


async def login(connector):
    await connector.configure(await connector.login_with_input(LOGIN))


def test_outgoing_message_id_encodes_thread_and_is_unique():
    first, second = outgoing_message_id("<a@x>", "example.org"), outgoing_message_id("<a@x>", "example.org")
    assert first != second and first.endswith("@example.org>")
    assert thread_of_outgoing_id(first) == thread_of_outgoing_id(second) == "<a@x>"


@pytest.mark.parametrize("message_id", ["<a@x>", "<confluo.!!.1@x>", "<confluo.ebqwg.1@x>", "<confluo..1@x>"])
def test_foreign_or_malformed_ids_encode_no_thread(message_id):
    assert thread_of_outgoing_id(message_id) is None


@pytest.mark.parametrize("header", ["In_Reply_To", "References"])
def test_peer_reply_citing_only_sent_mail_stays_in_thread(smtp_recorder, header):
    state = MailboxState({1: raw_mail(message_id="<a@x>")})
    connector = smtp_connector(state)

    async def scenario():
        await login(connector)
        await connector.fetch_updates()
        sent_id = await connector.send_message("<a@x>", "ok")
        state.messages[2] = raw_mail(sender=LUCA, subject="Re: Cena", message_id="<c@x>", **{header: sent_id})
        return await connector.fetch_updates()

    threads, messages = asyncio.run(scenario())
    assert sent_messages()[0]["Message-ID"].startswith("<confluo.")
    assert [(m.id, m.thread_id) for m in messages] == [("<c@x>", "<a@x>")]
    assert [t.id for t in threads] == ["<a@x>"]


def test_restarted_connector_keeps_reply_to_sent_mail_in_thread(smtp_recorder):
    state = MailboxState({1: raw_mail(message_id="<a@x>")})

    async def send_before_restart():
        connector = smtp_connector(state)
        await login(connector)
        await connector.fetch_updates()
        return await connector.send_message("<a@x>", "ok")

    sent_id = asyncio.run(send_before_restart())
    state.messages[2] = raw_mail(sender=LUCA, subject="Re: Cena", message_id="<c@x>", In_Reply_To=sent_id)
    restarted = smtp_connector(state)

    async def scenario():
        await login(restarted)
        await restarted.send_message("<a@x>", "di nuovo")
        return await restarted.fetch_updates()

    threads, messages = asyncio.run(scenario())
    reply = sent_messages()[-1]
    assert (reply["To"], reply["In-Reply-To"]) == ("luca@example.org", "<c@x>")
    assert [(m.id, m.thread_id) for m in messages] == [("<a@x>", "<a@x>"), ("<c@x>", "<a@x>")]
    assert [t.id for t in threads] == ["<a@x>"]


def test_reply_citing_only_bridged_mid_thread_message_stays_in_thread():
    state = MailboxState({
        1: raw_mail(message_id="<a@x>"),
        2: raw_mail(sender=LUCA, subject="Re: Cena", message_id="<b@x>", References="<a@x>"),
    })
    connector = make_connector(state)

    async def scenario():
        await login(connector)
        await connector.fetch_updates()
        state.messages[3] = raw_mail(subject="Re: Cena", message_id="<d@x>", In_Reply_To="<b@x>")
        return await connector.fetch_updates()

    threads, messages = asyncio.run(scenario())
    assert [(m.id, m.thread_id) for m in messages] == [("<d@x>", "<a@x>")]
    assert [t.id for t in threads] == ["<a@x>"]


def test_rebuild_ignores_hit_from_other_thread_citing_root_only_in_in_reply_to():
    state = MailboxState({
        1: raw_mail(message_id="<a@x>"),
        2: raw_mail(sender=LUCA, subject="Altro", message_id="<z@x>",
                    References="<other@x>", In_Reply_To="<a@x>"),
    })
    connector = make_connector(state)

    async def scenario():
        await login(connector)
        await connector.send_message("<a@x>", "ok")

    asyncio.run(scenario())
    assert FakeSender.sent[0][0] == "marta@example.org"
    assert FakeSender.sent[0][3] == "<a@x>"


@pytest.mark.parametrize("reply_to", ["foo", "<>", "Me <ME@example.org>"])
@pytest.mark.parametrize("rebuild", [False, True])
def test_implausible_or_own_reply_to_falls_back_to_from(reply_to, rebuild):
    state = MailboxState({1: raw_mail(message_id="<a@x>", Reply_To=reply_to)})
    connector = make_connector(state)

    async def scenario():
        await login(connector)
        if not rebuild:
            await connector.fetch_updates()
        await connector.send_message("<a@x>", "ok")

    asyncio.run(scenario())
    assert FakeSender.sent[0][0] == "marta@example.org"


def test_reply_goes_to_every_valid_reply_to_address():
    reply_to = "Desk <desk@example.org>, foo, me@example.org, sales@example.org, desk@example.org"
    state = MailboxState({1: raw_mail(message_id="<a@x>", Reply_To=reply_to)})
    connector = make_connector(state)

    async def scenario():
        await login(connector)
        await connector.fetch_updates()
        await connector.send_message("<a@x>", "ok")

    asyncio.run(scenario())
    assert FakeSender.sent[0][0] == "desk@example.org, sales@example.org"


def test_smtp_reply_to_several_addresses_reaches_all(smtp_recorder):
    SmtpSender(smtp_account(465)).send("desk@example.org, sales@example.org", "Re: Cena", "Si!", "<a@x>", ())
    sent = sent_messages()[0]
    assert [address.addr_spec for address in sent["To"].addresses] == ["desk@example.org", "sales@example.org"]


def test_imap_search_thread_ors_every_needle(imap_recorder, monkeypatch):
    mailbox = ImapMailbox(smtp_account(465))
    mailbox.login()
    monkeypatch.setattr(mailbox, "fetch", lambda uid: f"raw-{uid}".encode())
    mailbox.search_thread("<a@x>", "confluo.abc.")
    first, second = '"<a@x>"', '"confluo.abc."'
    assert RecordingImap.searched == [(
        "SEARCH",
        ("OR", "HEADER", "Message-ID", first, "OR", "HEADER", "References", first,
         "OR", "HEADER", "In-Reply-To", first, "OR", "HEADER", "Message-ID", second,
         "OR", "HEADER", "References", second, "HEADER", "In-Reply-To", second),
    )]
