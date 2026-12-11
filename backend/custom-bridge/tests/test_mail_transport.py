from __future__ import annotations

import asyncio
import email
import email.policy
import smtplib

import pytest

from connectors.base import ConnectorError
from connectors.mail.connector import EmailConnector
from connectors.mail.imap_mailbox import ImapMailbox
from connectors.mail.smtp_sender import SmtpSender
from test_mail_connector import (  # noqa: F401
    LOGIN,
    MailboxState,
    RecordingImap,
    RecordingSmtp,
    imap_recorder,
    raw_mail,
    smtp_account,
    smtp_recorder,
)


def test_imap_search_thread_matches_in_reply_to(imap_recorder, monkeypatch):
    mailbox = ImapMailbox(smtp_account(465))
    mailbox.login()
    monkeypatch.setattr(mailbox, "fetch", lambda uid: f"raw-{uid}".encode())
    assert mailbox.search_thread("<a@x>") == [b"raw-4", b"raw-9", b"raw-10"]
    needle = '"<a@x>"'
    assert RecordingImap.searched == [(
        "SEARCH",
        ("OR", "HEADER", "Message-ID", needle,
         "OR", "HEADER", "References", needle, "HEADER", "In-Reply-To", needle),
    )]


def test_connector_sends_threaded_reply_over_smtp(smtp_recorder):
    state = MailboxState({1: raw_mail(subject="Re: Città", message_id="<m1@x>", References="<r0@x>")})
    connector = EmailConnector(mailbox_factory=state.factory, sender_factory=SmtpSender)

    async def scenario():
        await connector.configure(await connector.login_with_input(LOGIN))
        await connector.fetch_updates()
        return await connector.send_message("<r0@x>", "Sì, è perfetto")

    message_id = asyncio.run(scenario())
    sent = next(call[1] for client in RecordingSmtp.instances for call in client.calls if call[0] == "send")
    delivered = email.message_from_bytes(sent.as_bytes(), policy=email.policy.default)
    assert delivered["Message-ID"] == message_id
    assert delivered["Subject"] == "Re: Città"
    assert delivered["To"] == "marta@example.org"
    assert delivered["In-Reply-To"] == "<m1@x>"
    assert delivered["References"] == "<r0@x> <m1@x>"
    assert delivered.get_content().strip() == "Sì, è perfetto"


@pytest.mark.parametrize("error", [smtplib.SMTPDataError(554, b"rejected"), OSError("connection reset")])
def test_smtp_send_failure_is_connector_error_and_quits(smtp_recorder, error):
    RecordingSmtp.send_error = error
    with pytest.raises(ConnectorError, match="Invio email fallito"):
        SmtpSender(smtp_account(587)).send("marta@example.org", "Re: Cena", "Si!", "<m1@x>", ("<m1@x>",))
    assert RecordingSmtp.instances[0].calls[-1] == ("quit",)
