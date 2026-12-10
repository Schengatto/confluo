from __future__ import annotations

import asyncio
import email
import email.policy
import imaplib
import smtplib
from email.message import EmailMessage

import pytest

from connectors.base import ConnectorError, SessionExpiredError
from connectors.mail.connector import EmailConnector
from connectors.mail.imap_mailbox import ImapMailbox
from connectors.mail.settings import MailAccount, parse_login_input
from connectors.mail.smtp_sender import SmtpSender

LOGIN = "me@example.org secret"


def raw_mail(sender="Marta Rossi <marta@example.org>", subject="Cena", message_id="<m1@x>", **headers):
    message = EmailMessage()
    if sender:
        message["From"] = sender
    message["To"] = "me@example.org"
    message["Subject"] = subject
    if message_id:
        message["Message-ID"] = message_id
    for name, value in headers.items():
        message[name.replace("_", "-")] = value
    message.set_content("Ci vediamo?")
    return message.as_bytes()


def threading_headers_contain(raw, root_id):
    message = email.message_from_bytes(raw, policy=email.policy.default)
    return any(root_id in str(message.get(name, "")) for name in ("Message-ID", "References", "In-Reply-To"))


class MailboxState:
    def __init__(self, messages=None, uid_validity=1):
        self.messages = dict(messages or {})
        self.uid_validity = uid_validity
        self.login_error = None
        self.since_calls = 0
        self.after_calls = []
        self.logins = 0
        self.closes = 0
        self.always_return_last = False
        self.on_fetch = None
        self.thread_searches = []

    def factory(self, account):
        return FakeMailbox(self)


class FakeMailbox:
    def __init__(self, state):
        self.state = state

    def login(self):
        self.state.logins += 1
        if self.state.login_error:
            raise self.state.login_error

    def uid_validity(self):
        return self.state.uid_validity

    def search_uids_since(self, since):
        self.state.since_calls += 1
        return sorted(self.state.messages)

    def search_uids_after(self, last_uid):
        self.state.after_calls.append(last_uid)
        uids = sorted(uid for uid in self.state.messages if uid > last_uid)
        if not uids and self.state.always_return_last and self.state.messages:
            return [max(self.state.messages)]
        return uids

    def fetch(self, uid):
        if self.state.on_fetch:
            self.state.on_fetch(uid)
        return self.state.messages[uid]

    def search_thread(self, root_id, *other_needles):
        self.state.thread_searches.append(root_id)
        needles = (root_id, *other_needles)
        return [
            raw for _, raw in sorted(self.state.messages.items())
            if any(threading_headers_contain(raw, needle) for needle in needles)
        ]

    def close(self):
        self.state.closes += 1


class FakeSender:
    sent = []
    verified = 0
    verify_error = None

    def __init__(self, account):
        self.account = account

    def verify_login(self):
        if FakeSender.verify_error:
            raise FakeSender.verify_error
        FakeSender.verified += 1

    def send(self, to_address, subject, text, in_reply_to, references, thread_id=""):
        FakeSender.sent.append((to_address, subject, text, in_reply_to, references))
        return "<sent@example.org>"


@pytest.fixture(autouse=True)
def reset_sender():
    FakeSender.sent = []
    FakeSender.verified = 0
    FakeSender.verify_error = None


def make_connector(state):
    return EmailConnector(mailbox_factory=state.factory, sender_factory=FakeSender)


def run_logged_in(connector, coroutine_factory):
    async def scenario():
        session = await connector.login_with_input(LOGIN)
        await connector.configure(session)
        return await coroutine_factory()

    return asyncio.run(scenario())


def test_login_validates_imap_and_smtp():
    state = MailboxState()
    connector = make_connector(state)

    async def scenario():
        session = await connector.login_with_input("me@gmail.com abcd efgh")
        return session, await connector.status()

    session, status = asyncio.run(scenario())
    assert state.logins == 1 and state.closes == 1 and FakeSender.verified == 1
    assert MailAccount.from_session(session).password == "abcd efgh"
    assert status.connected and status.account_label == "me@gmail.com"


