from __future__ import annotations

import imaplib

import pytest

from connectors.mail.imap_mailbox import ImapMailbox
from connectors.mail.oversized_mail import MAX_MESSAGE_BYTES
from connectors.mail.parsing import parse_mail
from test_mail_connector import raw_mail, smtp_account

MULTIPART_HEADERS = (
    b"From: Marta Rossi <marta@example.org>\r\n"
    b"Subject: Foto della vacanza\r\n"
    b"Message-ID: <big@x>\r\n"
    b"References: <root@x>\r\n"
    b"MIME-Version: 1.0\r\n"
    b'Content-Type: multipart/mixed; boundary="frontier"\r\n'
    b"\r\n"
)


class SizedImap:
    size_line = b""
    fetched_sections: list[str] = []

    def __init__(self, host, port, **kwargs):
        pass

    def login(self, user, password):
        return "OK", []

    def select(self, folder, readonly=False):
        return "OK", [b"1"]

    def uid(self, command, uid, section):
        SizedImap.fetched_sections.append(section)
        if section == "(RFC822.SIZE)":
            return "OK", [SizedImap.size_line]
        if section == "(BODY.PEEK[HEADER])":
            return "OK", [(b"1 (UID 7 BODY[HEADER] {0}", MULTIPART_HEADERS), b")"]
        return "OK", [(b"1 (UID 7 BODY[] {0}", raw_mail(message_id="<small@x>")), b")"]

    def logout(self):
        return "BYE", []


@pytest.fixture
def sized_imap(monkeypatch):
    SizedImap.fetched_sections = []
    monkeypatch.setattr(imaplib, "IMAP4_SSL", SizedImap)


def fetch_with_reported_size(size_line: bytes) -> bytes:
    SizedImap.size_line = size_line
    mailbox = ImapMailbox(smtp_account(465))
    mailbox.login()
    return mailbox.fetch(7)


def test_message_within_limit_is_downloaded_in_full(sized_imap):
    raw = fetch_with_reported_size(b"1 (UID 7 RFC822.SIZE 2048)")

    assert parse_mail(raw, "fallback@x").message_id == "<small@x>"
    assert SizedImap.fetched_sections == ["(RFC822.SIZE)", "(BODY.PEEK[])"]


def test_oversized_message_body_is_never_downloaded(sized_imap):
    raw = fetch_with_reported_size(f"1 (UID 7 RFC822.SIZE {MAX_MESSAGE_BYTES + 1})".encode())

    assert "(BODY.PEEK[])" not in SizedImap.fetched_sections
    assert SizedImap.fetched_sections == ["(RFC822.SIZE)", "(BODY.PEEK[HEADER])"]
    mail = parse_mail(raw, "fallback@x")
    assert (mail.message_id, mail.root_id, mail.subject) == ("<big@x>", "<root@x>", "Foto della vacanza")
    assert mail.from_address == "marta@example.org"
    assert mail.text == "[Messaggio troppo grande (25 MB): aprilo nel tuo client di posta]"


def test_missing_size_falls_back_to_full_download(sized_imap):
    fetch_with_reported_size(b"1 (UID 7)")

    assert SizedImap.fetched_sections == ["(RFC822.SIZE)", "(BODY.PEEK[])"]
