"""Confluo Speech-to-Text (STT) service.

Exposes authenticated HTTP endpoints for transcribing Matrix voice messages
(decrypted client-side, so E2EE rooms work transparently) and caching results
per user in SQLite.

Supported upstream engines:
  - whisper_cpp: whisper.cpp `whisper-server` (/inference)
  - openai:      OpenAI-compatible /v1/audio/transcriptions (OpenAI, Groq, faster-whisper-server)
"""

from __future__ import annotations

import asyncio
import hashlib
import logging
import os
import shutil
import sqlite3
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable, Awaitable

import httpx
from aiohttp import web

logger = logging.getLogger("confluo.stt")

PREFIX = "/_confluo/stt"


def _parse_allowed_users(raw: str) -> frozenset[str]:
    return frozenset(u.strip() for u in raw.split(",") if u.strip())


def detect_provider(url: str, configured: str = "auto") -> str:
    mode = (configured or "auto").strip().lower()
    if mode in ("whisper_cpp", "openai"):
        return mode
    if "/v1/audio/transcriptions" in url:
        return "openai"
    return "whisper_cpp"


@dataclass(frozen=True)
class SttConfig:
    matrix_homeserver: str = "http://synapse:8008"
    stt_url: str = "http://host.docker.internal:8080/inference"
    stt_provider: str = "auto"
    stt_api_key: str = ""
    stt_model: str = "whisper-1"
    stt_language: str = "auto"
    db_path: str = "/data/transcriptions.db"
    max_bytes: int = 25 * 1024 * 1024
    timeout_seconds: float = 120.0
    listen_host: str = "0.0.0.0"
    listen_port: int = 8092
    allowed_users: frozenset[str] = frozenset()
    token_cache_ttl_seconds: float = 300.0
    convert_wav: str = "auto"

    @property
    def resolved_provider(self) -> str:
        return detect_provider(self.stt_url, self.stt_provider)

    @classmethod
    def from_env(cls) -> "SttConfig":
        return cls(
            matrix_homeserver=os.environ.get("MATRIX_HOMESERVER", "http://synapse:8008").rstrip("/"),
            stt_url=os.environ.get("STT_URL", "http://host.docker.internal:8080/inference").strip(),
            stt_provider=os.environ.get("STT_PROVIDER", "auto").strip(),
            stt_api_key=os.environ.get("STT_API_KEY", "").strip(),
            stt_model=os.environ.get("STT_MODEL", "whisper-1").strip() or "whisper-1",
            stt_language=os.environ.get("STT_LANGUAGE", "auto").strip() or "auto",
            db_path=os.environ.get("STT_DB_PATH", "/data/transcriptions.db").strip(),
            max_bytes=int(os.environ.get("STT_MAX_BYTES", str(25 * 1024 * 1024))),
            timeout_seconds=float(os.environ.get("STT_TIMEOUT_SECONDS", "120")),
            listen_host=os.environ.get("STT_LISTEN_HOST", "0.0.0.0"),
            listen_port=int(os.environ.get("STT_LISTEN_PORT", "8092")),
            allowed_users=_parse_allowed_users(os.environ.get("ALLOWED_USERS", "")),
            convert_wav=os.environ.get("STT_CONVERT_WAV", "auto").strip().lower(),
        )


@dataclass(frozen=True)
class TranscriptionRecord:
    text: str
    language: str
    event_id: str | None = None
    content_hash: str | None = None


