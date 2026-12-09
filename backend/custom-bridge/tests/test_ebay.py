"""Tests for eBay Message API connector and AppserviceBridge integration."""

from __future__ import annotations

import asyncio
import json
from typing import Any

import httpx
from aiohttp.test_utils import TestClient, TestServer

from appservice import AppserviceBridge, create_web_app
from connectors.ebay import EbayConnector
from matrix_api import MatrixAppserviceClient
from store import BridgeStore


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
            return httpx.Response(200, json={"room_id": f"!ebayroom{self._room_seq}:example.com"})
        if "/send/m.room.message/" in request.url.path:
            self._event_seq += 1
            return httpx.Response(200, json={"event_id": f"$ebaye_{self._event_seq}"})
        return httpx.Response(200, json={})


class FakeEbayTransport(httpx.AsyncBaseTransport):
    """Simulates eBay OAuth2 and Commerce Message API responses."""

    def __init__(self, *, require_refresh: bool = False) -> None:
        self.require_refresh = require_refresh
        self.refreshed = False
        self.sent_messages: list[dict[str, Any]] = []

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        path = request.url.path

        if path == "/identity/v1/oauth2/token":
            body_text = request.content.decode("utf-8")
            if "grant_type=authorization_code" in body_text:
                return httpx.Response(
                    200,
                    json={
                        "access_token": "ebay-access-from-code",
                        "refresh_token": "ebay-refresh-1",
                        "expires_in": 7200,
                    },
                )
            if "grant_type=refresh_token" in body_text:
                self.refreshed = True
                return httpx.Response(
                    200,
                    json={
                        "access_token": "ebay-access-refreshed",
                        "refresh_token": "ebay-refresh-2",
                        "expires_in": 7200,
                    },
                )
            return httpx.Response(400, json={"error": "unsupported_grant_type"})

        auth = request.headers.get("Authorization", "")
        if self.require_refresh and auth == "Bearer expired-token":
            return httpx.Response(401, json={"errors": [{"message": "Invalid access token"}]})

        if path == "/commerce/message/v1/conversation":
            return httpx.Response(
                200,
                json={
                    "limit": 50,
                    "offset": 0,
                    "total": 1,
                    "conversations": [
                        {
                            "conversationId": "v1|2500001|0001",
                            "conversationType": "FROM_MEMBERS",
                            "conversationStatus": "ACTIVE",
                            "participants": [{"username": "buyer_mario"}],
                            "reference": {
                                "referenceType": "LISTING",
                                "referenceId": "1234567890",
                            },
                        }
                    ],
                },
            )

        if path == "/commerce/message/v1/conversation/v1|2500001|0001":
            return httpx.Response(
                200,
                json={
                    "conversationId": "v1|2500001|0001",
                    "conversationType": "FROM_MEMBERS",
                    "messages": [
                        {
                            "messageId": "m1|100",
                            "messageText": "Ciao, spedisci in Italia?",
                            "sentDate": "2026-12-09T11:00:00.000Z",
                            "sender": {"username": "buyer_mario"},
                            "recipient": {"username": "seller_lorenzo"},
                        },
                        {
                            "messageId": "m1|101",
                            "messageText": "Certo, spedizione tracciata!",
                            "sentDate": "2026-12-09T11:05:00.000Z",
                            "sender": {"username": "seller_lorenzo"},
                            "recipient": {"username": "buyer_mario"},
                        },
                    ],
                },
            )

        if path == "/commerce/message/v1/send_message":
            body = json.loads(request.content.decode("utf-8"))
            self.sent_messages.append(body)
            return httpx.Response(201, json={"messageId": "m1|200"})

        return httpx.Response(404, json={"error": "not found"})


def test_ebay_user_query_and_bridging(tmp_path):
    async def _run():
        store = BridgeStore(tmp_path / "bridge.db")
        matrix_transport = FakeMatrixTransport()
        matrix_http = httpx.AsyncClient(transport=matrix_transport)
        matrix = MatrixAppserviceClient(
            "http://synapse:8008", "as-secret", "example.com", http_client=matrix_http
        )

        ebay_transport = FakeEbayTransport()
        ebay_http = httpx.AsyncClient(transport=ebay_transport)
        ebay = EbayConnector(api_base_url="https://api.ebay.com", http_client=ebay_http)

        bridge = AppserviceBridge(
            matrix=matrix,
            store=store,
            connectors=[ebay],
            allowed_users={"@alice:example.com"},
            hs_token="hs-secret",
            domain="example.com",
        )
        await bridge.initialize()

        app = create_web_app(bridge)
        async with TestClient(TestServer(app)) as client:
            resp = await client.get(
                "/_matrix/app/v1/users/@ebay_buyer_mario:example.com",
                headers={"Authorization": "Bearer hs-secret"},
            )
            assert resp.status == 200

        # 1. Invite @ebaybot:example.com
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.member",
                    "room_id": "!ebaymgmt:example.com",
                    "sender": "@alice:example.com",
                    "state_key": "@ebaybot:example.com",
                    "content": {"membership": "invite"},
                }
            ]
        )
        assert store.get_management_room("ebay", "@alice:example.com") == "!ebaymgmt:example.com"

        # 2. Login via authorization code exchange
        creds = json.dumps(
            {
                "code": "auth-code-123",
                "redirect_uri": "Lorenzo_RuName",
                "client_id": "cid",
                "client_secret": "csec",
                "username": "seller_lorenzo",
            }
        )
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.message",
                    "room_id": "!ebaymgmt:example.com",
                    "sender": "@alice:example.com",
                    "content": {"msgtype": "m.text", "body": f"login {creds}"},
                }
            ]
        )

        # La prima sync dopo il login gira in background.
        await bridge.drain_background()
        bridged_room = store.get_matrix_room("ebay", "v1|2500001|0001")
        assert bridged_room == "!ebayroom1:example.com"

        sent_texts = [
            (params.get("user_id"), body.get("body"))
            for _, path, params, body in matrix_transport.calls
            if "/send/m.room.message/" in path
        ]
        assert ("@ebay_buyer_mario:example.com", "Ciao, spedisci in Italia?") in sent_texts
        # Self message must not be echoed as a ghost message
        assert all(uid != "@ebay_seller_lorenzo:example.com" for uid, _ in sent_texts)

        # 3. Reply from Matrix -> eBay send_message
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.message",
                    "room_id": bridged_room,
                    "sender": "@alice:example.com",
                    "content": {"msgtype": "m.text", "body": "Spedisco domani!"},
                }
            ]
        )
        assert ebay_transport.sent_messages == [
            {"conversationId": "v1|2500001|0001", "messageText": "Spedisco domani!"}
        ]
        assert store.is_message_seen("ebay", "m1|200")

        store.close()

    asyncio.run(_run())


