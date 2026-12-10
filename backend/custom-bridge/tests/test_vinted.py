"""Tests for VintedConnector and AppserviceBridge Vinted integration."""

from __future__ import annotations

import asyncio
import base64
import json
from typing import Any

import httpx
import pytest
from aiohttp.test_utils import TestClient, TestServer

from appservice import AppserviceBridge, create_web_app
from connectors.vinted import VintedConnector
from matrix_api import MatrixAppserviceClient
from store import BridgeStore


def _make_jwt(sub: str) -> str:
    header = base64.urlsafe_b64encode(b'{"alg":"HS256","typ":"JWT"}').decode().rstrip("=")
    payload = base64.urlsafe_b64encode(json.dumps({"sub": sub}).encode()).decode().rstrip("=")
    return f"{header}.{payload}.sig"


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
            return httpx.Response(200, json={"room_id": f"!vroom{self._room_seq}:example.com"})
        if "/send/m.room.message/" in request.url.path:
            self._event_seq += 1
            return httpx.Response(200, json={"event_id": f"$vevt{self._event_seq}"})
        return httpx.Response(200, json={})


class FakeVintedTransport(httpx.AsyncBaseTransport):
    """Simulates Vinted v2 web inbox, conversation detail, CSRF, and anti-bot responses."""

    def __init__(self) -> None:
        self.sent_messages: list[tuple[str, dict[str, Any], dict[str, str]]] = []
        self.block_antibot = False
        self.csrf_token = "csrf-tok-123"
        self.inbox_payload: dict[str, Any] = {
            "conversations": [
                {
                    "id": 98765,
                    "opposite_user": {"id": 555, "login": "giulia_vintage"},
                    "item": {
                        "title": "Giacca denim",
                        "path": "/items/112233-giacca-denim",
                    },
                }
            ]
        }
        self.conversation_payload: dict[str, Any] = {
            "conversation": {
                "id": 98765,
                "messages": [
                    {
                        "id": 1001,
                        "user_id": 555,
                        "body": "Ciao! Spedisci oggi?",
                        "created_at_ts": "2026-12-09T11:00:00Z",
                    },
                    {
                        "id": 1002,
                        "user_id": 777,
                        "body": "Si, spedisco nel pomeriggio.",
                        "created_at_ts": "2026-12-09T11:05:00Z",
                    },
                ],
            }
        }

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        if self.block_antibot:
            return httpx.Response(
                403,
                headers={"x-datadome": "protected"},
                text="<html>DataDome captcha-delivery</html>",
            )

        if request.url.path == "/":
            return httpx.Response(
                200,
                text=f'<html><script>self.__next_f.push([1,"{{\\"CSRF_TOKEN\\":\\"{self.csrf_token}\\"}}"])</script></html>',
            )
        if request.url.path == "/api/v2/inbox":
            return httpx.Response(200, json=self.inbox_payload)
        if request.url.path == "/api/v2/conversations/98765":
            return httpx.Response(200, json=self.conversation_payload)
        if request.url.path == "/api/v2/conversations/98765/replies":
            body = json.loads(request.content.decode("utf-8"))
            headers = {k.lower(): v for k, v in request.headers.items()}
            self.sent_messages.append((request.url.path, body, headers))
            return httpx.Response(200, json={"reply": {"id": 2001}})
        return httpx.Response(404, json={"error": "not found"})


@pytest.fixture
def vinted_env(tmp_path):
    store = BridgeStore(tmp_path / "bridge.db")
    matrix_transport = FakeMatrixTransport()
    matrix_http = httpx.AsyncClient(transport=matrix_transport)
    matrix = MatrixAppserviceClient(
        "http://synapse:8008", "as-secret", "example.com", http_client=matrix_http
    )

    vinted_transport = FakeVintedTransport()
    vinted_http = httpx.AsyncClient(transport=vinted_transport)
    vinted = VintedConnector(
        base_url="https://www.vinted.it",
        http_client=vinted_http,
    )

    bridge = AppserviceBridge(
        matrix=matrix,
        store=store,
        connectors=[vinted],
        allowed_users={"@alice:example.com"},
        hs_token="hs-secret",
        domain="example.com",
    )
    return bridge, store, matrix_transport, vinted_transport, vinted