def test_login_auth_failure_raises():
    state = MailboxState()
    state.login_error = SessionExpiredError("rifiutato")
    connector = make_connector(state)
    with pytest.raises(SessionExpiredError):
        asyncio.run(connector.login_with_input(LOGIN))
    assert asyncio.run(connector.status()).connected is False


def test_login_smtp_failure_raises_and_leaves_disconnected():
    FakeSender.verify_error = SessionExpiredError("smtp")
    connector = make_connector(MailboxState())
    with pytest.raises(SessionExpiredError):
        asyncio.run(connector.login_with_input(LOGIN))
    assert asyncio.run(connector.status()).connected is False


def test_status_without_session_does_not_connect():
    state = MailboxState()
    status = asyncio.run(make_connector(state).status())
    assert not status.connected and state.logins == 0


def test_fetch_updates_without_session_is_empty():
    assert asyncio.run(make_connector(MailboxState()).fetch_updates()) == ([], [])


def test_fetch_updates_builds_thread_and_ghost():
    state = MailboxState({5: raw_mail(Date="Thu, 01 Jan 1970 00:00:10 +0000")})
    connector = make_connector(state)
    threads, messages = run_logged_in(connector, connector.fetch_updates)
    thread, message = threads[0], messages[0]
    assert (thread.id, thread.title) == ("<m1@x>", "Cena")
    assert thread.topic == "Marta Rossi <marta@example.org>"
    assert thread.participants == []
    assert (message.id, message.thread_id, message.text) == ("<m1@x>", "<m1@x>", "Ci vediamo?")
    assert message.sender.is_self is False and message.timestamp_ms == 10_000


def test_fetch_updates_skips_bulk_when_filter_on(monkeypatch):
    monkeypatch.delenv("EMAIL_FILTER_BULK", raising=False)
    state = MailboxState({1: raw_mail(List_Unsubscribe="<mailto:u@x.org>"), 2: raw_mail(message_id="<m2@x>")})
    connector = make_connector(state)
    _, messages = run_logged_in(connector, connector.fetch_updates)
    assert [m.id for m in messages] == ["<m2@x>"]


@pytest.mark.parametrize("flag", ["0", "false", "no", "off", " OFF "])
def test_fetch_updates_keeps_bulk_when_filter_off(monkeypatch, flag):
    monkeypatch.setenv("EMAIL_FILTER_BULK", flag)
    state = MailboxState({1: raw_mail(List_Unsubscribe="<mailto:u@x.org>")})
    connector = make_connector(state)
    _, messages = run_logged_in(connector, connector.fetch_updates)
    assert [m.id for m in messages] == ["<m1@x>"]


def test_fetch_updates_marks_self_messages():
    state = MailboxState({1: raw_mail(sender="Me <ME@example.org>")})
    connector = make_connector(state)
    threads, messages = run_logged_in(connector, connector.fetch_updates)
    assert messages[0].sender.is_self and messages[0].sender.id == "me@example.org"
    assert threads == []


def test_fetch_updates_keeps_peer_topic_when_self_reply_follows():
    state = MailboxState({
        1: raw_mail(message_id="<root@x>"),
        2: raw_mail(sender="Me <me@example.org>", message_id="<mine@x>", References="<root@x>"),
    })
    connector = make_connector(state)
    threads, messages = run_logged_in(connector, connector.fetch_updates)
    assert len(messages) == 2
    assert [(t.id, t.topic) for t in threads] == [("<root@x>", "Marta Rossi <marta@example.org>")]


def test_mail_without_sender_is_not_a_reply_target():
    state = MailboxState({1: raw_mail(sender=None, message_id="<anon@x>")})
    connector = make_connector(state)

    async def scenario():
        await connector.configure(await connector.login_with_input(LOGIN))
        await connector.fetch_updates()
        await connector.send_message("<anon@x>", "ciao")

    with pytest.raises(ConnectorError, match="Thread email non trovato"):
        asyncio.run(scenario())
    assert FakeSender.sent == []


