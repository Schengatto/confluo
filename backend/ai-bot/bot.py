"""Bot Matrix per i canali AI di Confluo (@claudebot, @chatgptbot, @grokbot, @musebot).

Ogni bot è un normale utente Matrix: accetta gli inviti degli utenti in ALLOWED_USERS,
risponde nelle DM (o nei gruppi quando viene nominato) e tiene una cronologia per stanza.
`!reset` cancella la cronologia della stanza. Le stanze cifrate non sono supportate:
Confluo crea le DM con i bot senza cifratura.
"""

from __future__ import annotations

import asyncio
import json
import logging
import os
import signal
from pathlib import Path
from typing import Any

import markdown
from nio import (
    AsyncClient,
    AsyncClientConfig,
    InviteMemberEvent,
    LoginResponse,
    MatrixRoom,
    RoomMessageText,
)

from providers import ChatCompletionsProvider, ClaudeProvider, ProviderError

logging.basicConfig(level=os.environ.get("LOG_LEVEL", "INFO"), format="%(asctime)s %(name)s %(levelname)s %(message)s")
log = logging.getLogger("confluo-ai-bot")

HOMESERVER = os.environ.get("MATRIX_HOMESERVER", "http://synapse:8008")
STATE_DIR = Path(os.environ.get("BOT_STATE_DIR", "./data"))
ALLOWED_USERS = {u.strip() for u in os.environ.get("ALLOWED_USERS", "").split(",") if u.strip()}
SYSTEM_PROMPT = os.environ.get("BOT_SYSTEM_PROMPT") or None
MAX_TURNS = int(os.environ.get("BOT_MAX_TURNS", "100"))


class Bot:
    def __init__(self, localpart: str, password: str, provider: Any) -> None:
        self.localpart = localpart
        self.password = password
        self.provider = provider
        self.client = AsyncClient(HOMESERVER, user=localpart, config=AsyncClientConfig(store_sync_tokens=False))
        self.history: dict[str, list[dict[str, Any]]] = {}
        self.locks: dict[str, asyncio.Lock] = {}
        self.session_file = STATE_DIR / f"{localpart}.session.json"

    async def login(self) -> None:
        if self.session_file.exists():
            data = json.loads(self.session_file.read_text())
            self.client.restore_login(data["user_id"], data["device_id"], data["access_token"])
            whoami = await self.client.whoami()
            if getattr(whoami, "user_id", None) == data["user_id"]:
                log.info("%s: sessione ripristinata", data["user_id"])
                return
            log.info("%s: sessione salvata non valida, nuovo login", self.localpart)
        resp = await self.client.login(self.password, device_name="Confluo AI bot")
        if not isinstance(resp, LoginResponse):
            raise RuntimeError(f"Login di {self.localpart} fallito: {resp}")
        STATE_DIR.mkdir(parents=True, exist_ok=True)
        self.session_file.write_text(
            json.dumps({"user_id": resp.user_id, "device_id": resp.device_id, "access_token": resp.access_token})
        )
        self.session_file.chmod(0o600)
        log.info("%s: login effettuato", resp.user_id)

    async def run(self) -> None:
        await self.login()
        # Prima sync senza callback: non rispondere ai messaggi vecchi.
        await self.client.sync(timeout=30000, full_state=True)
        await self.handle_pending_invites()
        self.client.add_event_callback(self.on_invite, InviteMemberEvent)
        self.client.add_event_callback(self.on_message, RoomMessageText)
        await self.client.sync_forever(timeout=30000)

    async def handle_pending_invites(self) -> None:
        for room in list(self.client.invited_rooms.values()):
            await self.handle_invite(room.room_id, room.inviter)

    async def on_invite(self, room: MatrixRoom, event: InviteMemberEvent) -> None:
        if event.state_key != self.client.user_id or event.membership != "invite":
            return
        await self.handle_invite(room.room_id, event.sender)

    async def handle_invite(self, room_id: str, inviter: str | None) -> None:
        if inviter not in ALLOWED_USERS:
            log.info("%s: invito da %s rifiutato", self.localpart, inviter)
            await self.client.room_leave(room_id)
            return
        await self.client.join(room_id)
        log.info("%s: entrato in %s su invito di %s", self.localpart, room_id, inviter)

    def _addressed(self, room: MatrixRoom, body: str) -> bool:
        if room.member_count <= 2:
            return True
        lowered = body.lower()
        return self.client.user_id.lower() in lowered or self.localpart.lower() in lowered

    async def on_message(self, room: MatrixRoom, event: RoomMessageText) -> None:
        if event.sender == self.client.user_id or event.sender not in ALLOWED_USERS:
            return
        body = event.body.strip()
        if not body or not self._addressed(room, body):
            return

        if body == "!reset":
            self.history.pop(room.room_id, None)
            await self.send(room.room_id, "Conversazione azzerata.")
            return

        lock = self.locks.setdefault(room.room_id, asyncio.Lock())
        async with lock:
            history = self.history.setdefault(room.room_id, [])
            if len(history) >= MAX_TURNS * 2:
                # Ricomincia invece di tagliare: la cronologia di Claude va solo estesa.
                history.clear()
                await self.send(room.room_id, "_Cronologia piena: ricomincio una nuova conversazione._")
            history.append({"role": "user", "content": body})
            await self.client.room_typing(room.room_id, True, timeout=60000)
            try:
                text, assistant_content = await self.provider.reply(history)
            except ProviderError as exc:
                history.pop()
                await self.send(room.room_id, f"⚠️ {exc}")
                return
            except Exception:
                history.pop()
                log.exception("%s: errore imprevisto", self.localpart)
                await self.send(room.room_id, "⚠️ Errore imprevisto, controlla i log del bot.")
                return
            finally:
                await self.client.room_typing(room.room_id, False)
            history.append({"role": "assistant", "content": assistant_content})
            await self.send(room.room_id, text or "(risposta vuota)")

    async def send(self, room_id: str, text: str) -> None:
        await self.client.room_send(
            room_id,
            "m.room.message",
            {
                "msgtype": "m.text",
                "body": text,
                "format": "org.matrix.custom.html",
                "formatted_body": markdown.markdown(text, extensions=["fenced_code", "tables"]),
            },
        )


