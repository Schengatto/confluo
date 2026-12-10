"""Tests for custom-bridge Matrix Appservice and Subito.it connector."""

from __future__ import annotations

import asyncio
import json
from typing import Any

import httpx
import pytest
from aiohttp.test_utils import TestClient, TestServer

from appservice import AppserviceBridge, create_web_app
from connectors.base import ConnectorError, ConnectorStatus
from connectors.subito import SubitoConnector
from matrix_api import MatrixAppserviceClient
from store import BridgeStore


class FakeMatrixTransport(httpx.AsyncBaseTransport):
    """Records Matrix Client-Server API calls made by the appservice."""

    def __init__(self) -> None:
        self.calls: list[tuple[str, str, dict[str, str], Any]] = []
        self.forbidden_rooms: set[str] = set()
        self.left_rooms: set[str] = set()
        self._room_seq = 0
        self._event_seq = 0

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content.decode("utf-8")) if request.content else {}
        params = dict(request.url.params)
        self.calls.append((request.method, request.url.path, params, body))

        if request.method == "GET" and "/state/m.room.member/" in request.url.path:
            left = any(r in request.url.path or r.replace("!", "%21") in request.url.path for r in self.left_rooms)
            return httpx.Response(200, json={"membership": "leave" if left else "join"})
        if request.url.path == "/_matrix/client/v3/createRoom":
            self._room_seq += 1
            return httpx.Response(200, json={"room_id": f"!room{self._room_seq}:example.com"})
        if "/send/m.room.message/" in request.url.path:
            for room_id in self.forbidden_rooms:
                if f"/rooms/{room_id}/" in request.url.path or f"/rooms/{room_id.replace('!', '%21')}/" in request.url.path:
                    return httpx.Response(403, json={"errcode": "M_FORBIDDEN", "error": "Not in room"})
            self._event_seq += 1
            return httpx.Response(200, json={"event_id": f"$evt{self._event_seq}"})
        return httpx.Response(200, json={})


class FakeStreamTransport(httpx.AsyncBaseTransport):
    """Simulates Stream Chat REST responses for Subito.it."""

    def __init__(self) -> None:
        self.sent_messages: list[tuple[str, dict[str, Any]]] = []
        self.channels_payload: dict[str, Any] = {
            "channels": [
                {
                    "channel": {
                        "cid": "messaging:subito-thread-1",
                        "ad": {
                            "subject": "Bicicletta gravel",
                            "url": "https://www.subito.it/biciclette/gravel-123.htm",
                        },
                    },
                    "members": [
                        {"user": {"id": "me_1", "name": "Lorenzo"}},
                        {"user": {"id": "buyer_42", "name": "Marco"}},
                    ],
                    "messages": [
                        {
                            "id": "ext-msg-1",
                            "text": "Ciao, e' ancora disponibile?",
                            "created_at": "2026-12-09T10:00:00Z",
                            "user": {"id": "buyer_42", "name": "Marco"},
                        }
                    ],
                }
            ]
        }

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        if request.url.path == "/channels":
            return httpx.Response(200, json=self.channels_payload)
        if request.url.path.endswith("/message"):
            body = json.loads(request.content.decode("utf-8"))
            self.sent_messages.append((request.url.path, body))
            return httpx.Response(200, json={"message": {"id": "ext-out-1"}})
        return httpx.Response(404, json={"error": "not found"})


@pytest.fixture
def bridge_env(tmp_path):
    store = BridgeStore(tmp_path / "bridge.db")
    matrix_transport = FakeMatrixTransport()
    matrix_http = httpx.AsyncClient(transport=matrix_transport)
    matrix = MatrixAppserviceClient(
        "http://synapse:8008", "as-secret", "example.com", http_client=matrix_http
    )

    stream_transport = FakeStreamTransport()
    stream_http = httpx.AsyncClient(transport=stream_transport)
    subito = SubitoConnector(
        stream_base_url="https://chat.stream-io-api.com",
        http_client=stream_http,
    )

    bridge = AppserviceBridge(
        matrix=matrix,
        store=store,
        connectors=[subito],
        allowed_users={"@alice:example.com"},
        hs_token="hs-secret",
        domain="example.com",
    )
    return bridge, store, matrix_transport, stream_transport, subito