def test_fetch_updates_without_message_id_uses_synthetic_id():
    state = MailboxState({7: raw_mail(message_id=None)}, uid_validity=42)
    connector = make_connector(state)
    threads, messages = run_logged_in(connector, connector.fetch_updates)
    assert messages[0].id == "uid-42-7@confluo" and threads[0].id == "uid-42-7@confluo"


def test_fetch_updates_ignores_already_seen_uid():
    state = MailboxState({3: raw_mail()})
    state.always_return_last = True
    connector = make_connector(state)

    async def scenario():
        await connector.configure((await connector.login_with_input(LOGIN)))
        first = await connector.fetch_updates()
        second = await connector.fetch_updates()
        return first, second

    first, second = asyncio.run(scenario())
    assert len(first[1]) == 1 and second == ([], [])
    assert state.after_calls == [3] and state.since_calls == 1


def test_fetch_updates_caps_messages_per_poll(monkeypatch):
    monkeypatch.setenv("EMAIL_MAX_MESSAGES_PER_POLL", "2")
    state = MailboxState({uid: raw_mail(message_id=f"<m{uid}@x>") for uid in range(1, 6)})
    connector = make_connector(state)
    _, messages = run_logged_in(connector, connector.fetch_updates)
    assert [m.id for m in messages] == ["<m4@x>", "<m5@x>"]


def test_uidvalidity_change_resets_cursor():
    state = MailboxState({1: raw_mail()})
    connector = make_connector(state)

    async def scenario():
        await connector.configure((await connector.login_with_input(LOGIN)))
        await connector.fetch_updates()
        state.uid_validity = 2
        state.messages = {1: raw_mail(), 2: raw_mail(message_id="<m2@x>")}
        return await connector.fetch_updates()

    _, messages = asyncio.run(scenario())
    assert state.since_calls == 2 and state.after_calls == []
    assert [m.id for m in messages] == ["<m2@x>"]


def test_invalidate_thread_replays_its_messages():
    state = MailboxState({1: raw_mail()})
    connector = make_connector(state)

    async def scenario():
        await connector.configure((await connector.login_with_input(LOGIN)))
        await connector.fetch_updates()
        connector.invalidate_thread("<m1@x>")
        return await connector.fetch_updates()

    _, messages = asyncio.run(scenario())
    assert [m.id for m in messages] == ["<m1@x>"]


def test_send_message_threads_reply():
    state = MailboxState({1: raw_mail(References="<r0@x>", message_id="<m1@x>")})
    connector = make_connector(state)

    async def scenario():
        await connector.configure((await connector.login_with_input(LOGIN)))
        await connector.fetch_updates()
        return await connector.send_message("<r0@x>", "Si!")

    assert asyncio.run(scenario()) == "<sent@example.org>"
    assert FakeSender.sent == [
        ("marta@example.org", "Re: Cena", "Si!", "<m1@x>", ("<r0@x>", "<m1@x>"))
    ]


def test_send_message_after_restart_rebuilds_thread():
    root = raw_mail(message_id="<root@x>", Date="Mon, 01 Jan 2024 10:00:00 +0000")
    own = raw_mail(sender="me@example.org", subject="Re: Cena", message_id="<own@x>", References="<root@x>",
                   Date="Mon, 01 Jan 2024 11:00:00 +0000")
    reply = raw_mail(subject="Re: Cena", message_id="<reply@x>", References="<root@x>",
                     Date="Mon, 01 Jan 2024 12:00:00 +0000")
    state = MailboxState({1: root, 2: own, 3: reply})
    connector = make_connector(state)

    async def scenario():
        await connector.configure(parse_login_input(LOGIN).to_session())
        return await connector.send_message("<root@x>", "ok")

    asyncio.run(scenario())
    assert FakeSender.sent == [
        ("marta@example.org", "Re: Cena", "ok", "<reply@x>", ("<root@x>", "<reply@x>"))
    ]


