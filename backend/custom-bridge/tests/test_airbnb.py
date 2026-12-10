"""Tests for AirbnbConnector (Viaduct GraphQL v3) and AppserviceBridge Airbnb integration."""

from __future__ import annotations

import asyncio
import base64
import json
from typing import Any

import httpx
import pytest
from aiohttp.test_utils import TestClient, TestServer

from appservice import AppserviceBridge, create_web_app
from connectors.airbnb import (
    AirbnbConnector,
    DEFAULT_INBOX_HASH,
    DEFAULT_SEND_HASH,
    DEFAULT_THREAD_HASH,
    OP_CREATE_BULK_MESSAGES,
    OP_VIADUCT_INBOX,
    OP_VIADUCT_THREAD,
)
from connectors.base import RateLimitedError, SessionExpiredError
from matrix_api import MatrixAppserviceClient
from store import BridgeStore


def _relay_id(kind: str, numeric: str) -> str:
    return base64.b64encode(f"{kind}:{numeric}".encode("utf-8")).decode("ascii")


class FakeMatrixTransport(httpx.AsyncBaseTransport):
    """Records Matrix Client-Server API calls made by the appservice."""

    def __init__(self) -> None:
        self.calls: list[tuple[str, str, dict[str, str], Any]] = []
        self._room_seq = 0
        self._event_seq = 0

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content.decode("utf-8")) if request.content else {}
        params = dict(request.url.params)
        self.calls.append((request.method, request.url.path, params, body))

        if request.url.path == "/_matrix/client/v3/createRoom":
            self._room_seq += 1
            return httpx.Response(200, json={"room_id": f"!aroom{self._room_seq}:example.com"})
        if "/send/m.room.message/" in request.url.path:
            self._event_seq += 1
            return httpx.Response(200, json={"event_id": f"$aevt{self._event_seq}"})
        return httpx.Response(200, json={})


class FakeAirbnbTransport(httpx.AsyncBaseTransport):
    """Simulates Airbnb v3 Viaduct GraphQL inbox, thread detail, send mutation, and errors."""

    def __init__(self) -> None:
        self.sent_messages: list[tuple[str, dict[str, Any], dict[str, str]]] = []
        self.inbox_calls = 0
        self.thread_calls = 0
        self.block_antibot = False
        self.expire_session = False
        self.require_fresh_csrf = False
        self.api_key = "airbnb_web_api_key_123456"
        self.csrf_token = "airbnb-csrf-123"
        self.thread_gid = _relay_id("MessageThread", "445566")
        self.viewer_gid = _relay_id("Viewer", "777")
        self.peer_gid = _relay_id("User", "888")
        self.me_gid = _relay_id("User", "777")

        self.inbox_payload: dict[str, Any] = {
            "data": {
                "node": {
                    "__typename": "Viewer",
                    "id": self.viewer_gid,
                    "messagingInbox": {
                        "priorityItems": {"edges": []},
                        "inboxItems": {
                            "edges": [
                                {
                                    "node": {
                                        "id": self.thread_gid,
                                        "lastMessageSentAt": "2026-12-09T11:05:00Z",
                                        "unread": True,
                                        "participants": [
                                            {
                                                "id": self.me_gid,
                                                "firstName": "Lorenzo",
                                                "isCurrentUser": True,
                                            },
                                            {
                                                "id": self.peer_gid,
                                                "firstName": "Elena",
                                                "lastName": "Rossi",
                                            },
                                        ],
                                        "listing": {
                                            "id": _relay_id("Listing", "990011"),
                                            "name": "Appartamento vista mare",
                                        },
                                        "messages": {
                                            "edges": [
                                                {
                                                    "node": {
                                                        "id": "msg-3001",
                                                        "sender": {"id": self.peer_gid, "firstName": "Elena"},
                                                        "body": "Ciao! Il check-in e' alle 15:00?",
                                                        "createdAt": "2026-12-09T11:00:00Z",
                                                    }
                                                },
                                                {
                                                    "node": {
                                                        "id": "msg-3002",
                                                        "sender": {"id": self.me_gid, "firstName": "Lorenzo"},
                                                        "body": "Si, ti mando il codice della cassetta.",
                                                        "createdAt": "2026-12-09T11:05:00Z",
                                                    }
                                                },
                                            ]
                                        },
                                    }
                                }
                            ]
                        },
                    },
                }
            }
        }

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        if self.block_antibot:
            return httpx.Response(
                403,
                headers={"cf-mitigated": "challenge"},
                text="<html>Verify you are human - Arkose captcha</html>",
            )
        if self.expire_session and request.url.path.startswith("/api/v3/"):
            return httpx.Response(
                200,
                json={"data": {"node": None}, "errors": [{"message": "UNAUTHENTICATED"}]},
            )

        if request.url.path == "/":
            html = (
                f'<html><head><meta name="csrf-token" content="{self.csrf_token}"></head>'
                f'<script>{{"api_config":{{"key":"{self.api_key}"}}}}</script></html>'
            )
            return httpx.Response(200, text=html)
        if request.url.path == f"/api/v3/{OP_VIADUCT_INBOX}/{DEFAULT_INBOX_HASH}":
            self.inbox_calls += 1
            return httpx.Response(200, json=self.inbox_payload)
        if request.url.path == f"/api/v3/{OP_VIADUCT_THREAD}/{DEFAULT_THREAD_HASH}":
            self.thread_calls += 1
            return httpx.Response(200, json={"data": {"threadData": {"messages": []}}})
        if request.url.path == f"/api/v3/{OP_CREATE_BULK_MESSAGES}/{DEFAULT_SEND_HASH}":
            headers = {k.lower(): v for k, v in request.headers.items()}
            if self.require_fresh_csrf and headers.get("x-csrf-token") != self.csrf_token:
                return httpx.Response(403, json={"error": "invalid_csrf"})
            body = json.loads(request.content.decode("utf-8"))
            self.sent_messages.append((request.url.path, body, headers))
            return httpx.Response(
                200,
                json={"data": {"createBulkMessages": {"messages": [{"id": "msg-4001"}]}}},
            )
        return httpx.Response(404, json={"error": "not found"})