def test_http_auth_and_user_query(bridge_env):
    async def _run():
        bridge, store, _, _, _ = bridge_env
        app = create_web_app(bridge)
        async with TestClient(TestServer(app)) as client:
            resp = await client.put("/_matrix/app/v1/transactions/1", json={"events": []})
            assert resp.status == 403

            resp = await client.put(
                "/_matrix/app/v1/transactions/1",
                headers={"Authorization": "Bearer hs-secret"},
                json={"events": []},
            )
            assert resp.status == 200

            resp = await client.get(
                "/_matrix/app/v1/users/@subito_42:example.com",
                headers={"Authorization": "Bearer hs-secret"},
            )
            assert resp.status == 200

            resp = await client.get(
                "/_matrix/app/v1/users/@other:example.com",
                headers={"Authorization": "Bearer hs-secret"},
            )
            assert resp.status == 404
        store.close()

    asyncio.run(_run())


def test_bot_invite_login_and_inbound_outbound_bridging(bridge_env):
    async def _run():
        bridge, store, matrix_transport, stream_transport, _ = bridge_env
        await bridge.initialize()

        # 1. User invites @subitobot:example.com to management room
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.member",
                    "room_id": "!mgmt:example.com",
                    "sender": "@alice:example.com",
                    "state_key": "@subitobot:example.com",
                    "content": {"membership": "invite"},
                }
            ]
        )
        assert store.get_management_room("subito", "@alice:example.com") == "!mgmt:example.com"

        # 2. User sends login JSON in management room -> triggers sync & bridges inbound message
        creds = json.dumps({"api_key": "k1", "token": "jwt1", "user_id": "me_1"})
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.message",
                    "room_id": "!mgmt:example.com",
                    "sender": "@alice:example.com",
                    "content": {"msgtype": "m.text", "body": f"login {creds}"},
                }
            ]
        )

        # La prima sync dopo il login gira in background.
        await bridge.drain_background()
        bridged_room = store.get_matrix_room("subito", "messaging:subito-thread-1")
        assert bridged_room == "!room1:example.com"

        sent_texts = [
            (params.get("user_id"), body.get("body"))
            for method, path, params, body in matrix_transport.calls
            if "/send/m.room.message/" in path
        ]
        assert ("@subito_buyer_42:example.com", "Ciao, e' ancora disponibile?") in sent_texts

        # 3. Re-syncing must not duplicate already-seen inbound message
        count_before = len(sent_texts)
        new_count = await bridge.sync_connector(bridge.connectors["subito"])
        assert new_count == 0
        sent_texts_after = [
            1 for _, path, _, _ in matrix_transport.calls if "/send/m.room.message/" in path
        ]
        assert len(sent_texts_after) == count_before

        # 4. User replies in the bridged Matrix room -> forwarded to Stream Chat
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.message",
                    "room_id": bridged_room,
                    "sender": "@alice:example.com",
                    "content": {"msgtype": "m.text", "body": "Si, ancora disponibile!"},
                }
            ]
        )
        assert len(stream_transport.sent_messages) == 1
        path, payload = stream_transport.sent_messages[0]
        assert path == "/channels/messaging/subito-thread-1/message"
        assert payload == {"message": {"text": "Si, ancora disponibile!"}}
        assert store.is_message_seen("subito", "ext-out-1")

        store.close()

    asyncio.run(_run())


def test_sync_recreates_room_on_403(bridge_env) -> None:
    async def _run() -> None:
        bridge, store, matrix_transport, _, subito = bridge_env
        await subito.login_with_input(
            json.dumps(
                {
                    "api_key": "subito-key",
                    "token": "eyJhbGciOiJIUzI1NiJ9.eyJ1c2VyX2lkIjoic2VsbGVyXzEifQ.sig",
                    "user_id": "seller_1",
                }
            )
        )
        store.save_bridged_room(
            connector="subito",
            external_thread_id="messaging:subito-thread-1",
            matrix_room_id="!stale:example.com",
            title="Stale room",
        )
        matrix_transport.forbidden_rooms.add("!stale:example.com")

        new_count = await bridge.sync_connector(subito)
        assert new_count == 1
        new_room = store.get_matrix_room("subito", "messaging:subito-thread-1")
        assert new_room is not None
        assert new_room != "!stale:example.com"
        assert store.is_message_seen("subito", "ext-msg-1")

        store.close()

    asyncio.run(_run())


