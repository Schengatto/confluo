"""Tests for the Confluo STT backend service."""

from __future__ import annotations

import asyncio
import sys
from pathlib import Path
from typing import Any

import httpx
import pytest
from aiohttp import FormData, web
from aiohttp.test_utils import TestClient, TestServer

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import app as stt_app  # noqa: E402


def _make_mock_transport(
    *,
    whoami_tokens: dict[str, str],
    stt_calls: list[dict[str, Any]],
    stt_response_text: str = "Ciao Alice, ci sentiamo alle 18.",
    stt_response_lang: str = "it",
) -> httpx.MockTransport:
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/_matrix/client/v3/account/whoami":
            auth = request.headers.get("Authorization", "")
            token = auth.removeprefix("Bearer ").strip()
            user_id = whoami_tokens.get(token)
            if not user_id:
                return httpx.Response(401, json={"errcode": "M_UNKNOWN_TOKEN"})
            return httpx.Response(200, json={"user_id": user_id})

        if request.url.path in ("/inference", "/v1/audio/transcriptions"):
            stt_calls.append(
                {
                    "path": request.url.path,
                    "auth": request.headers.get("Authorization"),
                    "body_len": len(request.content),
                }
            )
            return httpx.Response(
                200,
                json={"text": f"  {stt_response_text}  ", "language": stt_response_lang},
            )

        return httpx.Response(404, text="not found")

    return httpx.MockTransport(handler)


def _run(coro):
    return asyncio.run(coro)


def test_detect_provider():
    assert stt_app.detect_provider("http://192.0.2.10:8080/inference") == "whisper_cpp"
    assert stt_app.detect_provider("https://api.openai.com/v1/audio/transcriptions") == "openai"
    assert stt_app.detect_provider("http://custom/stt", "openai") == "openai"
    assert stt_app.detect_provider("http://custom/v1/audio/transcriptions", "whisper_cpp") == "whisper_cpp"


def test_health_and_auth_and_caching(tmp_path):
    async def scenario():
        stt_calls: list[dict[str, Any]] = []
        transport = _make_mock_transport(
            whoami_tokens={"tok-alice": "@alice:example.com", "tok-bob": "@bob:example.com"},
            stt_calls=stt_calls,
        )
        http_client = httpx.AsyncClient(transport=transport)
        cfg = stt_app.SttConfig(
            matrix_homeserver="http://synapse.test",
            stt_url="http://whisper.test/inference",
            db_path=str(tmp_path / "stt.db"),
            convert_wav="false",
        )
        verifier = stt_app.MatrixTokenVerifier(
            homeserver=cfg.matrix_homeserver,
            allowed_users=frozenset({"@alice:example.com", "@bob:example.com"}),
            http_client=http_client,
        )
        whisper = stt_app.WhisperClient(config=cfg, http_client=http_client)
        application = stt_app.create_app(cfg, verifier=verifier, whisper=whisper)

        async with TestClient(TestServer(application)) as client:
            # Health works both with and without /_confluo/stt prefix
            r1 = await client.get("/health")
            assert r1.status == 200
            assert (await r1.json())["provider"] == "whisper_cpp"

            r2 = await client.get("/_confluo/stt/health")
            assert r2.status == 200

            # Unauthenticated request rejected
            r_unauth = await client.get("/_confluo/stt/transcriptions/$ev1")
            assert r_unauth.status == 401

            # Cache miss returns 404
            r_miss = await client.get(
                "/_confluo/stt/transcriptions/$ev1",
                headers={"Authorization": "Bearer tok-alice"},
            )
            assert r_miss.status == 404

            # Transcribe audio (first call hits upstream)
            form = FormData()
            form.add_field("event_id", "$ev1")
            form.add_field("language", "it")
            form.add_field("file", b"RIFF0000WAVEfakeaudio", filename="voice.wav", content_type="audio/wav")
            r_tx = await client.post(
                "/_confluo/stt/transcribe",
                headers={"Authorization": "Bearer tok-alice"},
                data=form,
            )
            assert r_tx.status == 200
            body = await r_tx.json()
            assert body == {
                "event_id": "$ev1",
                "text": "Ciao Alice, ci sentiamo alle 18.",
                "language": "it",
                "cached": False,
            }
            assert len(stt_calls) == 1
            assert stt_calls[0]["path"] == "/inference"

            # Subsequent GET hits cache
            r_hit = await client.get(
                "/_confluo/stt/transcriptions/$ev1",
                headers={"Authorization": "Bearer tok-alice"},
            )
            assert r_hit.status == 200
            assert (await r_hit.json())["cached"] is True

            # Repeat POST with same event_id hits cache (no second upstream call)
            form2 = FormData()
            form2.add_field("event_id", "$ev1")
            form2.add_field("file", b"RIFF0000WAVEfakeaudio", filename="voice.wav")
            r_tx2 = await client.post(
                "/transcribe",
                headers={"Authorization": "Bearer tok-alice"},
                data=form2,
            )
            assert r_tx2.status == 200
            assert (await r_tx2.json())["cached"] is True
            assert len(stt_calls) == 1

            # Cache is isolated per user (Bob cannot read Alice's transcription)
            r_bob = await client.get(
                "/_confluo/stt/transcriptions/$ev1",
                headers={"Authorization": "Bearer tok-bob"},
            )
            assert r_bob.status == 404

        await http_client.aclose()

    _run(scenario())


