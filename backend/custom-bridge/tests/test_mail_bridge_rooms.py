from __future__ import annotations

import asyncio

import httpx

from appservice import AppserviceBridge
from connectors.mail.connector import EmailConnector
from matrix_api import MatrixAppserviceClient
from store import BridgeStore
from test_appservice import FakeMatrixTransport
from test_mail_connector import LOGIN, FakeSender, MailboxState, raw_mail

EMAILBOT = "@emailbot:example.com"
MARTA_GHOST = "@email_marta_example.org:example.com"
LUCA_GHOST = "@email_luca_example.org:example.com"


def calls_matching(transport, method, path_fragment):
    return [call for call in transport.calls if call[0] == method and path_fragment in call[1]]


def test_second_correspondent_in_thread_joins_the_same_room(tmp_path):
    store = BridgeStore(tmp_path / "bridge.db")
    transport = FakeMatrixTransport()
    matrix = MatrixAppserviceClient(
        "http://synapse:8008", "as-secret", "example.com", http_client=httpx.AsyncClient(transport=transport)
    )
    state = MailboxState({1: raw_mail(message_id="<root@x>")})
    connector = EmailConnector(mailbox_factory=state.factory, sender_factory=FakeSender)
    bridge = AppserviceBridge(
        matrix=matrix,
        store=store,
        connectors=[connector],
        allowed_users={"@alice:example.com"},
        hs_token="hs-secret",
        domain="example.com",
    )

    async def scenario():
        await connector.configure(await connector.login_with_input(LOGIN))
        first = await bridge.sync_connector(connector)
        state.messages[2] = raw_mail(
            sender="Luca Bianchi <luca@example.org>",
            message_id="<reply@x>",
            In_Reply_To="<root@x>",
            References="<root@x>",
        )
        second = await bridge.sync_connector(connector)
        return first, second

    assert asyncio.run(scenario()) == (1, 1)
    room_creations = calls_matching(transport, "POST", "/createRoom")
    assert [call[2]["user_id"] for call in room_creations] == [EMAILBOT]
    invites = calls_matching(transport, "POST", "/invite")
    assert [(call[2]["user_id"], call[3]["user_id"]) for call in invites] == [
        (EMAILBOT, MARTA_GHOST),
        (EMAILBOT, LUCA_GHOST),
    ]
    sends = calls_matching(transport, "PUT", "/send/m.room.message/")
    assert [call[2]["user_id"] for call in sends] == [MARTA_GHOST, LUCA_GHOST]
    assert all("!room1:example.com" in call[1] or "%21room1" in call[1] for call in sends)
    store.close()
