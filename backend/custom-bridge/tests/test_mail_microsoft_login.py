from __future__ import annotations

import asyncio
import json
from urllib.parse import parse_qs

import httpx
import pytest

from connectors.base import ConnectorError, SessionExpiredError
from connectors.mail.connector import EmailConnector
from connectors.mail.microsoft_identity import MicrosoftIdentityClient, MicrosoftIdentitySettings
from connectors.mail.microsoft_session import MicrosoftSessions
from connectors.mail.microsoft_settings import microsoft_account
from connectors.mail.oauth_tokens import OAuthTokens
from connectors.mail.thread_cache import ReplyTarget
from test_mail_connector import FakeSender, MailboxState, reset_sender  # noqa: F401

NOW = 1_000_000.0
ADDRESS = "mario@outlook.com"
OLD_ACCESS = "old-access-secret"
OLD_REFRESH = "old-refresh-secret"
NEW_ACCESS = "new-access-secret"
NEW_REFRESH = "new-refresh-secret"
DEVICE_CODE = "device-secret-value"
EXPECTED_MESSAGE = (
    "Accesso Microsoft: apri https://microsoft.com/devicelogin "
    "e inserisci il codice `ABCD-1234`. Il codice scade tra 15 minuti."
)


class FakeIdentityServer:
    def __init__(self, token_status=200, token_body=None):
        self.token_status = token_status
        self.token_body = token_body or {
            "access_token": NEW_ACCESS,
            "refresh_token": NEW_REFRESH,
            "expires_in": 3600,
        }
        self.token_requests: list[dict[str, list[str]]] = []

    async def handler(self, request: httpx.Request) -> httpx.Response:
        if request.url.path.endswith("/devicecode"):
            return httpx.Response(
                200,
                json={
                    "device_code": DEVICE_CODE,
                    "user_code": "ABCD-1234",
                    "verification_uri": "https://microsoft.com/devicelogin",
                    "expires_in": 900,
                    "interval": 5,
                },
            )
        self.token_requests.append(parse_qs(request.content.decode()))
        await asyncio.sleep(0.01)
        return httpx.Response(self.token_status, json=self.token_body)


def make_sessions(server: FakeIdentityServer, sleep=None) -> MicrosoftSessions:
    identity = MicrosoftIdentityClient(
        MicrosoftIdentitySettings(client_id="client-id", tenant="common"),
        transport=httpx.MockTransport(server.handler),
        clock=lambda: NOW,
    )

    async def no_wait(seconds: float) -> None:
        return None

    return MicrosoftSessions(identity, sleep=sleep or no_wait, clock=lambda: NOW)


class RecordingFactories:
    def __init__(self) -> None:
        self.state = MailboxState()
        self.access_tokens: list[str] = []

    def mailbox(self, account):
        self.access_tokens.append(account.oauth.access_token)
        return self.state.factory(account)

    def sender(self, account):
        self.access_tokens.append(account.oauth.access_token)
        return FakeSender(account)


def make_connector(server: FakeIdentityServer, factories: RecordingFactories, sleep=None):
    return EmailConnector(
        mailbox_factory=factories.mailbox,
        sender_factory=factories.sender,
        microsoft=make_sessions(server, sleep),
    )


def expiring_session(expires_at: float = NOW + 100) -> dict:
    tokens = OAuthTokens(OLD_ACCESS, OLD_REFRESH, expires_at)
    return microsoft_account(ADDRESS, tokens).to_session()


def test_microsoft_login_posts_device_code_then_returns_session():
    server = FakeIdentityServer()
    factories = RecordingFactories()
    connector = make_connector(server, factories)
    notified: list[str] = []

    async def notifier(text: str) -> None:
        notified.append(text)

    async def scenario():
        connector.set_login_notifier(notifier)
        return await connector.login_with_input(f"microsoft {ADDRESS}")

    session = asyncio.run(scenario())

    assert notified == [EXPECTED_MESSAGE]
    assert session["auth"] == "microsoft"
    assert session["address"] == ADDRESS
    assert "password" not in session
    assert session["access_token"] == NEW_ACCESS
    assert NEW_ACCESS not in notified[0] and DEVICE_CODE not in notified[0]
    assert FakeSender.verified == 1
    assert factories.access_tokens == [NEW_ACCESS, NEW_ACCESS]


def test_microsoft_login_disabled_without_client_id():
    connector = EmailConnector(microsoft=MicrosoftSessions(None))

    with pytest.raises(ConnectorError) as raised:
        asyncio.run(connector.login_with_input(f"microsoft {ADDRESS}"))
    assert str(raised.value) == (
        "Login Microsoft non configurato sul server: imposta EMAIL_MS_CLIENT_ID "
        "(vedi README del custom-bridge)."
    )
    assert "EMAIL_MS_CLIENT_ID" in connector.login_help
    assert "login microsoft" not in connector.login_help


def test_login_help_lists_microsoft_login_when_configured():
    connector = make_connector(FakeIdentityServer(), RecordingFactories())

    assert "`login microsoft <email>`" in connector.login_help
    assert "non e' supportato" not in connector.login_help