def build_bots() -> list[Bot]:
    env = os.environ.get
    bots: list[Bot] = []

    if env("CLAUDE_BOT_PASSWORD") and env("ANTHROPIC_API_KEY"):
        bots.append(Bot(
            env("CLAUDE_BOT_USER", "claudebot"),
            env("CLAUDE_BOT_PASSWORD"),
            ClaudeProvider(env("ANTHROPIC_API_KEY"), env("CLAUDE_MODEL") or "claude-opus-5-5", SYSTEM_PROMPT),
        ))

    compat = [
        ("CHATGPT", "chatgptbot", "ChatGPT", "https://api.openai.com/v1", "OPENAI_API_KEY", True),
        ("GROK", "grokbot", "Grok", "https://api.x.ai/v1", "XAI_API_KEY", True),
        ("MUSE", "musebot", "Muse", None, "MUSE_API_KEY", False),
    ]
    for prefix, default_user, name, default_url, key_var, key_required in compat:
        password, model = env(f"{prefix}_BOT_PASSWORD"), env(f"{prefix}_MODEL")
        base_url = env(f"{prefix}_BASE_URL") or default_url
        api_key = env(key_var) or None
        if not password:
            continue
        if not model or not base_url or (key_required and not api_key):
            log.warning("%s: manca %s_MODEL, l'URL o la chiave API: bot non avviato", name, prefix)
            continue
        bots.append(Bot(
            env(f"{prefix}_BOT_USER", default_user),
            password,
            ChatCompletionsProvider(name, base_url, model, api_key, SYSTEM_PROMPT),
        ))
    return bots


async def main() -> None:
    if not ALLOWED_USERS:
        raise SystemExit("ALLOWED_USERS è vuoto: indica chi può usare i bot (es. @alice:example.com)")
    bots = build_bots()
    if not bots:
        raise SystemExit("Nessun bot configurato: imposta almeno una coppia <BOT>_BOT_PASSWORD + chiave API")

    loop = asyncio.get_running_loop()
    stop = asyncio.Event()
    for sig in (signal.SIGINT, signal.SIGTERM):
        loop.add_signal_handler(sig, stop.set)

    tasks = [asyncio.create_task(bot.run(), name=bot.localpart) for bot in bots]
    waiter = asyncio.create_task(stop.wait())
    done, _ = await asyncio.wait([*tasks, waiter], return_when=asyncio.FIRST_COMPLETED)
    for task in done:
        if task is not waiter and task.exception():
            log.error("Bot %s terminato con errore", task.get_name(), exc_info=task.exception())
    for task in tasks:
        task.cancel()
    for bot in bots:
        await bot.client.close()


if __name__ == "__main__":
    asyncio.run(main())