def test_openai_provider_and_allowed_users_and_limits(tmp_path):
    async def scenario():
        stt_calls: list[dict[str, Any]] = []
        transport = _make_mock_transport(
            whoami_tokens={"tok-alice": "@alice:example.com", "tok-bob": "@bob:example.com"},
            stt_calls=stt_calls,
            stt_response_text="Hello world",
            stt_response_lang="en",
        )
        http_client = httpx.AsyncClient(transport=transport)
        cfg = stt_app.SttConfig(
            matrix_homeserver="http://synapse.test",
            stt_url="https://api.openai.com/v1/audio/transcriptions",
            stt_api_key="sk-secret",
            db_path=str(tmp_path / "stt.db"),
            max_bytes=64,
            allowed_users=frozenset({"@alice:example.com"}),
            convert_wav="false",
        )
        verifier = stt_app.MatrixTokenVerifier(
            homeserver=cfg.matrix_homeserver,
            allowed_users=cfg.allowed_users,
            http_client=http_client,
        )
        whisper = stt_app.WhisperClient(config=cfg, http_client=http_client)
        application = stt_app.create_app(cfg, verifier=verifier, whisper=whisper)

        async with TestClient(TestServer(application)) as client:
            # Bob is forbidden by ALLOWED_USERS
            r_forb = await client.get(
                "/transcriptions/$ev1",
                headers={"Authorization": "Bearer tok-bob"},
            )
            assert r_forb.status == 403

            # Oversized upload rejected with 413
            big_form = FormData()
            big_form.add_field("file", b"x" * 100, filename="big.ogg")
            r_big = await client.post(
                "/transcribe",
                headers={"Authorization": "Bearer tok-alice"},
                data=big_form,
            )
            assert r_big.status == 413

            # Valid OpenAI request sends Authorization header
            ok_form = FormData()
            ok_form.add_field("file", b"small-ogg-bytes", filename="voice.ogg", content_type="audio/ogg")
            r_ok = await client.post(
                "/transcribe",
                headers={"Authorization": "Bearer tok-alice"},
                data=ok_form,
            )
            assert r_ok.status == 200
            assert (await r_ok.json())["text"] == "Hello world"
            assert stt_calls[0]["path"] == "/v1/audio/transcriptions"
            assert stt_calls[0]["auth"] == "Bearer sk-secret"

        await http_client.aclose()

    _run(scenario())


def test_empty_allowlist_rejects_every_user():
    async def scenario():
        transport = _make_mock_transport(
            whoami_tokens={"tok-alice": "@alice:example.com"},
            stt_calls=[],
        )
        async with httpx.AsyncClient(transport=transport) as http_client:
            verifier = stt_app.MatrixTokenVerifier(
                homeserver="http://synapse.test",
                http_client=http_client,
            )
            with pytest.raises(web.HTTPForbidden):
                await verifier.verify("tok-alice")

    asyncio.run(scenario())