def test_logout_cancels_in_progress_sync_and_replies_successfully_logged_out(bridge_env) -> None:
    async def _run() -> None:
        bridge, store, matrix_transport, _, subito = bridge_env
        await bridge.initialize()

        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.member",
                    "room_id": "!mgmt:example.com",
                    "sender": "@alice:example.com",
                    "state_key": "@subitobot:example.com",
                    "content": {"membership": "invite"},
                }
            ]
        )

        sync_started = asyncio.Event()
        allow_sync_finish = asyncio.Event()

        async def slow_fetch_updates():
            sync_started.set()
            await allow_sync_finish.wait()
            return [], []

        subito.fetch_updates = slow_fetch_updates  # type: ignore[method-assign]

        creds = json.dumps({"api_key": "k1", "token": "jwt1", "user_id": "me_1"})
        login_task = asyncio.create_task(
            bridge.handle_transaction(
                [
                    {
                        "type": "m.room.message",
                        "room_id": "!mgmt:example.com",
                        "sender": "@alice:example.com",
                        "content": {"msgtype": "m.text", "body": f"login {creds}"},
                    }
                ]
            )
        )
        await sync_started.wait()

        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.message",
                    "room_id": "!mgmt:example.com",
                    "sender": "@alice:example.com",
                    "content": {"msgtype": "m.text", "body": "logout"},
                }
            ]
        )
        allow_sync_finish.set()
        await login_task
        await bridge.drain_background()

        assert not store.get_session("subito")
        sent_texts = [
            body.get("body", "")
            for _, path, _, body in matrix_transport.calls
            if "/send/m.room.message/" in path
        ]
        assert any("successfully logged out" in text.lower() for text in sent_texts)

        store.close()

    asyncio.run(_run())


SUBITO_LOGIN = json.dumps(
    {
        "api_key": "subito-key",
        "token": "eyJhbGciOiJIUzI1NiJ9.eyJ1c2VyX2lkIjoic2VsbGVyXzEifQ.sig",
        "user_id": "seller_1",
    }
)


def test_owner_leaving_a_bridged_room_drops_the_mapping(bridge_env) -> None:
    async def _run() -> None:
        bridge, store, _, _, _ = bridge_env
        store.save_bridged_room("subito", "messaging:subito-thread-1", "!old:example.com")
        await bridge._handle_event(
            {
                "type": "m.room.member",
                "sender": "@alice:example.com",
                "state_key": "@alice:example.com",
                "room_id": "!old:example.com",
                "content": {"membership": "leave"},
            }
        )
        assert store.get_matrix_room("subito", "messaging:subito-thread-1") is None
        store.close()

    asyncio.run(_run())


def test_sync_recreates_abandoned_room_and_backfills_seen_messages(bridge_env) -> None:
    async def _run() -> None:
        bridge, store, matrix_transport, _, subito = bridge_env
        await subito.login_with_input(SUBITO_LOGIN)
        # Stato lasciato da un client che è uscito dalle stanze prima di questa correzione.
        store.save_bridged_room("subito", "messaging:subito-thread-1", "!abandoned:example.com")
        store.mark_message_seen("subito", "ext-msg-1")
        matrix_transport.left_rooms.add("!abandoned:example.com")

        assert await bridge.sync_connector(subito) == 1
        new_room = store.get_matrix_room("subito", "messaging:subito-thread-1")
        assert new_room not in (None, "!abandoned:example.com")
        sends = [c for c in matrix_transport.calls if "/send/m.room.message/" in c[1]]
        assert any(new_room.replace("!", "%21") in c[1] or new_room in c[1] for c in sends)

        # Il recupero avviene una volta sola: il sync successivo non ripubblica.
        assert await bridge.sync_connector(subito) == 0
        store.close()

    asyncio.run(_run())


