from __future__ import annotations

import imaplib

import pytest

from connectors.base import ConnectorError, SessionExpiredError
from connectors.mail.imap_mailbox import ImapMailbox
from connectors.mail.microsoft_settings import microsoft_account, parse_microsoft_login_input
from connectors.mail.oauth_tokens import OAuthTokens
from connectors.mail.settings import MailAccount, parse_login_input
from connectors.mail.smtp_sender import SmtpSender
from connectors.mail.xoauth2 import Xoauth2Responder, xoauth2_payload
from test_mail_connector import (  # noqa: F401
    RecordingImap,
    RecordingSmtp,
    imap_recorder,
    smtp_account,
    smtp_recorder,
)

TOKENS = OAuthTokens("access-1", "refresh-1", 5000.0)
PAYLOAD = "user=mario@contoso.com\x01auth=Bearer access-1\x01\x01"


def contoso_account() -> MailAccount:
    return microsoft_account("mario@contoso.com", TOKENS)


def test_xoauth2_payload_exact():
    assert xoauth2_payload("a@b.com", "tok") == "user=a@b.com\x01auth=Bearer tok\x01\x01"


def test_responder_returns_empty_after_first_call():
    responder = Xoauth2Responder("a@b.com", "tok")
    assert responder() == "user=a@b.com\x01auth=Bearer tok\x01\x01"
    assert responder(b'{"status":"401"}') == ""
    assert responder() == ""


def test_imap_uses_xoauth2_for_microsoft_account(imap_recorder):
    ImapMailbox(contoso_account()).login()
    assert RecordingImap.authentications == [("XOAUTH2", PAYLOAD)]
    assert RecordingImap.logins == []


def test_smtp_uses_xoauth2_for_microsoft_account(smtp_recorder):
    SmtpSender(contoso_account()).verify_login()
    calls = RecordingSmtp.instances[0].calls
    assert calls == [
        ("starttls", True),
        ("ehlo_or_helo_if_needed",),
        ("auth", "XOAUTH2", PAYLOAD, True),
        ("quit",),
    ]


def test_imap_xoauth2_rejection_is_session_expired(imap_recorder):
    RecordingImap.login_error = True
    with pytest.raises(SessionExpiredError):
        ImapMailbox(contoso_account()).login()


def test_smtp_xoauth2_rejection_is_session_expired(smtp_recorder):
    RecordingSmtp.auth_error = True
    with pytest.raises(SessionExpiredError):
        SmtpSender(contoso_account()).verify_login()
    assert RecordingSmtp.instances[0].calls[-1] == ("quit",)


def test_smtp_xoauth2_non_ascii_address_is_connector_error(smtp_recorder, monkeypatch):
    def ascii_encoding_auth(self, mechanism, authobject, initial_response_ok=True):
        authobject().encode("ascii")

    monkeypatch.setattr(RecordingSmtp, "auth", ascii_encoding_auth)
    account = microsoft_account("mariò@contoso.com", TOKENS)
    with pytest.raises(ConnectorError, match="Indirizzo non supportato") as error:
        SmtpSender(account).verify_login()
    assert not isinstance(error.value, SessionExpiredError)
    assert RecordingSmtp.instances[0].calls[-1] == ("quit",)


def test_imap_xoauth2_transient_rejection_is_connector_error(imap_recorder, monkeypatch):
    def unavailable(self, mechanism, authobject):
        raise imaplib.IMAP4.error("[UNAVAILABLE] try later")

    monkeypatch.setattr(RecordingImap, "authenticate", unavailable)
    with pytest.raises(ConnectorError) as error:
        ImapMailbox(contoso_account()).login()
    assert not isinstance(error.value, SessionExpiredError)


def test_password_account_still_uses_login(imap_recorder, smtp_recorder):
    ImapMailbox(smtp_account(465)).login()
    SmtpSender(smtp_account(587)).verify_login()
    assert RecordingImap.logins == ["me@example.org"]
    assert RecordingImap.authentications == []
    assert [call[0] for call in RecordingSmtp.instances[0].calls] == ["starttls", "login", "quit"]


def test_microsoft_session_roundtrip_has_no_password():
    account = contoso_account()
    session = account.to_session()
    assert "password" not in session
    assert session["auth"] == "microsoft"
    assert MailAccount.from_session(session) == account


def test_legacy_password_session_still_loads():
    session = {
        "address": "me@example.org", "password": "pw", "imap_host": "imap.example.org",
        "imap_port": 993, "smtp_host": "smtp.example.org", "smtp_port": 465,
    }
    account = MailAccount.from_session(session)
    assert account.password == "pw"
    assert account.oauth is None
    assert account.to_session() == session


def test_parse_microsoft_login_input_text_and_json():
    assert parse_microsoft_login_input("microsoft Mario@Contoso.com") == "mario@contoso.com"
    assert parse_microsoft_login_input("  MICROSOFT mario@contoso.com ") == "mario@contoso.com"
    assert parse_microsoft_login_input(
        '{"email": "Mario@Contoso.com", "provider": "Microsoft"}'
    ) == "mario@contoso.com"
    with pytest.raises(ValueError):
        parse_microsoft_login_input("microsoft not-an-address")
    with pytest.raises(ValueError):
        parse_microsoft_login_input("microsoft")


def test_parse_microsoft_login_input_ignores_password_input():
    assert parse_microsoft_login_input("mario@contoso.com secret") is None
    assert parse_microsoft_login_input('{"email": "a@b.org", "password": "p"}') is None
    assert parse_microsoft_login_input('{"email": "a@b.org", "provider": "gmail"}') is None
    assert parse_microsoft_login_input("microsoftish a@b.org") is None
    assert parse_microsoft_login_input("not json {") is None


def test_microsoft_account_servers():
    personal = microsoft_account("mario@hotmail.it", TOKENS)
    business = contoso_account()
    assert (personal.smtp_host, business.smtp_host) == ("smtp-mail.outlook.com", "smtp.office365.com")
    for account in (personal, business):
        assert (account.imap_host, account.imap_port) == ("outlook.office365.com", 993)
        assert account.smtp_port == 587
        assert account.password == ""
        assert account.oauth == TOKENS


def test_password_login_rejected_for_personal_microsoft_domain():
    with pytest.raises(ValueError, match="login microsoft <email>"):
        parse_login_input("mario@hotmail.it pw")
    with pytest.raises(ValueError):
        parse_login_input('{"email": "mario@outlook.com", "password": "pw"}')
