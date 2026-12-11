"""Tests for custom-bridge robustness: dedup, single-flight, backoff, auth, cookies, SSRF."""

from __future__ import annotations

import asyncio
import json
from typing import Any

import httpx
import pytest
from aiohttp.test_utils import TestClient, TestServer

from appservice import AppserviceBridge, create_web_app, poll_once
from connectors.base import SessionExpiredError, validate_portal_base_url
from connectors.ebay import EbayConnector
from connectors.subito import SubitoConnector
from connectors.vinted import VintedConnector
from matrix_api import MatrixAppserviceClient
from store import BridgeStore

MGMT_ROOM = "!mgmt:example.com"
ALICE = "@alice:example.com"


class RecordingMatrixTransport(httpx.AsyncBaseTransport):
    def __init__(self, *, redact_status: int = 200) -> None:
        self.calls: list[tuple[str, str, dict[str, str], Any]] = []
        self.redact_status = redact_status
        self._seq = 0

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        body = json.loads(request.content.decode("utf-8")) if request.content else {}
        self.calls.append((request.method, request.url.path, dict(request.url.params), body))
        self._seq += 1
        if request.url.path == "/_matrix/client/v3/createRoom":
            return httpx.Response(200, json={"room_id": f"!room{self._seq}:example.com"})
        if "/redact/" in request.url.path:
            if self.redact_status != 200:
                return httpx.Response(self.redact_status, json={"errcode": "M_FORBIDDEN"})
            return httpx.Response(200, json={"event_id": f"$red{self._seq}"})
        if "/send/m.room.message/" in request.url.path:
            return httpx.Response(200, json={"event_id": f"$evt{self._seq}"})
        return httpx.Response(200, json={})

    def sent_texts(self) -> list[str]:
        return [
            str(body.get("body", ""))
            for _, path, _, body in self.calls
            if "/send/m.room.message/" in path
        ]


class StreamTransport(httpx.AsyncBaseTransport):
    def __init__(self) -> None:
        self.sent: list[dict[str, Any]] = []
        self.channel_calls = 0
        self.status = 200

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        if request.url.path == "/channels":
            self.channel_calls += 1
            if self.status != 200:
                return httpx.Response(self.status, json={"message": "expired"})
            return httpx.Response(200, json={"channels": []})
        if request.url.path.endswith("/message"):
            self.sent.append(json.loads(request.content.decode("utf-8")))
            return httpx.Response(200, json={"message": {"id": f"out-{len(self.sent)}"}})
        return httpx.Response(404)


def make_bridge(tmp_path, *, allowed=frozenset({ALICE}), redact_status: int = 200, store=None):
    store = store or BridgeStore(tmp_path / "bridge.db")
    matrix_transport = RecordingMatrixTransport(redact_status=redact_status)
    matrix = MatrixAppserviceClient(
        "http://synapse:8008",
        "as-secret",
        "example.com",
        http_client=httpx.AsyncClient(transport=matrix_transport),
    )
    stream = StreamTransport()
    subito = SubitoConnector(
        stream_base_url="https://chat.stream-io-api.com",
        http_client=httpx.AsyncClient(transport=stream),
    )
    bridge = AppserviceBridge(
        matrix=matrix,
        store=store,
        connectors=[subito],
        allowed_users=set(allowed),
        hs_token="hs-secret",
        domain="example.com",
        poll_interval_s=20,
    )
    return bridge, store, matrix_transport, stream, subito


def msg_event(body: str, room_id: str = MGMT_ROOM, event_id: str = "") -> dict[str, Any]:
    event: dict[str, Any] = {
        "type": "m.room.message",
        "room_id": room_id,
        "sender": ALICE,
        "content": {"msgtype": "m.text", "body": body},
    }
    if event_id:
        event["event_id"] = event_id
    return event


async def login_subito(bridge: AppserviceBridge, subito: SubitoConnector) -> None:
    await subito.configure({"api_key": "k", "token": "t", "user_id": "me"})
    bridge.store.save_management_room("subito", ALICE, MGMT_ROOM)


def test_repeated_transaction_is_processed_once(tmp_path):
    async def _run():
        bridge, store, _, stream, subito = make_bridge(tmp_path)
        await login_subito(bridge, subito)
        store.save_bridged_room("subito", "messaging:t1", "!bridged:example.com")
        events = [msg_event("ciao", room_id="!bridged:example.com")]

        await bridge.handle_transaction(events, txn_id="txn-1")
        await bridge.handle_transaction(events, txn_id="txn-1")
        assert len(stream.sent) == 1

        # The dedup survives a restart (new bridge instance on the same database).
        bridge2, _, _, stream2, subito2 = make_bridge(tmp_path, store=store)
        await login_subito(bridge2, subito2)
        await bridge2.handle_transaction(events, txn_id="txn-1")
        assert stream2.sent == []
        await bridge2.handle_transaction(events, txn_id="txn-2")
        assert len(stream2.sent) == 1
        store.close()

    asyncio.run(_run())