def test_send_message_unknown_thread_raises():
    connector = make_connector(MailboxState())

    async def scenario():
        await connector.configure(parse_login_input(LOGIN).to_session())
        await connector.send_message("<nope@x>", "ciao")

    with pytest.raises(ConnectorError, match="Thread email non trovato"):
        asyncio.run(scenario())
    assert FakeSender.sent == []


def test_send_message_without_session_raises():
    with pytest.raises(ConnectorError):
        asyncio.run(make_connector(MailboxState()).send_message("<a@x>", "x"))


def test_logout_clears_session():
    connector = make_connector(MailboxState())

    async def scenario():
        await connector.configure(parse_login_input(LOGIN).to_session())
        await connector.logout()
        return await connector.status()

    assert asyncio.run(scenario()).connected is False


def test_configure_with_empty_session_stays_disconnected():
    connector = make_connector(MailboxState())
    asyncio.run(connector.configure({}))
    assert asyncio.run(connector.status()).connected is False


def test_rejected_ports_never_open_socket(monkeypatch):
    def forbidden(*args, **kwargs):
        raise AssertionError("socket opened")

    for target in (imaplib.IMAP4_SSL, smtplib.SMTP, smtplib.SMTP_SSL):
        monkeypatch.setattr(target, "__init__", forbidden)
    account = parse_login_input(LOGIN)
    with pytest.raises(ValueError):
        ImapMailbox(MailAccount(**{**account.to_session(), "imap_port": 143}))
    with pytest.raises(ValueError):
        SmtpSender(MailAccount(**{**account.to_session(), "smtp_port": 25}))
    with pytest.raises(ValueError):
        asyncio.run(EmailConnector().login_with_input('{"email": "a@b.org", "password": "p", "smtp_port": 25}'))


class RecordingSmtp:
    instances = []
    auth_error = False
    auth_code = 535
    send_error = None

    def __init__(self, host, port, **kwargs):
        self.kind = type(self).__name__
        self.host, self.port, self.kwargs = host, port, kwargs
        self.calls = []
        RecordingSmtp.instances.append(self)

    def starttls(self, context=None):
        self.calls.append(("starttls", context is not None))

    def login(self, user, password):
        if RecordingSmtp.auth_error:
            raise smtplib.SMTPAuthenticationError(RecordingSmtp.auth_code, b"bad")
        self.calls.append(("login", user))

    def ehlo_or_helo_if_needed(self):
        self.calls.append(("ehlo_or_helo_if_needed",))

    def auth(self, mechanism, authobject, initial_response_ok=True):
        if RecordingSmtp.auth_error:
            raise smtplib.SMTPAuthenticationError(RecordingSmtp.auth_code, b"bad")
        self.calls.append(("auth", mechanism, authobject(), initial_response_ok))

    def send_message(self, message):
        if RecordingSmtp.send_error:
            raise RecordingSmtp.send_error
        self.calls.append(("send", message))

    def quit(self):
        self.calls.append(("quit",))


class RecordingSmtpSsl(RecordingSmtp):
    pass


@pytest.fixture
def smtp_recorder(monkeypatch):
    RecordingSmtp.instances = []
    RecordingSmtp.auth_error = False
    RecordingSmtp.auth_code = 535
    RecordingSmtp.send_error = None
    monkeypatch.setattr(smtplib, "SMTP", RecordingSmtp)
    monkeypatch.setattr(smtplib, "SMTP_SSL", RecordingSmtpSsl)


def smtp_account(port):
    return MailAccount("me@example.org", "pw", "imap.example.org", 993, "smtp.example.org", port)


