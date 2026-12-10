from __future__ import annotations

import asyncio

import pytest

from connectors.base import SessionExpiredError
from connectors.mail.microsoft_session import NOT_CONFIGURED_MESSAGE, MicrosoftSessions
from connectors.mail.microsoft_settings import microsoft_account
from connectors.mail.settings import validated_address
from test_mail_connector import FakeSender, MailboxState, reset_sender  # noqa: F401
from test_mail_microsoft_identity import FakeTokenEndpoint, make_client, make_tokens, pending
from test_mail_microsoft_login import (
    ADDRESS,
    NEW_ACCESS,
    FakeIdentityServer,
    RecordingFactories,
    expiring_session,
    make_connector,
)


def test_refresh_without_client_id_is_session_expired():
    account = microsoft_account(ADDRESS, make_tokens(expires_at=0.0))

    with pytest.raises(SessionExpiredError) as raised:
        asyncio.run(MicrosoftSessions(None).ensure_fresh(account))
    assert str(raised.value) == NOT_CONFIGURED_MESSAGE


@pytest.mark.parametrize(
    "error",
    ["invalid_grant", "invalid_client", "unauthorized_client", "interaction_required"],
)
def test_permanent_refresh_rejection_is_session_expired(error):
    endpoint = FakeTokenEndpoint([pending(error)])

    with pytest.raises(SessionExpiredError):
        asyncio.run(make_client(endpoint).refresh(make_tokens()))


def test_login_discards_rotated_session_of_previous_account():
    server = FakeIdentityServer()
    connector = make_connector(server, RecordingFactories())

    async def notifier(text: str) -> None:
        return None

    async def scenario():
        connector.set_login_notifier(notifier)
        await connector.configure(expiring_session())
        await connector.fetch_updates()
        await connector.login_with_input(f"microsoft {ADDRESS}")
        return connector.consume_updated_session()

    assert asyncio.run(scenario()) is None


def test_logout_clears_refreshed_token_cache():
    server = FakeIdentityServer()
    connector = make_connector(server, RecordingFactories())

    async def scenario():
        await connector.configure(expiring_session())
        await connector.fetch_updates()
        await connector.logout()
        await connector.configure(expiring_session())
        await connector.fetch_updates()

    asyncio.run(scenario())

    assert len(server.token_requests) == 2


@pytest.mark.parametrize("address", ["ma\x01rio@gmail.com", "mario\x7f@gmail.com", "ma\trio@gmail.com"])
def test_validated_address_rejects_control_characters(address):
    with pytest.raises(ValueError):
        validated_address(address)