def test_vinted_user_query(vinted_env):
    async def _run():
        bridge, store, _, _, _ = vinted_env
        app = create_web_app(bridge)
        async with TestClient(TestServer(app)) as client:
            resp = await client.get(
                "/_matrix/app/v1/users/@vinted_555:example.com",
                headers={"Authorization": "Bearer hs-secret"},
            )
            assert resp.status == 200

            resp = await client.get(
                "/_matrix/app/v1/users/@vintedbot:example.com",
                headers={"Authorization": "Bearer hs-secret"},
            )
            assert resp.status == 200
        store.close()

    asyncio.run(_run())


def test_vinted_invite_login_inbound_and_outbound(vinted_env):
    async def _run():
        bridge, store, matrix_transport, vinted_transport, vinted = vinted_env
        await bridge.initialize()

        # 1. Invite @vintedbot:example.com
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.member",
                    "room_id": "!vmgmt:example.com",
                    "sender": "@alice:example.com",
                    "state_key": "@vintedbot:example.com",
                    "content": {"membership": "invite"},
                }
            ]
        )
        assert store.get_management_room("vinted", "@alice:example.com") == "!vmgmt:example.com"

        # 2. Login via login-cookie -> extracts JWT user_id=777, CSRF token, and syncs
        jwt = _make_jwt("777")
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.message",
                    "room_id": "!vmgmt:example.com",
                    "sender": "@alice:example.com",
                    "content": {
                        "msgtype": "m.text",
                        "body": f"login-cookie access_token_web={jwt}; _vinted_fr_session=sess1",
                    },
                }
            ]
        )
        assert vinted.user_id == "777"
        assert vinted.csrf_token == "csrf-tok-123"

        # La prima sync dopo il login gira in background.
        await bridge.drain_background()
        bridged_room = store.get_matrix_room("vinted", "98765")
        assert bridged_room == "!vroom1:example.com"

        sent_texts = [
            (params.get("user_id"), body.get("body"))
            for _, path, params, body in matrix_transport.calls
            if "/send/m.room.message/" in path
        ]
        # Both peer and self messages (sent on Vinted web/app) are bridged
        assert ("@vinted_555:example.com", "Ciao! Spedisci oggi?") in sent_texts
        assert ("@vinted_777:example.com", "Si, spedisco nel pomeriggio.") in sent_texts
        assert store.is_message_seen("vinted", "1002")

        # 3. Re-sync must not duplicate
        new_count = await bridge.sync_connector(vinted)
        assert new_count == 0

        # 4. Outbound reply from Matrix room -> POST /api/v2/conversations/98765/replies with x-csrf-token
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.message",
                    "room_id": bridged_room,
                    "sender": "@alice:example.com",
                    "content": {"msgtype": "m.text", "body": "Perfetto, grazie!"},
                }
            ]
        )
        assert len(vinted_transport.sent_messages) == 1
        path, payload, headers = vinted_transport.sent_messages[0]
        assert path == "/api/v2/conversations/98765/replies"
        assert payload == {"reply": {"body": "Perfetto, grazie!", "photo_temp_uuids": None}}
        assert headers.get("x-csrf-token") == "csrf-tok-123"
        assert store.is_message_seen("vinted", "2001")

        store.close()

    asyncio.run(_run())


def test_vinted_antibot_login_error(vinted_env):
    async def _run():
        _, store, _, vinted_transport, vinted = vinted_env
        vinted_transport.block_antibot = True
        with pytest.raises(ValueError, match="anti-bot"):
            await vinted.login_with_input("access_token_web=a.b.c; _vinted_fr_session=s")
        store.close()

    asyncio.run(_run())