def test_concurrent_retry_of_inflight_transaction_waits_for_first(tmp_path):
    async def _run():
        bridge, store, _, stream, subito = make_bridge(tmp_path)
        await login_subito(bridge, subito)
        store.save_bridged_room("subito", "messaging:t1", "!bridged:example.com")
        events = [msg_event("ciao", room_id="!bridged:example.com")]

        await asyncio.gather(
            bridge.handle_transaction(events, txn_id="txn-9"),
            bridge.handle_transaction(events, txn_id="txn-9"),
        )
        assert len(stream.sent) == 1
        store.close()

    asyncio.run(_run())


def test_sync_command_shares_inflight_poll(tmp_path):
    async def _run():
        bridge, store, matrix_transport, _, subito = make_bridge(tmp_path)
        await login_subito(bridge, subito)

        started = asyncio.Event()
        release = asyncio.Event()
        calls = 0

        async def slow_fetch():
            nonlocal calls
            calls += 1
            started.set()
            await release.wait()
            return [], []

        subito.fetch_updates = slow_fetch  # type: ignore[method-assign]

        poll = asyncio.create_task(poll_once(bridge))
        await started.wait()
        # The transaction returns at once even though a sync is running.
        await asyncio.wait_for(bridge.handle_transaction([msg_event("sync")], txn_id="t-sync"), 1)
        release.set()
        await poll
        await bridge.drain_background()

        assert calls == 1
        assert any("Sincronizzazione completata" in t for t in matrix_transport.sent_texts())
        store.close()

    asyncio.run(_run())


def test_login_message_is_redacted(tmp_path):
    async def _run():
        bridge, store, matrix_transport, _, _ = make_bridge(tmp_path)
        store.save_management_room("subito", ALICE, MGMT_ROOM)
        creds = json.dumps({"api_key": "k", "token": "t", "user_id": "me"})
        await bridge.handle_transaction([msg_event(f"login {creds}", event_id="$secret")])
        await bridge.drain_background()

        redactions = [path for method, path, _, _ in matrix_transport.calls if "/redact/" in path]
        assert len(redactions) == 1
        assert "/redact/$secret/" in redactions[0]
        store.close()

    asyncio.run(_run())


def test_login_message_is_redacted_before_credentials_are_verified(tmp_path):
    async def _run():
        bridge, store, matrix_transport, _, subito = make_bridge(tmp_path)
        store.save_management_room("subito", ALICE, MGMT_ROOM)
        redactions_seen_by_verification: list[int] = []

        async def recording_login(credential_input: str) -> dict[str, Any]:
            redactions_seen_by_verification.append(
                sum("/redact/" in path for _, path, _, _ in matrix_transport.calls)
            )
            raise SessionExpiredError("rejected")

        subito.login_with_input = recording_login
        await bridge.handle_transaction([msg_event("login secret-token", event_id="$secret")])
        await bridge.drain_background()

        assert redactions_seen_by_verification == [1]
        store.close()

    asyncio.run(_run())


def test_login_message_redaction_failure_warns_user(tmp_path):
    async def _run():
        bridge, store, matrix_transport, _, _ = make_bridge(tmp_path, redact_status=403)
        store.save_management_room("subito", ALICE, MGMT_ROOM)
        await bridge.handle_transaction([msg_event("login not-a-valid-token", event_id="$secret")])
        await bridge.drain_background()

        assert any("eliminalo a mano" in t for t in matrix_transport.sent_texts())
        store.close()

    asyncio.run(_run())


def test_empty_allowed_users_authorises_nobody(tmp_path):
    async def _run():
        bridge, store, matrix_transport, _, _ = make_bridge(tmp_path, allowed=frozenset())
        assert not bridge.is_authorized_user(ALICE)
        await bridge.handle_transaction(
            [
                {
                    "type": "m.room.member",
                    "room_id": MGMT_ROOM,
                    "sender": ALICE,
                    "state_key": "@subitobot:example.com",
                    "content": {"membership": "invite"},
                }
            ]
        )
        assert store.get_management_room("subito", ALICE) is None
        assert matrix_transport.calls == []
        store.close()

    asyncio.run(_run())