def test_smtp_587_uses_mandatory_starttls(smtp_recorder):
    SmtpSender(smtp_account(587)).verify_login()
    client = RecordingSmtp.instances[0]
    assert client.kind == "RecordingSmtp"
    assert [call[0] for call in client.calls] == ["starttls", "login", "quit"]


def test_smtp_465_uses_implicit_tls(smtp_recorder):
    SmtpSender(smtp_account(465)).verify_login()
    assert RecordingSmtp.instances[0].kind == "RecordingSmtpSsl"
    assert [call[0] for call in RecordingSmtp.instances[0].calls] == ["login", "quit"]


def test_smtp_send_sets_threading_headers(smtp_recorder):
    message_id = SmtpSender(smtp_account(465)).send(
        "marta@example.org", "Re: Cena", "Si!", "<m1@x>", ("<r0@x>", "<m1@x>")
    )
    sent = next(call[1] for call in RecordingSmtp.instances[0].calls if call[0] == "send")
    assert sent["Message-ID"] == message_id and message_id.endswith("@example.org>")
    assert sent["In-Reply-To"] == "<m1@x>" and sent["References"] == "<r0@x> <m1@x>"
    assert sent["To"] == "marta@example.org" and sent["Subject"] == "Re: Cena"


def test_smtp_auth_failure_is_session_expired(smtp_recorder):
    RecordingSmtp.auth_error = True
    with pytest.raises(SessionExpiredError):
        SmtpSender(smtp_account(587)).verify_login()
    assert RecordingSmtp.instances[0].calls[-1] == ("quit",)


class RecordingImap:
    login_error = None
    searched = []
    logins = []
    authentications = []

    def __init__(self, host, port, **kwargs):
        self.kwargs = kwargs

    def login(self, user, password):
        RecordingImap.logins.append(user)
        if RecordingImap.login_error:
            raise imaplib.IMAP4.error("AUTHENTICATIONFAILED")

    def authenticate(self, mechanism, authobject):
        if RecordingImap.login_error:
            raise imaplib.IMAP4.error("AUTHENTICATE failed.")
        RecordingImap.authentications.append((mechanism, authobject(b"")))

    def select(self, folder, readonly=False):
        assert (folder, readonly) == ("INBOX", True)
        return "OK", [b"3"]

    def uid(self, command, *arguments):
        RecordingImap.searched.append((command, arguments))
        return "OK", [b"4 9 10"]

    def response(self, name):
        return name, [b"777"]

    def logout(self):
        return "BYE", []


@pytest.fixture
def imap_recorder(monkeypatch):
    RecordingImap.login_error = None
    RecordingImap.searched = []
    RecordingImap.logins = []
    RecordingImap.authentications = []
    monkeypatch.setattr(imaplib, "IMAP4_SSL", RecordingImap)


def test_imap_search_after_filters_uid_not_greater(imap_recorder):
    mailbox = ImapMailbox(smtp_account(465))
    mailbox.login()
    assert mailbox.search_uids_after(9) == [10]
    assert RecordingImap.searched[-1] == ("SEARCH", ("UID", "10:*"))
    assert mailbox.uid_validity() == 777


def test_imap_search_since_uses_imap_date(imap_recorder):
    from datetime import date

    mailbox = ImapMailbox(smtp_account(465))
    mailbox.login()
    assert mailbox.search_uids_since(date(2024, 3, 5)) == [4, 9, 10]
    assert RecordingImap.searched[-1] == ("SEARCH", ("SINCE", "05-Mar-2024"))


def test_imap_auth_failure_is_session_expired(imap_recorder):
    RecordingImap.login_error = True
    with pytest.raises(SessionExpiredError):
        ImapMailbox(smtp_account(465)).login()


class ScriptedImap:
    connect_error = None
    login_error = None
    select_result = ("OK", [b"3"])
    select_error = None

    def __init__(self, host, port, **kwargs):
        if ScriptedImap.connect_error:
            raise ScriptedImap.connect_error

    def login(self, user, password):
        if ScriptedImap.login_error:
            raise ScriptedImap.login_error

    def select(self, folder, readonly=False):
        if ScriptedImap.select_error:
            raise ScriptedImap.select_error
        return ScriptedImap.select_result

    def logout(self):
        return "BYE", []