def test_ebay_auto_refresh_on_401():
    async def _run():
        transport = FakeEbayTransport(require_refresh=True)
        http = httpx.AsyncClient(transport=transport)
        ebay = EbayConnector(api_base_url="https://api.ebay.com", http_client=http)
        await ebay.configure(
            {
                "access_token": "expired-token",
                "refresh_token": "ebay-refresh-1",
                "client_id": "cid",
                "client_secret": "csec",
                "username": "seller_lorenzo",
            }
        )
        threads, messages = await ebay.fetch_updates()
        assert transport.refreshed is True
        assert ebay.access_token == "ebay-access-refreshed"
        assert len(threads) == 1
        assert len(messages) == 2

    asyncio.run(_run())


def test_ebay_oauth_authorize_url_in_login_help(monkeypatch):
    monkeypatch.setenv("EBAY_CLIENT_ID", "my-client-id")
    monkeypatch.setenv("EBAY_REDIRECT_URI", "Lorenzo_RuName")
    ebay = EbayConnector(api_base_url="https://api.ebay.com")
    url = ebay.oauth_authorize_url()
    assert url is not None
    assert url.startswith("https://auth.ebay.com/oauth2/authorize?")
    assert "client_id=my-client-id" in url
    assert "redirect_uri=Lorenzo_RuName" in url
    assert "response_type=code" in url
    assert url in ebay.login_help


class FakeEbayWebTransport(httpx.AsyncBaseTransport):
    """Simulates eBay web inbox and messaging endpoints with session cookies."""

    def __init__(self) -> None:
        self.sent_payloads: list[dict[str, Any]] = []

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        if "s=valid_cookie" not in request.headers.get("cookie", ""):
            return httpx.Response(401, json={"error": "unauthorized"})

        path = request.url.path
        if path == "/mesg/inbox":
            html = (
                '<html><head><meta name="srt" value="csrf_srt_12345678"></head>'
                '<body><script>window.__USER__={"userId":"seller_lorenzo"};</script></body></html>'
            )
            return httpx.Response(200, text=html, headers={"content-type": "text/html"})

        if path == "/mesg/api/threads":
            return httpx.Response(
                200,
                json={
                    "threads": [
                        {
                            "threadId": "web-thread-1",
                            "otherPartyUsername": "buyer_anna",
                            "itemTitle": "Fotocamera vintage",
                            "itemId": "998877",
                            "messages": [
                                {
                                    "messageId": "wm-1",
                                    "messageText": "Disponibile?",
                                    "sentDate": "2026-12-09T12:00:00Z",
                                    "senderUsername": "buyer_anna",
                                },
                                {
                                    "messageId": "wm-2",
                                    "messageText": "Si, disponibile!",
                                    "sentDate": "2026-12-09T12:05:00Z",
                                    "senderUsername": "seller_lorenzo",
                                    "isSelf": True,
                                },
                            ],
                        }
                    ]
                },
            )

        if path == "/mesg/api/send":
            payload = json.loads(request.content.decode("utf-8"))
            self.sent_payloads.append(payload)
            return httpx.Response(200, json={"messageId": "wm-out-42"})

        return httpx.Response(404, json={"error": "not found"})


def test_ebay_web_cookie_login_fetch_and_send():
    async def _run():
        transport = FakeEbayWebTransport()
        http = httpx.AsyncClient(transport=transport)
        ebay = EbayConnector(http_client=http)

        session = await ebay.login_with_input(
            json.dumps(
                {
                    "cookies": "s=valid_cookie; nonsession=abc",
                    "base_url": "https://www.ebay.it",
                }
            )
        )
        assert session["cookies"] == "s=valid_cookie; nonsession=abc"
        assert ebay.csrf_token == "csrf_srt_12345678"
        assert ebay.username == "seller_lorenzo"

        status = await ebay.status()
        assert status.connected is True
        assert "eBay Web Session" in status.detail

        threads, messages = await ebay.fetch_updates()
        assert len(threads) == 1
        assert threads[0].id == "web-thread-1"
        assert "buyer_anna" in threads[0].title
        assert len(messages) == 2
        assert messages[0].sender.is_self is False
        assert messages[1].sender.is_self is True

        out_id = await ebay.send_message("web-thread-1", "Spedisco domani")
        assert out_id == "wm-out-42"
        assert transport.sent_payloads[0]["threadId"] == "web-thread-1"
        assert transport.sent_payloads[0]["srt"] == "csrf_srt_12345678"

    asyncio.run(_run())