def test_hs_token_check(tmp_path):
    async def _run():
        bridge, store, _, _, _ = make_bridge(tmp_path)
        app = create_web_app(bridge)
        async with TestClient(TestServer(app)) as client:
            for headers, query in (
                ({"Authorization": "Bearer wrong"}, ""),
                ({"Authorization": "Bearer hs-secre"}, ""),
                ({}, "?access_token=nope"),
            ):
                resp = await client.put(
                    f"/_matrix/app/v1/transactions/a{query}", headers=headers, json={"events": []}
                )
                assert resp.status == 403
            resp = await client.put(
                "/_matrix/app/v1/transactions/b?access_token=hs-secret", json={"events": []}
            )
            assert resp.status == 200
            resp = await client.get("/health")
            assert resp.status == 200

        bridge.hs_token = ""
        async with TestClient(TestServer(create_web_app(bridge))) as client:
            resp = await client.put(
                "/_matrix/app/v1/transactions/c",
                headers={"Authorization": "Bearer "},
                json={"events": []},
            )
            assert resp.status == 403
        store.close()

    asyncio.run(_run())


def test_poll_backoff_and_single_expired_session_notice(tmp_path):
    async def _run():
        bridge, store, matrix_transport, stream, subito = make_bridge(tmp_path)
        await login_subito(bridge, subito)
        stream.status = 401

        await poll_once(bridge)
        assert stream.channel_calls == 1
        assert not bridge.poll_due(subito)
        # Still in backoff: no new request.
        await poll_once(bridge)
        assert stream.channel_calls == 1

        notices = [t for t in matrix_transport.sent_texts() if "scaduta" in t]
        assert len(notices) == 1

        # Backoff grows and the user is not notified again.
        bridge._next_poll_at.clear()
        await poll_once(bridge)
        assert bridge._sync_failures["subito"] == 2
        assert len([t for t in matrix_transport.sent_texts() if "scaduta" in t]) == 1

        # A successful sync resets everything.
        stream.status = 200
        bridge._next_poll_at.clear()
        await poll_once(bridge)
        assert bridge.poll_due(subito)
        assert "subito" not in bridge._sync_failures
        store.close()

    asyncio.run(_run())


def test_backoff_is_exponential_and_capped(tmp_path):
    async def _run():
        bridge, store, _, _, subito = make_bridge(tmp_path)
        delays = []
        for _ in range(12):
            await bridge._record_sync_failure(subito, SessionExpiredError("x"))
            delays.append(bridge._next_poll_at["subito"])
        assert delays == sorted(delays)
        assert bridge._next_poll_at["subito"] - asyncio.get_running_loop().time() <= 30 * 60 + 5
        store.close()

    asyncio.run(_run())


def test_ensure_user_sets_displayname_only_when_changed():
    async def _run():
        transport = RecordingMatrixTransport()
        matrix = MatrixAppserviceClient(
            "http://synapse:8008", "as", "example.com", http_client=httpx.AsyncClient(transport=transport)
        )
        await matrix.ensure_user("subito_1", displayname="Marco")
        await matrix.ensure_user("subito_1", displayname="Marco")
        await matrix.ensure_user("subito_1", displayname="Marco R.")
        puts = [body for method, path, _, body in transport.calls if path.endswith("/displayname")]
        assert puts == [{"displayname": "Marco"}, {"displayname": "Marco R."}]

    asyncio.run(_run())


# --- Cookie handling across redirects (httpx drops manual Cookie headers on redirect) ---