@pytest.fixture
def scripted_imap(monkeypatch):
    ScriptedImap.connect_error = None
    ScriptedImap.login_error = None
    ScriptedImap.select_error = None
    ScriptedImap.select_result = ("OK", [b"3"])
    monkeypatch.setattr(imaplib, "IMAP4_SSL", ScriptedImap)


def assert_transient_imap_failure(exception_type=ConnectorError):
    with pytest.raises(ConnectorError) as raised:
        ImapMailbox(smtp_account(465)).login()
    assert raised.type is exception_type


def test_imap_abort_on_connect_is_transient(scripted_imap):
    ScriptedImap.connect_error = imaplib.IMAP4.abort("socket error: EOF")
    assert_transient_imap_failure()


def test_imap_socket_timeout_on_connect_is_transient(scripted_imap):
    ScriptedImap.connect_error = TimeoutError("timed out")
    assert_transient_imap_failure()


def test_imap_abort_on_login_is_transient(scripted_imap):
    ScriptedImap.login_error = imaplib.IMAP4.abort("socket error: EOF")
    assert_transient_imap_failure()


@pytest.mark.parametrize(
    "reply",
    [
        "[UNAVAILABLE] try later",
        "[ALERT] Too many simultaneous connections",
        "Too many connections",
    ],
)
def test_imap_transient_login_reply_is_not_session_expired(scripted_imap, reply):
    ScriptedImap.login_error = imaplib.IMAP4.error(reply)
    assert_transient_imap_failure()


@pytest.mark.parametrize(
    "reply",
    [
        "[ALERT] Application-specific password required: https://support.google.com/accounts/answer/185833",
        "[ALERT] Please log in via your web browser: https://support.google.com/mail/accounts/answer/78754",
    ],
)
def test_imap_gmail_alert_rejection_is_session_expired(scripted_imap, reply):
    ScriptedImap.login_error = imaplib.IMAP4.error(reply)
    assert_transient_imap_failure(SessionExpiredError)


def test_imap_rejected_credentials_are_session_expired(scripted_imap):
    ScriptedImap.login_error = imaplib.IMAP4.error("[AUTHENTICATIONFAILED] Invalid credentials")
    assert_transient_imap_failure(SessionExpiredError)


@pytest.mark.parametrize(
    "scripted",
    [{"select_error": imaplib.IMAP4.error("SELECT failed")},
     {"select_error": imaplib.IMAP4.abort("EOF")},
     {"select_result": ("NO", [b"nope"])}],
)
def test_imap_select_failure_is_transient(scripted_imap, scripted):
    for name, value in scripted.items():
        setattr(ScriptedImap, name, value)
    assert_transient_imap_failure()


def test_smtp_transient_auth_code_is_not_session_expired(smtp_recorder):
    RecordingSmtp.auth_error = True
    RecordingSmtp.auth_code = 454
    with pytest.raises(ConnectorError) as raised:
        SmtpSender(smtp_account(587)).verify_login()
    assert raised.type is ConnectorError


@pytest.mark.parametrize("code", [530, 534, 535])
def test_smtp_credential_codes_are_session_expired(smtp_recorder, code):
    RecordingSmtp.auth_error = True
    RecordingSmtp.auth_code = code
    with pytest.raises(SessionExpiredError):
        SmtpSender(smtp_account(465)).verify_login()


def test_search_thread_with_control_characters_returns_empty(imap_recorder):
    mailbox = ImapMailbox(smtp_account(465))
    mailbox.login()
    for root_id in ("<a\x00b@x>", "<a\nb@x>", "<a\x7fb@x>"):
        assert mailbox.search_thread(root_id) == []
    assert RecordingImap.searched == []