def test_second_microsoft_login_rejected_while_pending():
    server = FakeIdentityServer()
    gate = asyncio.Event()

    async def gated_sleep(seconds: float) -> None:
        await gate.wait()

    sessions = make_sessions(server, gated_sleep)

    async def notify(text: str) -> None:
        return None

    async def scenario():
        first = asyncio.create_task(sessions.sign_in(ADDRESS, notify))
        await asyncio.sleep(0.05)
        with pytest.raises(ConnectorError, match="Un login Microsoft è già in corso."):
            await sessions.sign_in(ADDRESS, notify)
        gate.set()
        account = await first
        assert account.oauth.access_token == NEW_ACCESS
        await sessions.sign_in(ADDRESS, notify)

    asyncio.run(scenario())
    assert len(server.token_requests) == 2


def test_pending_flag_released_when_polling_fails():
    server = FakeIdentityServer(400, {"error": "authorization_declined"})
    sessions = make_sessions(server)

    async def notify(text: str) -> None:
        return None

    async def scenario():
        for _ in range(2):
            with pytest.raises(ConnectorError, match="rifiutato"):
                await sessions.sign_in(ADDRESS, notify)

    asyncio.run(scenario())


def test_pending_flag_released_when_sign_in_is_cancelled():
    server = FakeIdentityServer()
    gate = asyncio.Event()

    async def gated_sleep(seconds: float) -> None:
        await gate.wait()

    sessions = make_sessions(server, gated_sleep)

    async def notify(text: str) -> None:
        return None

    async def scenario():
        first = asyncio.create_task(sessions.sign_in(ADDRESS, notify))
        await asyncio.sleep(0.05)
        first.cancel()
        with pytest.raises(asyncio.CancelledError):
            await first
        gate.set()
        return await sessions.sign_in(ADDRESS, notify)

    account = asyncio.run(scenario())

    assert account.oauth.access_token == NEW_ACCESS


def test_runs_in_background_only_for_configured_microsoft_input():
    configured = make_connector(FakeIdentityServer(), RecordingFactories())
    unconfigured = EmailConnector(microsoft=MicrosoftSessions(None))
    json_login = json.dumps({"email": ADDRESS, "provider": "Microsoft"})

    assert configured.runs_login_in_background(f"microsoft {ADDRESS}")
    assert configured.runs_login_in_background(json_login)
    assert not configured.runs_login_in_background("mario@gmail.com secret")
    assert not configured.runs_login_in_background("microsoft not-an-address")
    assert not unconfigured.runs_login_in_background(f"microsoft {ADDRESS}")


def test_fetch_refreshes_expiring_token_and_exposes_updated_session():
    server = FakeIdentityServer()
    factories = RecordingFactories()
    connector = make_connector(server, factories)

    async def scenario():
        await connector.configure(expiring_session())
        await connector.fetch_updates()
        first = connector.consume_updated_session()
        second = connector.consume_updated_session()
        await connector.fetch_updates()
        return first, second, connector.consume_updated_session()

    first, second, after_second_fetch = asyncio.run(scenario())

    assert first["access_token"] == NEW_ACCESS
    assert first["refresh_token"] == NEW_REFRESH
    assert first["auth"] == "microsoft"
    assert second is None
    assert after_second_fetch is None
    assert factories.access_tokens == [NEW_ACCESS, NEW_ACCESS]
    assert len(server.token_requests) == 1
    assert server.token_requests[0]["refresh_token"] == [OLD_REFRESH]


def test_fresh_token_is_not_refreshed():
    server = FakeIdentityServer()
    connector = make_connector(server, RecordingFactories())

    async def scenario():
        await connector.configure(expiring_session(NOW + 3600))
        await connector.fetch_updates()

    asyncio.run(scenario())

    assert server.token_requests == []
    assert connector.consume_updated_session() is None


def test_concurrent_fetch_and_send_refresh_once():
    server = FakeIdentityServer()
    factories = RecordingFactories()
    connector = make_connector(server, factories)

    async def scenario():
        await connector.configure(expiring_session())
        connector._inbox.reply_targets["thread-1"] = ReplyTarget(
            "marta@example.org", "Cena", "<m1@x>", ()
        )
        await asyncio.gather(connector.fetch_updates(), connector.send_message("thread-1", "ok"))

    asyncio.run(scenario())

    assert len(server.token_requests) == 1
    assert set(factories.access_tokens) == {NEW_ACCESS}
    assert FakeSender.sent[0][2] == "ok"
    assert connector.consume_updated_session()["access_token"] == NEW_ACCESS


def test_invalid_grant_on_refresh_is_session_expired():
    server = FakeIdentityServer(400, {"error": "invalid_grant"})
    connector = make_connector(server, RecordingFactories())

    async def scenario():
        await connector.configure(expiring_session())
        await connector.fetch_updates()

    with pytest.raises(SessionExpiredError):
        asyncio.run(scenario())
    assert connector.consume_updated_session() is None


def test_rotated_session_survives_a_failing_poll():
    server = FakeIdentityServer()
    factories = RecordingFactories()
    factories.state.login_error = ConnectorError("imap down")
    connector = make_connector(server, factories)

    async def scenario():
        await connector.configure(expiring_session())
        await connector.fetch_updates()

    with pytest.raises(Exception):
        asyncio.run(scenario())
    assert connector.consume_updated_session()["access_token"] == NEW_ACCESS