def test_sync_keeps_rooms_the_owner_is_still_in(bridge_env) -> None:
    async def _run() -> None:
        bridge, store, matrix_transport, _, subito = bridge_env
        await subito.login_with_input(SUBITO_LOGIN)
        store.save_bridged_room("subito", "messaging:subito-thread-1", "!live:example.com")
        store.mark_message_seen("subito", "ext-msg-1")

        assert await bridge.sync_connector(subito) == 0
        assert store.get_matrix_room("subito", "messaging:subito-thread-1") == "!live:example.com"
        assert not [c for c in matrix_transport.calls if c[1].endswith("/createRoom")]
        store.close()

    asyncio.run(_run())


INVITE_EVENT = {
    "type": "m.room.member",
    "room_id": "!mgmt:example.com",
    "sender": "@alice:example.com",
    "state_key": "@subitobot:example.com",
    "content": {"membership": "invite"},
}


def command_event(body: str, event_id: str = "$command1") -> dict[str, Any]:
    return {
        "type": "m.room.message",
        "event_id": event_id,
        "room_id": "!mgmt:example.com",
        "sender": "@alice:example.com",
        "content": {"msgtype": "m.text", "body": body},
    }


def sent_texts(matrix_transport: FakeMatrixTransport) -> list[str]:
    return [
        body["body"]
        for _, path, _, body in matrix_transport.calls
        if "/send/m.room.message/" in path
    ]


def redacted_event_ids(matrix_transport: FakeMatrixTransport) -> list[str]:
    return [
        path.split("/redact/")[1].split("/")[0]
        for method, path, _, _ in matrix_transport.calls
        if method == "PUT" and "/redact/" in path
    ]


def test_background_login_posts_progress_and_success(bridge_env) -> None:
    async def _run() -> None:
        bridge, store, matrix_transport, _, subito = bridge_env
        await bridge.initialize()
        await bridge.handle_transaction([INVITE_EVENT])
        greetings = sent_texts(matrix_transport)
        login_may_finish = asyncio.Event()
        login_finished = asyncio.Event()

        async def slow_login(raw_input: str) -> dict[str, Any]:
            await subito.notify_login_progress("progress-x")
            await login_may_finish.wait()
            login_finished.set()
            return {"token": "t"}

        async def connected_status() -> ConnectorStatus:
            return ConnectorStatus(connected=True, account_label="me@example.org")

        async def no_updates():
            return [], []

        subito.runs_login_in_background = lambda raw_input: True  # type: ignore[method-assign]
        subito.login_with_input = slow_login  # type: ignore[method-assign]
        subito.status = connected_status  # type: ignore[method-assign]
        subito.fetch_updates = no_updates  # type: ignore[method-assign]

        await bridge.handle_transaction([command_event("login microsoft me@example.org")])
        await asyncio.sleep(0)
        await asyncio.sleep(0)

        assert not login_finished.is_set()
        assert redacted_event_ids(matrix_transport) == ["$command1"]
        assert sent_texts(matrix_transport) == [*greetings, "progress-x"]

        login_may_finish.set()
        await bridge.drain_background()

        texts = sent_texts(matrix_transport)[len(greetings) :]
        assert texts[:2] == ["progress-x", "Successfully logged in as `me@example.org`."]
        assert store.get_session("subito") == {"token": "t"}
        await subito.notify_login_progress("after-login")
        assert "after-login" not in sent_texts(matrix_transport)
        store.close()

    asyncio.run(_run())


def test_inline_login_path_unchanged(bridge_env) -> None:
    async def _run() -> None:
        bridge, store, matrix_transport, _, subito = bridge_env
        await bridge.initialize()
        await bridge.handle_transaction([INVITE_EVENT])

        await bridge.handle_transaction([command_event(f"login {SUBITO_LOGIN}")])
        await bridge.drain_background()

        assert redacted_event_ids(matrix_transport) == ["$command1"]
        assert any(text.startswith("Successfully logged in as") for text in sent_texts(matrix_transport))
        store.close()

    asyncio.run(_run())


def stub_background_login(subito, login) -> None:
    subito.runs_login_in_background = lambda raw_input: True  # type: ignore[method-assign]
    subito.login_with_input = login  # type: ignore[method-assign]