def test_bad_message_is_skipped_and_cursor_advances(monkeypatch, caplog):
    from connectors.mail import inbox_sync

    real_parse = inbox_sync.parse_mail

    def parse_or_fail(raw, fallback_id):
        if b"BADMAIL" in raw:
            raise RuntimeError("secret body BADMAIL")
        return real_parse(raw, fallback_id)

    monkeypatch.setattr(inbox_sync, "parse_mail", parse_or_fail)
    state = MailboxState({1: b"BADMAIL", 2: raw_mail(message_id="<m2@x>")})
    connector = make_connector(state)

    async def scenario():
        await connector.configure((await connector.login_with_input(LOGIN)))
        first = await connector.fetch_updates()
        await connector.fetch_updates()
        return first

    with caplog.at_level("WARNING"):
        _, messages = asyncio.run(scenario())
    assert [m.id for m in messages] == ["<m2@x>"]
    assert state.after_calls == [2]
    assert "UID 1" in caplog.text and "BADMAIL" not in caplog.text


def test_transport_error_aborts_poll_without_advancing_cursor():
    state = MailboxState({1: raw_mail()})
    failing = {"active": True}

    def fail_once(uid):
        if failing["active"]:
            raise ConnectorError("Errore IMAP: EOF")

    state.on_fetch = fail_once
    connector = make_connector(state)

    async def scenario():
        await connector.configure((await connector.login_with_input(LOGIN)))
        with pytest.raises(ConnectorError):
            await connector.fetch_updates()
        failing["active"] = False
        return await connector.fetch_updates()

    _, messages = asyncio.run(scenario())
    assert [m.id for m in messages] == ["<m1@x>"] and state.since_calls == 2


def test_incremental_poll_takes_oldest_first_without_dropping(monkeypatch):
    monkeypatch.setenv("EMAIL_MAX_MESSAGES_PER_POLL", "2")
    state = MailboxState({1: raw_mail(message_id="<m1@x>")})
    connector = make_connector(state)

    async def scenario():
        await connector.configure((await connector.login_with_input(LOGIN)))
        await connector.fetch_updates()
        for uid in range(2, 7):
            state.messages[uid] = raw_mail(message_id=f"<m{uid}@x>")
        polls = [await connector.fetch_updates() for _ in range(4)]
        return [[m.id for m in messages] for _, messages in polls]

    assert asyncio.run(scenario()) == [["<m2@x>", "<m3@x>"], ["<m4@x>", "<m5@x>"], ["<m6@x>"], []]


def test_reset_during_poll_discards_stale_cursor_and_results():
    from connectors.mail.inbox_sync import InboxSync

    state = MailboxState({1: raw_mail()})
    sync = InboxSync(state.factory, True, 7, 50)
    account = parse_login_input(LOGIN)
    state.on_fetch = lambda uid: sync.reset()
    batch = sync.poll(account)
    assert sync._last_uid is None and sync._uid_validity is None
    assert sync.bridge(account, batch) == ([], [])
    state.on_fetch = None
    assert len(sync.bridge(account, sync.poll(account))[1]) == 1


def test_invalid_stored_port_raises_connector_error_in_poll():
    stored = {**parse_login_input(LOGIN).to_session(), "imap_port": 143}
    connector = EmailConnector()

    async def scenario():
        await connector.configure(stored)
        await connector.fetch_updates()

    with pytest.raises(ConnectorError, match="Configurazione IMAP non valida"):
        asyncio.run(scenario())


def test_reply_to_mail_without_subject_sends_empty_subject():
    state = MailboxState({1: raw_mail(subject="", message_id="<m1@x>")})
    connector = make_connector(state)

    async def scenario():
        await connector.configure((await connector.login_with_input(LOGIN)))
        await connector.fetch_updates()
        await connector.send_message("<m1@x>", "ok")

    asyncio.run(scenario())
    assert FakeSender.sent[0][1] == ""