def test_vinted_cookies_survive_redirects():
    seen: list[tuple[str, str]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append((str(request.url), request.headers.get("cookie", "")))
        if request.url.host == "www.vinted.it" and request.url.path == "/api/v2/inbox":
            return httpx.Response(302, headers={"location": "https://vinted.it/api/v2/inbox?page=1"})
        if request.url.host == "vinted.it" and request.url.path == "/api/v2/inbox":
            if "access_token_web=a.b.c" not in request.headers.get("cookie", ""):
                return httpx.Response(401)
            return httpx.Response(200, json={"conversations": []})
        if request.url.path == "/":
            return httpx.Response(200, text='<meta name="csrf-token" content="tok">')
        return httpx.Response(404)

    async def _run():
        client = httpx.AsyncClient(transport=httpx.MockTransport(handler), follow_redirects=True)
        vinted = VintedConnector(base_url="https://www.vinted.it", http_client=client)
        await vinted.login_with_input("access_token_web=a.b.c; _vinted_fr_session=s1")
        threads, messages = await vinted.fetch_updates()
        assert threads == [] and messages == []
        redirected = [cookie for url, cookie in seen if url.startswith("https://vinted.it/")]
        assert redirected and all("_vinted_fr_session=s1" in c for c in redirected)

    asyncio.run(_run())


def test_ebay_web_cookies_survive_redirects():
    def handler(request: httpx.Request) -> httpx.Response:
        cookie = request.headers.get("cookie", "")
        if request.url.path == "/cnt/ViewMessage" and "hop" not in request.url.params:
            return httpx.Response(301, headers={"location": "https://www.ebay.it/cnt/ViewMessage?hop=1"})
        if request.url.path == "/cnt/ViewMessage":
            if "s=valid_cookie" not in cookie:
                return httpx.Response(302, headers={"location": "https://signin.ebay.it/ws"})
            return httpx.Response(200, text='<meta name="srt" content="csrf_srt_12345678">')
        if request.url.host == "signin.ebay.it":
            return httpx.Response(200, text="sign in")
        return httpx.Response(404)

    async def _run():
        client = httpx.AsyncClient(transport=httpx.MockTransport(handler))
        ebay = EbayConnector(http_client=client)
        await ebay.login_with_input(json.dumps({"cookies": "s=valid_cookie; nonsession=x"}))
        assert ebay.csrf_token == "csrf_srt_12345678"
        await ebay.logout()
        assert len(client.cookies) == 0

    asyncio.run(_run())


# --- base_url allowlist (SSRF) ---


@pytest.mark.parametrize(
    "raw,expected",
    [
        ("https://www.vinted.it", "https://www.vinted.it"),
        ("www.vinted.fr/", "https://www.vinted.fr"),
        ("https://vinted.co.uk", "https://vinted.co.uk"),
    ],
)
def test_vinted_base_url_allowlist_accepts_official_domains(raw, expected):
    assert validate_portal_base_url(raw, "vinted") == expected


@pytest.mark.parametrize(
    "raw",
    [
        "http://www.vinted.it",
        "https://vinted.it.evil.com",
        "https://evil.com",
        "http://169.254.169.254",
        "https://www.vinted.it:8443",
        "https://user@www.vinted.it",
        "https://www.vinted.it/redirect?to=x",
        "https://notvinted.it",
    ],
)
def test_vinted_base_url_allowlist_rejects_other_hosts(raw):
    with pytest.raises(ValueError):
        validate_portal_base_url(raw, "vinted")


def test_vinted_login_rejects_foreign_base_url():
    async def _run():
        def handler(request: httpx.Request) -> httpx.Response:  # pragma: no cover - must not be called
            raise AssertionError(f"unexpected request to {request.url}")

        vinted = VintedConnector(http_client=httpx.AsyncClient(transport=httpx.MockTransport(handler)))
        with pytest.raises(ValueError, match="base_url"):
            await vinted.login_with_input(
                json.dumps({"cookies": "access_token_web=a.b.c", "base_url": "http://10.0.0.1"})
            )

    asyncio.run(_run())


def test_ebay_login_rejects_foreign_base_url():
    async def _run():
        def handler(request: httpx.Request) -> httpx.Response:  # pragma: no cover - must not be called
            raise AssertionError(f"unexpected request to {request.url}")

        ebay = EbayConnector(http_client=httpx.AsyncClient(transport=httpx.MockTransport(handler)))
        with pytest.raises(ValueError, match="base_url"):
            await ebay.login_with_input(
                json.dumps({"cookies": "s=1; nonsession=2", "base_url": "https://ebay.example.com"})
            )
        assert validate_portal_base_url("ebay.co.uk", "ebay") == "https://ebay.co.uk"

    asyncio.run(_run())


# --- Fewer requests per poll ---


def test_vinted_fetches_conversation_detail_only_when_updated():
    detail_calls = 0
    updated_at = {"value": "2026-12-09T10:00:00Z"}

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal detail_calls
        if request.url.path == "/api/v2/inbox":
            return httpx.Response(
                200,
                json={
                    "conversations": [
                        {"id": 1, "updated_at": updated_at["value"], "opposite_user": {"id": 5, "login": "g"}}
                    ]
                },
            )
        if request.url.path == "/api/v2/conversations/1":
            detail_calls += 1
            return httpx.Response(
                200, json={"conversation": {"messages": [{"id": 10, "user_id": 5, "body": "ciao"}]}}
            )
        return httpx.Response(404)

    async def _run():
        vinted = VintedConnector(http_client=httpx.AsyncClient(transport=httpx.MockTransport(handler)))
        await vinted.configure({"cookies": "access_token_web=a.b.c", "user_id": "7"})

        _, msgs = await vinted.fetch_updates()
        assert detail_calls == 1 and len(msgs) == 1
        threads, msgs = await vinted.fetch_updates()
        assert detail_calls == 1 and msgs == [] and len(threads) == 1

        updated_at["value"] = "2026-12-09T11:00:00Z"
        await vinted.fetch_updates()
        assert detail_calls == 2

        vinted.invalidate_thread("1")
        await vinted.fetch_updates()
        assert detail_calls == 3

    asyncio.run(_run())


def test_vinted_expired_session_raises_session_expired():
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(401, json={"error": "expired"})

    async def _run():
        vinted = VintedConnector(http_client=httpx.AsyncClient(transport=httpx.MockTransport(handler)))
        await vinted.configure({"cookies": "access_token_web=a.b.c"})
        with pytest.raises(SessionExpiredError):
            await vinted.fetch_updates()

    asyncio.run(_run())
