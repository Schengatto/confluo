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

        if path in (
            "/commerce/message/v1/conversation/v1|2500001|0001",
            "/commerce/message/v1/conversation/v1%7C2500001%7C0001",
        ):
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
    """Simulates eBay /cnt/ViewMessage and /cnt/ViewMessage/ajax/* endpoints."""

    def __init__(self) -> None:
        self.sent_payloads: list[dict[str, Any]] = []
        self.sent_headers: list[dict[str, str]] = []

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        if "s=valid_cookie" not in request.headers.get("cookie", ""):
            return httpx.Response(401, json={"error": "unauthorized"})

        path = request.url.path
        if path == "/cnt/ViewMessage":
            html = (
                '<html><head><title>Messaggi | eBay</title></head>'
                '<body><script>{"srt":"csrf_srt_12345678","userName":"seller_lorenzo"}</script></body></html>'
            )
            return httpx.Response(200, text=html, headers={"content-type": "text/html"})

        if path == "/cnt/ViewMessage/ajax/getAllConversations":
            assert request.headers.get("content-type") == "application/json"
            return httpx.Response(
                200,
                json={
                    "userName": "seller_lorenzo",
                    "modules": {
                        "CONVERSATIONS_MODULE": {
                            "conversations": [
                                {
                                    "conversationId": "web-thread-1",
                                    "conversationType": "FROM_MEMBERS",
                                    "groupType": "CORE",
                                    "conversationTitle": {
                                        "textSpans": [{"text": "buyer_anna · Fotocamera vintage"}]
                                    },
                                    "messagePostedTime": {
                                        "value": {"value": "2026-12-09T12:05:00.000Z"}
                                    },
                                    "unreadMessageCount": 1,
                                    "action": {
                                        "params": {
                                            "conversation_id": "web-thread-1",
                                            "conversation_type": "FROM_MEMBERS",
                                            "group_type": "CORE",
                                            "action_type": "ACT",
                                        }
                                    },
                                },
                                {
                                    "conversationId": "sys-thread-2",
                                    "conversationType": "FROM_EBAY",
                                    "groupType": "CORE",
                                    "conversationTitle": {
                                        "textSpans": [{"text": "Avviso sicurezza"}]
                                    },
                                    "messagePostedTime": {
                                        "value": {"value": "2026-12-09T12:10:00.000Z"}
                                    },
                                    "unreadMessageCount": 0,
                                    "action": {
                                        "params": {
                                            "conversation_id": "sys-thread-2",
                                            "conversation_type": "FROM_EBAY",
                                            "group_type": "CORE",
                                            "action_type": "ACT",
                                        }
                                    },
                                },
                            ]
                        }
                    },
                },
            )

        if path == "/cnt/ViewMessage/ajax/conversation":
            assert request.headers.get("content-type") == "application/json"
            conv_id = request.url.params.get("conversation_id")
            if conv_id == "web-thread-1":
                return httpx.Response(
                    200,
                    json={
                        "userName": "seller_lorenzo",
                        "modules": {
                            "MESSAGES_MODULE": {
                                "messages": [
                                    {
                                        "messageId": "wm-1",
                                        "messageText": {"textSpans": [{"text": "Disponibile?"}]},
                                        "messagePostedTime": {
                                            "value": {"value": "2026-12-09T12:00:00.000Z"}
                                        },
                                        "messageAlignment": "LEFT",
                                        "contactName": {"textSpans": [{"text": "buyer_anna"}]},
                                    },
                                    {
                                        "messageId": "wm-2",
                                        "messageText": "Si, disponibile!",
                                        "messagePostedTime": {
                                            "value": {"value": "2026-12-09T12:05:00.000Z"}
                                        },
                                        "messageAlignment": "RIGHT",
                                        "contactName": {"textSpans": [{"text": "seller_lorenzo"}]},
                                    },
                                ]
                            }
                        },
                    },
                )
            if conv_id == "sys-thread-2":
                return httpx.Response(
                    200,
                    json={
                        "userName": "seller_lorenzo",
                        "modules": {
                            "SYSTEM_MESSAGES_MODULE": {
                                "conversationId": "sys-thread-2",
                                "messageText": "<html><body><p>Nuovo accesso rilevato.</p><p>Tutto ok.</p></body></html>",
                            }
                        },
                    },
                )

        if path == "/cnt/ViewMessage/ajax/send_message":
            payload = json.loads(request.content.decode("utf-8"))
            self.sent_payloads.append(payload)
            self.sent_headers.append(dict(request.headers))
            return httpx.Response(
                200,
                json={
                    "moduleFragments": {
                        "MessagesModuleFragment": {
                            "messages": [{"messageId": "wm-out-42"}]
                        }
                    }
                },
            )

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
        assert len(threads) == 2
        assert threads[0].id == "web-thread-1"
        assert "buyer_anna" in threads[0].title
        assert threads[1].id == "sys-thread-2"
        assert "eBay" in threads[1].title

        assert len(messages) == 3
        assert messages[0].text == "Disponibile?"
        assert messages[0].sender.id == "buyer_anna"
        assert messages[0].sender.is_self is False
        assert messages[1].text == "Si, disponibile!"
        assert messages[1].sender.is_self is True
        assert "Nuovo accesso rilevato." in messages[2].text
        assert messages[2].sender.display_name == "eBay"

        out_id = await ebay.send_message("web-thread-1", "Spedisco domani")
        assert out_id == "wm-out-42"
        assert transport.sent_payloads[0]["conversationId"] == "web-thread-1"
        assert transport.sent_payloads[0]["messageText"] == "Spedisco domani"
        assert transport.sent_payloads[0]["groupType"] == "CORE"
        assert transport.sent_headers[0]["srt"] == "csrf_srt_12345678"

    asyncio.run(_run())