class TranscriptionCache:
    """SQLite cache scoped by Matrix user_id."""

    def __init__(self, db_path: str) -> None:
        self._db_path = db_path
        if db_path != ":memory:":
            Path(db_path).parent.mkdir(parents=True, exist_ok=True)
        self._conn = sqlite3.connect(db_path)
        self._conn.execute("PRAGMA journal_mode=WAL")
        self._conn.execute(
            """
            CREATE TABLE IF NOT EXISTS transcriptions_by_event (
                user_id TEXT NOT NULL,
                event_id TEXT NOT NULL,
                content_hash TEXT NOT NULL,
                text TEXT NOT NULL,
                language TEXT NOT NULL,
                created_at REAL NOT NULL,
                PRIMARY KEY (user_id, event_id)
            )
            """
        )
        self._conn.execute(
            """
            CREATE TABLE IF NOT EXISTS transcriptions_by_hash (
                user_id TEXT NOT NULL,
                content_hash TEXT NOT NULL,
                text TEXT NOT NULL,
                language TEXT NOT NULL,
                created_at REAL NOT NULL,
                PRIMARY KEY (user_id, content_hash)
            )
            """
        )
        self._conn.commit()

    def get_by_event(self, user_id: str, event_id: str) -> TranscriptionRecord | None:
        row = self._conn.execute(
            """
            SELECT text, language, content_hash
            FROM transcriptions_by_event
            WHERE user_id = ? AND event_id = ?
            """,
            (user_id, event_id),
        ).fetchone()
        if not row:
            return None
        return TranscriptionRecord(text=row[0], language=row[1], event_id=event_id, content_hash=row[2])

    def get_by_hash(self, user_id: str, content_hash: str) -> TranscriptionRecord | None:
        row = self._conn.execute(
            """
            SELECT text, language
            FROM transcriptions_by_hash
            WHERE user_id = ? AND content_hash = ?
            """,
            (user_id, content_hash),
        ).fetchone()
        if not row:
            return None
        return TranscriptionRecord(text=row[0], language=row[1], content_hash=content_hash)

    def put(
        self,
        user_id: str,
        content_hash: str,
        text: str,
        language: str,
        event_id: str | None = None,
    ) -> None:
        now = time.time()
        self._conn.execute(
            """
            INSERT OR REPLACE INTO transcriptions_by_hash
                (user_id, content_hash, text, language, created_at)
            VALUES (?, ?, ?, ?, ?)
            """,
            (user_id, content_hash, text, language, now),
        )
        if event_id:
            self._conn.execute(
                """
                INSERT OR REPLACE INTO transcriptions_by_event
                    (user_id, event_id, content_hash, text, language, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (user_id, event_id, content_hash, text, language, now),
            )
        self._conn.commit()

    def close(self) -> None:
        self._conn.close()


class MatrixTokenVerifier:
    """Validates Matrix access tokens against Synapse /account/whoami with TTL cache."""

    def __init__(
        self,
        homeserver: str,
        allowed_users: frozenset[str] = frozenset(),
        ttl_seconds: float = 300.0,
        http_client: httpx.AsyncClient | None = None,
    ) -> None:
        self._homeserver = homeserver.rstrip("/")
        self._allowed_users = allowed_users
        self._ttl = ttl_seconds
        self._client = http_client
        self._cache: dict[str, tuple[str, float]] = {}

    async def verify(self, token: str) -> str:
        if not token:
            raise web.HTTPUnauthorized(text="Missing bearer token")

        token_hash = hashlib.sha256(token.encode("utf-8")).hexdigest()
        now = time.monotonic()
        cached = self._cache.get(token_hash)
        if cached is not None and cached[1] > now:
            user_id = cached[0]
        else:
            user_id = await self._whoami(token)
            if len(self._cache) >= 256:
                self._cache = {k: v for k, v in self._cache.items() if v[1] > now}
            self._cache[token_hash] = (user_id, now + self._ttl)

        # Fail closed like the bridge and ai-bot: an empty allowlist means nobody may use STT,
        # otherwise any account on the homeserver (bridge ghosts included) could spend the API.
        if user_id not in self._allowed_users:
            raise web.HTTPForbidden(text="User not permitted to use STT (check ALLOWED_USERS)")
        return user_id

    async def _whoami(self, token: str) -> str:
        url = f"{self._homeserver}/_matrix/client/v3/account/whoami"
        headers = {"Authorization": f"Bearer {token}"}
        client = self._client
        own_client = client is None
        if client is None:
            client = httpx.AsyncClient(timeout=10.0)
        try:
            resp = await client.get(url, headers=headers)
        except httpx.HTTPError as exc:
            logger.warning("Matrix whoami failed: %s", exc)
            raise web.HTTPBadGateway(text="Homeserver unreachable") from exc
        finally:
            if own_client:
                await client.aclose()

        if resp.status_code == 401:
            raise web.HTTPUnauthorized(text="Invalid Matrix access token")
        if resp.status_code != 200:
            raise web.HTTPBadGateway(text=f"Homeserver whoami returned {resp.status_code}")
        data = resp.json()
        user_id = data.get("user_id")
        if not isinstance(user_id, str) or not user_id:
            raise web.HTTPBadGateway(text="Malformed whoami response")
        return user_id


def _looks_like_wav(audio_bytes: bytes) -> bool:
    return len(audio_bytes) >= 12 and audio_bytes[:4] == b"RIFF" and audio_bytes[8:12] == b"WAVE"


async def convert_to_wav_16k(audio_bytes: bytes, timeout_seconds: float = 30.0) -> bytes:
    """Convert arbitrary audio container/codec to 16 kHz mono PCM WAV via ffmpeg."""
    proc = await asyncio.create_subprocess_exec(
        "ffmpeg",
        "-hide_banner",
        "-loglevel",
        "error",
        "-i",
        "pipe:0",
        "-ar",
        "16000",
        "-ac",
        "1",
        "-f",
        "wav",
        "pipe:1",
        stdin=asyncio.subprocess.PIPE,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    try:
        stdout, stderr = await asyncio.wait_for(
            proc.communicate(input=audio_bytes),
            timeout=timeout_seconds,
        )
    except asyncio.TimeoutError as exc:
        proc.kill()
        await proc.wait()
        raise RuntimeError("ffmpeg conversion timed out") from exc
    if proc.returncode != 0 or not stdout:
        err = stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"ffmpeg conversion failed ({proc.returncode}): {err}")
    return stdout


ConverterFn = Callable[[bytes], Awaitable[bytes]]


class WhisperClient:
    """Calls either whisper.cpp (/inference) or an OpenAI-compatible STT API."""

    def __init__(
        self,
        config: SttConfig,
        http_client: httpx.AsyncClient | None = None,
        converter: ConverterFn | None = None,
    ) -> None:
        self._config = config
        self._client = http_client
        self._converter = converter or convert_to_wav_16k

    def _should_convert_wav(self, audio_bytes: bytes) -> bool:
        if _looks_like_wav(audio_bytes):
            return False
        mode = self._config.convert_wav
        if mode in ("0", "false", "no", "off"):
            return False
        if mode in ("1", "true", "yes", "on"):
            return True
        # auto: whisper.cpp often requires WAV unless compiled with ffmpeg
        return self._config.resolved_provider == "whisper_cpp" and shutil.which("ffmpeg") is not None

    async def transcribe(
        self,
        audio_bytes: bytes,
        filename: str = "audio.ogg",
        content_type: str = "application/octet-stream",
        language: str | None = None,
    ) -> tuple[str, str]:
        lang = (language or self._config.stt_language or "auto").strip() or "auto"
        payload_bytes = audio_bytes
        payload_name = filename or "audio.ogg"
        payload_mime = content_type or "application/octet-stream"

        if self._should_convert_wav(audio_bytes):
            try:
                payload_bytes = await self._converter(audio_bytes)
            except Exception as exc:
                logger.warning("Audio conversion failed: %s", exc)
                raise web.HTTPBadRequest(text="Unsupported or corrupt audio file") from exc
            payload_name = "audio.wav"
            payload_mime = "audio/wav"

        provider = self._config.resolved_provider
        headers: dict[str, str] = {}
        if self._config.stt_api_key:
            headers["Authorization"] = f"Bearer {self._config.stt_api_key}"

        files = {"file": (payload_name, payload_bytes, payload_mime)}
        if provider == "openai":
            form: dict[str, str] = {
                "model": self._config.stt_model,
                "response_format": "json",
            }
            if lang and lang.lower() != "auto":
                form["language"] = lang
        else:
            form = {
                "response_format": "json",
                "temperature": "0.0",
                "language": lang,
            }

        client = self._client
        own_client = client is None
        if client is None:
            client = httpx.AsyncClient(timeout=self._config.timeout_seconds)
        try:
            resp = await client.post(
                self._config.stt_url,
                headers=headers,
                data=form,
                files=files,
            )
        except httpx.HTTPError as exc:
            logger.error("STT upstream request failed: %s", exc)
            raise web.HTTPBadGateway(text="STT upstream unreachable") from exc
        finally:
            if own_client:
                await client.aclose()

        if resp.status_code != 200:
            snippet = resp.text[:300]
            logger.error("STT upstream error %s: %s", resp.status_code, snippet)
            raise web.HTTPBadGateway(text=f"STT upstream returned {resp.status_code}")

        try:
            data: Any = resp.json()
        except ValueError as exc:
            raise web.HTTPBadGateway(text="STT upstream returned non-JSON response") from exc
        if not isinstance(data, dict):
            raise web.HTTPBadGateway(text="STT upstream returned unexpected JSON structure")

        text = str(data.get("text", "")).strip()
        detected_lang = str(data.get("language") or lang)
        return text, detected_lang


def _extract_bearer(request: web.Request) -> str:
    auth = request.headers.get("Authorization", "")
    if not auth.lower().startswith("bearer "):
        return ""
    return auth[7:].strip()


def create_app(
    config: SttConfig,
    *,
    cache: TranscriptionCache | None = None,
    verifier: MatrixTokenVerifier | None = None,
    whisper: WhisperClient | None = None,
) -> web.Application:
    app = web.Application(client_max_size=config.max_bytes + 1024 * 1024)
    owned_cache = cache is None
    stt_cache = cache or TranscriptionCache(config.db_path)
    token_verifier = verifier or MatrixTokenVerifier(
        homeserver=config.matrix_homeserver,
        allowed_users=config.allowed_users,
        ttl_seconds=config.token_cache_ttl_seconds,
    )
    stt_client = whisper or WhisperClient(config=config)

    async def handle_health(_request: web.Request) -> web.Response:
        return web.json_response(
            {
                "status": "ok",
                "provider": config.resolved_provider,
            }
        )

    async def handle_get_transcription(request: web.Request) -> web.Response:
        user_id = await token_verifier.verify(_extract_bearer(request))
        event_id = request.match_info["event_id"].strip()
        if not event_id:
            raise web.HTTPBadRequest(text="Missing event_id")
        record = stt_cache.get_by_event(user_id, event_id)
        if record is None:
            raise web.HTTPNotFound(text="Transcription not found")
        return web.json_response(
            {
                "event_id": event_id,
                "text": record.text,
                "language": record.language,
                "cached": True,
            }
        )

    async def handle_transcribe(request: web.Request) -> web.Response:
        user_id = await token_verifier.verify(_extract_bearer(request))

        if not request.content_type.startswith("multipart/"):
            raise web.HTTPBadRequest(text="Expected multipart/form-data")

        reader = await request.multipart()
        audio_bytes: bytes | None = None
        filename = "audio.ogg"
        content_type = "application/octet-stream"
        event_id: str | None = None
        language: str | None = None

        while True:
            part = await reader.next()
            if part is None:
                break
            name = part.name or ""
            if name == "file":
                filename = part.filename or filename
                content_type = part.headers.get("Content-Type", content_type)
                chunks: list[bytes] = []
                total = 0
                while True:
                    chunk = await part.read_chunk(65536)
                    if not chunk:
                        break
                    total += len(chunk)
                    if total > config.max_bytes:
                        raise web.HTTPRequestEntityTooLarge(
                            max_size=config.max_bytes,
                            actual_size=total,
                        )
                    chunks.append(chunk)
                audio_bytes = b"".join(chunks)
            elif name == "event_id":
                event_id = (await part.text()).strip() or None
            elif name == "language":
                language = (await part.text()).strip() or None

        if not audio_bytes:
            raise web.HTTPBadRequest(text="Empty or missing audio file")

        # 1. Cache lookup by event_id
        if event_id:
            cached = stt_cache.get_by_event(user_id, event_id)
            if cached is not None:
                return web.json_response(
                    {
                        "event_id": event_id,
                        "text": cached.text,
                        "language": cached.language,
                        "cached": True,
                    }
                )

        # 2. Cache lookup by audio content hash
        content_hash = hashlib.sha256(audio_bytes).hexdigest()
        cached_hash = stt_cache.get_by_hash(user_id, content_hash)
        if cached_hash is not None:
            if event_id:
                stt_cache.put(
                    user_id=user_id,
                    content_hash=content_hash,
                    text=cached_hash.text,
                    language=cached_hash.language,
                    event_id=event_id,
                )
            return web.json_response(
                {
                    "event_id": event_id,
                    "text": cached_hash.text,
                    "language": cached_hash.language,
                    "cached": True,
                }
            )

        # 3. Upstream transcription
        text, detected_lang = await stt_client.transcribe(
            audio_bytes=audio_bytes,
            filename=filename,
            content_type=content_type,
            language=language,
        )
        stt_cache.put(
            user_id=user_id,
            content_hash=content_hash,
            text=text,
            language=detected_lang,
            event_id=event_id,
        )
        return web.json_response(
            {
                "event_id": event_id,
                "text": text,
                "language": detected_lang,
                "cached": False,
            }
        )

    for base in ("", PREFIX):
        app.router.add_get(f"{base}/health", handle_health)
        app.router.add_get(f"{base}/transcriptions/{{event_id:.+}}", handle_get_transcription)
        app.router.add_post(f"{base}/transcribe", handle_transcribe)

    async def on_cleanup(_app: web.Application) -> None:
        if owned_cache:
            stt_cache.close()

    app.on_cleanup.append(on_cleanup)
    return app


def main() -> None:
    logging.basicConfig(
        level=os.environ.get("LOG_LEVEL", "INFO").upper(),
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )
    config = SttConfig.from_env()
    logger.info(
        "Starting confluo-stt on %s:%d (provider=%s, upstream=%s)",
        config.listen_host,
        config.listen_port,
        config.resolved_provider,
        config.stt_url,
    )
    if not config.allowed_users:
        logger.error("ALLOWED_USERS is empty: every STT request will be rejected (403)")
    app = create_app(config)
    web.run_app(app, host=config.listen_host, port=config.listen_port, print=None)


if __name__ == "__main__":
    main()