@pytest.fixture
def airbnb_env(tmp_path):
    store = BridgeStore(tmp_path / "bridge.db")
    matrix_transport = FakeMatrixTransport()
    matrix_http = httpx.AsyncClient(transport=matrix_transport)
    matrix = MatrixAppserviceClient(
        "http://synapse:8008", "as-secret", "example.com", http_client=matrix_http
    )

    airbnb_transport = FakeAirbnbTransport()
    airbnb_http = httpx.AsyncClient(transport=airbnb_transport)
    airbnb = AirbnbConnector(
        base_url="https://www.airbnb.it",
        http_client=airbnb_http,
    )

    bridge = AppserviceBridge(
        matrix=matrix,
        store=store,
        connectors=[airbnb],
        allowed_users={"@alice:example.com"},
        hs_token="hs-secret",
        domain="example.com",
    )
    return bridge, store, matrix_transport, airbnb_transport, airbnb


def test_airbnb_user_query(airbnb_env):
    async def _run():
        bridge, store, _, _, _ = airbnb_env
        app = create_web_app(bridge)
        async with TestClient(TestServer(app)) as client:
            resp = await client.get(
                "/_matrix/app/v1/users/@airbnb_888:example.com",
                headers={"Authorization": "Bearer hs-secret"},
            )
            assert resp.status == 200

            resp = await client.get(
                "/_matrix/app/v1/users/@airbnbbot:example.com",
                headers={"Authorization": "Bearer hs-secret"},
            )
            assert resp.status == 200

            resp = await client.get(
                "/_matrix/app/v1/users/@someone_else:example.com",
                headers={"Authorization": "Bearer hs-secret"},
            )
            assert resp.status == 404
        store.close()

    asyncio.run(_run())