def test_vinted_parse_entity_wrapped_messages(vinted_env):
    _, store, _, _, vinted = vinted_env
    vinted.user_id = "777"
    vinted.username = "me"

    incoming = vinted._parse_message(
        msg={
            "entity_type": "message",
            "entity": {"id": 9001, "body": "Ciao, disponibile?", "user_id": 555},
            "created_at_ts": "2026-12-10T14:19:18+01:00",
        },
        thread_id="502083706425",
        peer_id="555",
        peer_name="giulia_vintage",
    )
    assert incoming is not None
    assert incoming.id == "9001"
    assert incoming.text == "Ciao, disponibile?"
    assert incoming.sender.id == "555"
    assert incoming.sender.is_self is False

    outgoing = vinted._parse_message(
        msg={
            "entity_type": "message",
            "entity": {"id": 9002, "body": "Sì, ancora disponibile", "user_id": 777},
            "created_at_ts": "2026-12-10T14:20:00+01:00",
        },
        thread_id="502083706425",
        peer_id="555",
        peer_name="giulia_vintage",
    )
    assert outgoing is not None
    assert outgoing.id == "9002"
    assert outgoing.sender.id == "777"
    assert outgoing.sender.is_self is True

    action = vinted._parse_message(
        msg={
            "entity_type": "action_message",
            "entity": {"title": "Offerta accettata", "subtitle": "Paga entro 24h"},
            "created_at_ts": "2026-12-10T14:21:00+01:00",
        },
        thread_id="502083706425",
        peer_id="555",
        peer_name="giulia_vintage",
    )
    assert action is not None
    assert action.id.startswith("502083706425:action_message:")
    assert action.text == "[Offerta accettata] Paga entro 24h"

    store.close()


def test_vinted_auto_refreshes_expired_access_token_on_401(tmp_path):
    class RefreshingVintedTransport(httpx.AsyncBaseTransport):
        def __init__(self) -> None:
            self.refresh_calls = 0

        async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
            cookie_hdr = request.headers.get("cookie", "")
            if request.url.path == "/web/api/auth/refresh":
                self.refresh_calls += 1
                return httpx.Response(
                    200,
                    headers=[
                        ("set-cookie", "access_token_web=new.jwt.tok; Path=/; Domain=.vinted.it"),
                        ("set-cookie", "refresh_token_web=ref2; Path=/; Domain=.vinted.it"),
                    ],
                )
            if request.url.path == "/api/v2/inbox":
                if "access_token_web=new.jwt.tok" not in cookie_hdr:
                    return httpx.Response(401, json={"code": 100})
                return httpx.Response(200, json={"conversations": []})
            return httpx.Response(404)

    async def _run():
        store = BridgeStore(tmp_path / "bridge.db")
        matrix_http = httpx.AsyncClient(transport=FakeMatrixTransport())
        matrix = MatrixAppserviceClient(
            "http://synapse:8008", "as-secret", "example.com", http_client=matrix_http
        )
        transport = RefreshingVintedTransport()
        vinted = VintedConnector(
            base_url="https://www.vinted.it",
            http_client=httpx.AsyncClient(transport=transport),
        )
        await vinted.configure(
            {"cookies": "access_token_web=old.jwt.tok; refresh_token_web=ref1", "user_id": "777"}
        )
        bridge = AppserviceBridge(
            matrix=matrix,
            store=store,
            connectors=[vinted],
            allowed_users={"@alice:example.com"},
            hs_token="hs-secret",
            domain="example.com",
        )
        await bridge.sync_connector(vinted)
        assert transport.refresh_calls == 1
        saved = store.get_session("vinted")
        assert "access_token_web=new.jwt.tok" in saved["cookies"]
        assert "refresh_token_web=ref2" in saved["cookies"]
        store.close()

    asyncio.run(_run())