def test_logout_cancels_pending_background_login_and_new_login_is_accepted(bridge_env) -> None:
    async def _run() -> None:
        bridge, store, matrix_transport, _, subito = bridge_env
        await bridge.initialize()
        await bridge.handle_transaction([INVITE_EVENT])
        login_cancelled = asyncio.Event()

        async def endless_login(raw_input: str) -> dict[str, Any]:
            try:
                await asyncio.Event().wait()
            except asyncio.CancelledError:
                login_cancelled.set()
                raise
            return {}

        async def quick_login(raw_input: str) -> dict[str, Any]:
            return {"token": "second"}

        async def connected_status() -> ConnectorStatus:
            return ConnectorStatus(connected=True, account_label="me@example.org")

        async def no_updates():
            return [], []

        subito.status = connected_status  # type: ignore[method-assign]
        subito.fetch_updates = no_updates  # type: ignore[method-assign]
        stub_background_login(subito, endless_login)
        await bridge.handle_transaction([command_event("login microsoft me@example.org")])
        await asyncio.sleep(0)

        await bridge.handle_transaction([command_event("logout", "$command2")])
        await bridge.drain_background()

        assert login_cancelled.is_set()
        assert bridge._login_tasks == {}
        assert subito._login_notifier is None
        texts = sent_texts(matrix_transport)
        assert any("Successfully logged out" in text for text in texts)
        assert not any("fallito" in text for text in texts)

        subito.login_with_input = quick_login  # type: ignore[method-assign]
        await bridge.handle_transaction([command_event("login microsoft me@example.org", "$command3")])
        await bridge.drain_background()

        assert store.get_session("subito") == {"token": "second"}
        assert any("Successfully logged in as" in text for text in sent_texts(matrix_transport))
        store.close()

    asyncio.run(_run())


def test_background_login_failure_is_reported_to_the_room(bridge_env) -> None:
    async def _run() -> None:
        bridge, store, matrix_transport, _, subito = bridge_env
        await bridge.initialize()
        await bridge.handle_transaction([INVITE_EVENT])

        async def failing_login(raw_input: str) -> dict[str, Any]:
            raise ConnectorError("boom")

        stub_background_login(subito, failing_login)
        await bridge.handle_transaction([command_event("login microsoft me@example.org")])
        await bridge.drain_background()

        assert f"Login {subito.display_name} fallito: boom" in sent_texts(matrix_transport)
        assert subito._login_notifier is None
        assert bridge._login_tasks == {}
        store.close()

    asyncio.run(_run())


def test_background_failure_when_reporting_is_logged_not_unretrieved(bridge_env, caplog) -> None:
    async def _run() -> None:
        bridge, store, _, _, subito = bridge_env
        await bridge.initialize()
        await bridge.handle_transaction([INVITE_EVENT])

        async def failing_login(raw_input: str) -> dict[str, Any]:
            raise ConnectorError("boom")

        async def broken_send_text(*args: Any, **kwargs: Any) -> None:
            raise RuntimeError("matrix down")

        stub_background_login(subito, failing_login)
        bridge.matrix.send_text = broken_send_text  # type: ignore[method-assign]
        await bridge.handle_transaction([command_event("login microsoft me@example.org")])
        await bridge.drain_background()

        assert "Background task failed: matrix down" in caplog.text
        store.close()

    asyncio.run(_run())


def test_rotated_session_is_saved_when_the_poll_fails(bridge_env) -> None:
    async def _run() -> None:
        bridge, store, _, _, subito = bridge_env
        pending_session = [{"token": "rotated"}]

        async def connected_status() -> ConnectorStatus:
            return ConnectorStatus(connected=True, account_label="me@example.org")

        async def failing_fetch():
            raise ConnectorError("imap down")

        subito.status = connected_status  # type: ignore[method-assign]
        subito.fetch_updates = failing_fetch  # type: ignore[method-assign]
        subito.consume_updated_session = lambda: pending_session.pop() if pending_session else None  # type: ignore[method-assign]

        with pytest.raises(ConnectorError):
            await bridge.sync_connector(subito)

        assert store.get_session("subito") == {"token": "rotated"}
        store.close()

    asyncio.run(_run())