def test_airbnb_login_sync_self_messages_and_outbound_reply(airbnb_env):
    async def _run():
        bridge, store, matrix_transport, airbnb_transport, airbnb = airbnb_env
        await bridge.initialize()

        # 1. Invite @airbnbbot to a management room
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.member",
                    "room_id": "!mgmt_airbnb:example.com",
                    "sender": "@alice:example.com",
                    "state_key": "@airbnbbot:example.com",
                    "content": {"membership": "invite"},
                }
            ]
        )

        # 2. Login via JSON payload with web cookies
        login_payload = json.dumps(
            {
                "cookies": "_airbed_session_id=sess123; _aat=opaque-token",
                "base_url": "https://www.airbnb.it",
            }
        )
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.message",
                    "room_id": "!mgmt_airbnb:example.com",
                    "sender": "@alice:example.com",
                    "event_id": "$login_evt",
                    "content": {"msgtype": "m.text", "body": f"login {login_payload}"},
                }
            ]
        )
        await bridge.drain_background()

        assert airbnb.user_id == "777"
        assert airbnb.username == "Lorenzo"
        assert airbnb.api_key == "airbnb_web_api_key_123456"
        assert airbnb.csrf_token == "airbnb-csrf-123"
        assert store.get_session("airbnb") is not None

        # Credentials message must be redacted
        redact_calls = [c for c in matrix_transport.calls if "/redact/" in c[1]]
        assert len(redact_calls) == 1

        # Bridged room created with peer ghost and both peer + self messages bridged
        bridged_room = store.get_matrix_room("airbnb", airbnb_transport.thread_gid)
        assert bridged_room == "!aroom1:example.com"

        sent_texts = [
            (params.get("user_id"), body.get("body"))
            for _, path, params, body in matrix_transport.calls
            if f"/rooms/{bridged_room}/send/m.room.message/" in path
        ]
        assert ("@airbnb_888:example.com", "Ciao! Il check-in e' alle 15:00?") in sent_texts
        assert ("@airbnb_777:example.com", "Si, ti mando il codice della cassetta.") in sent_texts

        # 3. Second sync with unchanged marker yields 0 new messages
        count_second = await bridge.sync_connector(airbnb)
        assert count_second == 0

        # 4. Outbound reply from Matrix user to Airbnb thread
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.message",
                    "room_id": bridged_room,
                    "sender": "@alice:example.com",
                    "content": {"msgtype": "m.text", "body": "Codice: 1234"},
                }
            ]
        )
        assert len(airbnb_transport.sent_messages) == 1
        sent_path, sent_body, sent_headers = airbnb_transport.sent_messages[0]
        assert sent_path == f"/api/v3/{OP_CREATE_BULK_MESSAGES}/{DEFAULT_SEND_HASH}"
        assert sent_body["operationName"] == OP_CREATE_BULK_MESSAGES
        assert sent_body["variables"]["messageThreadId"] == airbnb_transport.thread_gid
        assert sent_body["variables"]["messages"][0]["text"] == {"body": "Codice: 1234"}
        assert sent_headers["x-csrf-token"] == "airbnb-csrf-123"
        assert sent_headers["x-airbnb-api-key"] == "airbnb_web_api_key_123456"
        assert sent_headers["x-airbnb-graphql-platform"] == "web"
        assert store.is_message_seen("airbnb", "msg-4001")

        store.close()

    asyncio.run(_run())


def test_airbnb_rejects_ssrf_base_url(airbnb_env):
    async def _run():
        _, store, _, _, airbnb = airbnb_env
        payload = json.dumps(
            {
                "cookies": "_airbed_session_id=abc",
                "base_url": "https://airbnb.evil.com",
            }
        )
        with pytest.raises(ValueError, match="base_url"):
            await airbnb.login_with_input(payload)
        store.close()

    asyncio.run(_run())


def test_airbnb_antibot_and_session_expired_errors(airbnb_env):
    async def _run():
        _, store, _, airbnb_transport, airbnb = airbnb_env
        await airbnb.configure({"cookies": "_airbed_session_id=abc; _aat=tok"})

        airbnb_transport.block_antibot = True
        with pytest.raises(RateLimitedError):
            await airbnb.fetch_updates()

        airbnb_transport.block_antibot = False
        airbnb_transport.expire_session = True
        with pytest.raises(SessionExpiredError):
            await airbnb.fetch_updates()

        store.close()

    asyncio.run(_run())


def test_airbnb_send_refreshes_csrf_on_403(airbnb_env):
    async def _run():
        _, store, _, airbnb_transport, airbnb = airbnb_env
        await airbnb.configure(
            {
                "cookies": "_airbed_session_id=abc",
                "api_key": "airbnb_web_api_key_123456",
                "csrf_token": "stale-csrf",
            }
        )
        airbnb_transport.require_fresh_csrf = True
        ext_id = await airbnb.send_message(airbnb_transport.thread_gid, "Arrivo alle 16")
        assert ext_id == "msg-4001"
        assert airbnb.csrf_token == "airbnb-csrf-123"
        assert len(airbnb_transport.sent_messages) == 1
        store.close()

    asyncio.run(_run())