def test_ebay_official_openapi_schema_fields():
    """Verifies parsing of the real eBay Commerce Message v1 OpenAPI response fields."""

    class OfficialSchemaTransport(httpx.AsyncBaseTransport):
        async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
            path = request.url.path
            if path == "/commerce/message/v1/conversation":
                return httpx.Response(
                    200,
                    json={
                        "limit": 50,
                        "offset": 0,
                        "total": 1,
                        "conversations": [
                            {
                                "conversationId": "v1|999|1",
                                "conversationTitle": "Fotocamera Leica M6",
                                "conversationType": "FROM_MEMBERS",
                                "conversationStatus": "ACTIVE",
                                "createdDate": "2026-12-09T10:00:00.000Z",
                                "referenceId": "33445566",
                                "referenceType": "LISTING",
                                "unreadCount": 1,
                                "latestMessage": {
                                    "messageId": "m-2",
                                    "messageBody": "Posso ritirare a mano?",
                                    "createdDate": "2026-12-09T10:05:00.000Z",
                                    "senderUsername": "buyer_giulia",
                                    "recipientUsername": "seller_lorenzo",
                                    "readStatus": False,
                                },
                            }
                        ],
                    },
                )
            if path in (
                "/commerce/message/v1/conversation/v1|999|1",
                "/commerce/message/v1/conversation/v1%7C999%7C1",
            ):
                return httpx.Response(
                    200,
                    json={
                        "conversationTitle": "Fotocamera Leica M6",
                        "conversationType": "FROM_MEMBERS",
                        "conversationStatus": "ACTIVE",
                        "messages": [
                            {
                                "messageId": "m-1",
                                "messageBody": "Ciao, e ancora disponibile?",
                                "createdDate": "2026-12-09T10:00:00.000Z",
                                "senderUsername": "buyer_giulia",
                                "recipientUsername": "seller_lorenzo",
                                "readStatus": True,
                            },
                            {
                                "messageId": "m-2",
                                "messageBody": "Posso ritirare a mano?",
                                "createdDate": "2026-12-09T10:05:00.000Z",
                                "senderUsername": "buyer_giulia",
                                "recipientUsername": "seller_lorenzo",
                                "readStatus": False,
                                "messageMedia": [
                                    {
                                        "mediaName": "foto.jpg",
                                        "mediaType": "IMAGE",
                                        "mediaUrl": "https://i.ebayimg.com/foto.jpg",
                                    }
                                ],
                            },
                        ],
                    },
                )
            return httpx.Response(404)

    async def _run():
        http = httpx.AsyncClient(transport=OfficialSchemaTransport())
        ebay = EbayConnector(api_base_url="https://api.ebay.com", http_client=http)
        await ebay.configure({"access_token": "tok-1", "username": "seller_lorenzo"})
        threads, messages = await ebay.fetch_updates()
        assert len(threads) == 1
        assert threads[0].id == "v1|999|1"
        assert "buyer_giulia" in threads[0].title
        assert "Fotocamera Leica M6" in threads[0].title
        assert threads[0].topic == "eBay listing 33445566"
        assert len(messages) == 2
        assert messages[0].text == "Ciao, e ancora disponibile?"
        assert messages[0].sender.id == "buyer_giulia"
        assert messages[0].sender.is_self is False
        assert "[foto.jpg](https://i.ebayimg.com/foto.jpg)" in messages[1].text

    asyncio.run(_run())


def test_ebay_web_preserves_custom_user_agent_and_detects_antibot():
    seen_ua: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen_ua.append(request.headers.get("user-agent", ""))
        if request.url.path == "/cnt/ViewMessage":
            return httpx.Response(403, text="Access Denied - Akamai Reference #12345")
        return httpx.Response(404)

    async def _run():
        http = httpx.AsyncClient(transport=httpx.MockTransport(handler))
        ebay = EbayConnector(http_client=http)
        try:
            await ebay.login_with_input(
                json.dumps(
                    {
                        "cookies": "s=abc; nonsession=def",
                        "base_url": "https://www.ebay.it",
                        "user_agent": "Mozilla/5.0 CustomMobileChrome/131.0",
                    }
                )
            )
            assert False, "expected anti-bot RuntimeError"
        except RuntimeError as exc:
            assert "anti-bot" in str(exc).lower()
        assert seen_ua == ["Mozilla/5.0 CustomMobileChrome/131.0"]

    asyncio.run(_run())

