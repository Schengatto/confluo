"""Matrix Application Service for custom third-party chat bridges (e.g. Subito.it)."""

from __future__ import annotations

import asyncio
import logging
import os
from pathlib import Path
from typing import Any

import httpx
import yaml
from aiohttp import web

from connectors.base import BaseConnector, ExternalMessage, ExternalThread, sanitize_localpart_suffix
from connectors.ebay import EbayConnector
from connectors.subito import SubitoConnector
from connectors.vinted import VintedConnector
from matrix_api import MatrixAppserviceClient
from store import BridgeStore

logging.basicConfig(
    level=os.getenv("LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)
log = logging.getLogger("custom-bridge")


def load_registration_tokens(registration_path: str | None) -> tuple[str, str]:
    """Load (as_token, hs_token) from Synapse registration.yaml if present."""
    if not registration_path:
        return "", ""
    path = Path(registration_path)
    if not path.is_file():
        return "", ""
    data = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    return str(data.get("as_token", "")).strip(), str(data.get("hs_token", "")).strip()


def parse_allowed_users(raw: str) -> set[str]:
    return {item.strip().lower() for item in raw.split(",") if item.strip()}


class AppserviceBridge:
    """Coordinates Matrix Application Service events and portal connectors."""

    def __init__(
        self,
        *,
        matrix: MatrixAppserviceClient,
        store: BridgeStore,
        connectors: list[BaseConnector],
        allowed_users: set[str],
        hs_token: str,
        domain: str,
    ) -> None:
        self.matrix = matrix
        self.store = store
        self.connectors: dict[str, BaseConnector] = {c.name: c for c in connectors}
        self.bot_to_connector: dict[str, BaseConnector] = {
            f"@{c.bot_localpart}:{domain}".lower(): c for c in connectors
        }
        self.allowed_users = allowed_users
        self.hs_token = hs_token
        self.domain = domain
        self._session_generation: dict[str, int] = {}
        self._sync_tasks: dict[str, asyncio.Task[int]] = {}

    def is_managed_user(self, mxid: str) -> bool:
        lower = mxid.lower()
        if lower in self.bot_to_connector:
            return True
        if not lower.endswith(f":{self.domain.lower()}"):
            return False
        localpart = lower.removeprefix("@").split(":", 1)[0]
        return any(localpart.startswith(c.ghost_prefix) for c in self.connectors.values())

    def is_authorized_user(self, mxid: str) -> bool:
        if not self.allowed_users:
            return True
        return mxid.lower() in self.allowed_users

    async def initialize(self) -> None:
        """Ensure bot users exist and load persisted connector sessions."""
        for connector in self.connectors.values():
            try:
                await self.matrix.ensure_user(
                    connector.bot_localpart, displayname=connector.display_name
                )
            except httpx.HTTPStatusError as exc:
                log.warning(
                    "Skipping bot registration for %s (@%s): %s",
                    connector.name,
                    connector.bot_localpart,
                    exc,
                )
            persisted = self.store.get_session(connector.name)
            if persisted:
                await connector.configure(persisted)

    async def handle_transaction(self, events: list[dict[str, Any]]) -> None:
        for event in events:
            try:
                await self._handle_event(event)
            except Exception:
                log.exception("Failed handling Matrix event %s", event.get("event_id"))

    async def _handle_event(self, event: dict[str, Any]) -> None:
        etype = event.get("type")
        sender = str(event.get("sender") or "")
        room_id = str(event.get("room_id") or "")
        if not sender or not room_id:
            return
        if self.is_managed_user(sender):
            return

        if etype == "m.room.member":
            await self._handle_member_event(event, sender, room_id)
        elif etype == "m.room.message":
            await self._handle_message_event(event, sender, room_id)

    async def _handle_member_event(
        self, event: dict[str, Any], sender: str, room_id: str
    ) -> None:
        content = event.get("content") or {}
        if content.get("membership") != "invite":
            return
        target = str(event.get("state_key") or "").lower()
        connector = self.bot_to_connector.get(target)
        if not connector or not self.is_authorized_user(sender):
            return

        bot_mxid = f"@{connector.bot_localpart}:{self.domain}"
        await self.matrix.join_room(bot_mxid, room_id)
        self.store.save_management_room(connector.name, sender.lower(), room_id)
        st = await connector.status()
        status_line = (
            f"Successfully logged in as `{st.account_label}`."
            if st.connected
            else "Use `help` for help or `login` to connect your account."
        )
        await self.matrix.send_text(
            bot_mxid,
            room_id,
            f"{connector.display_name} bridge bot (management room).\n{status_line}",
        )

    async def _handle_message_event(
        self, event: dict[str, Any], sender: str, room_id: str
    ) -> None:
        if not self.is_authorized_user(sender):
            return
        content = event.get("content") or {}
        if content.get("msgtype") != "m.text":
            return
        body = str(content.get("body") or "").strip()
        if not body:
            return

        mgmt_connector_name = self.store.get_management_connector(room_id)
        if mgmt_connector_name and mgmt_connector_name in self.connectors:
            await self._handle_bot_command(
                self.connectors[mgmt_connector_name], room_id, sender.lower(), body
            )
            return

        ext = self.store.get_external_thread(room_id)
        if ext:
            connector_name, thread_id = ext
            connector = self.connectors.get(connector_name)
            if not connector:
                return
            try:
                ext_msg_id = await connector.send_message(thread_id, body)
                if ext_msg_id:
                    self.store.mark_message_seen(connector.name, ext_msg_id)
            except Exception as exc:
                bot_mxid = f"@{connector.bot_localpart}:{self.domain}"
                await self.matrix.send_text(
                    bot_mxid,
                    room_id,
                    f"Errore invio su {connector.display_name}: {exc}",
                )

    async def _handle_bot_command(
        self, connector: BaseConnector, room_id: str, sender: str, raw_body: str
    ) -> None:
        bot_mxid = f"@{connector.bot_localpart}:{self.domain}"
        cmd_text = raw_body.strip()
        prefix = f"!{connector.name}"
        if cmd_text.lower().startswith(prefix):
            cmd_text = cmd_text[len(prefix) :].strip()

        lower = cmd_text.lower()
        if lower in ("help", "start"):
            await self.matrix.send_text(
                bot_mxid,
                room_id,
                f"Comandi {connector.display_name}:\n"
                "- `status` — stato connessione\n"
                "- `sync` — sincronizza subito le chat\n"
                "- `logout` — scollega sessione\n\n"
                f"{connector.login_help}",
            )
            return

        if lower == "set-management-room":
            self.store.save_management_room(connector.name, sender, room_id)
            st = await connector.status()
            status_line = (
                f"Connesso come `{st.account_label}`."
                if st.connected
                else "Usa `login` per collegare il tuo account."
            )
            await self.matrix.send_text(
                bot_mxid,
                room_id,
                f"Stanza impostata come management room per {connector.display_name}. {status_line}",
            )
            return

        if lower == "status":
            st = await connector.status()
            msg = (
                f"Connesso come `{st.account_label}` ({st.detail})"
                if st.connected
                else f"Non connesso. {st.detail}"
            )
            await self.matrix.send_text(bot_mxid, room_id, msg)
            return

        if lower == "logout":
            self._session_generation[connector.name] = (
                self._session_generation.get(connector.name, 0) + 1
            )
            active_sync = self._sync_tasks.pop(connector.name, None)
            if active_sync is not None and not active_sync.done():
                active_sync.cancel()
            await connector.logout()
            self.store.clear_session(connector.name)
            await self.matrix.send_text(
                bot_mxid,
                room_id,
                f"Successfully logged out ({connector.display_name}).",
            )
            return

        if lower == "sync":
            count = await self.sync_connector(connector)
            await self.matrix.send_text(
                bot_mxid, room_id, f"Sincronizzazione completata ({count} nuovi messaggi)."
            )
            return

        if lower.startswith("login-cookie "):
            arg = cmd_text[len("login-cookie ") :].strip()
            await self._perform_login(connector, room_id, arg)
            return

        if lower.startswith("login "):
            arg = cmd_text[len("login ") :].strip()
            await self._perform_login(connector, room_id, arg)
            return

        if lower == "login":
            await self.matrix.send_text(bot_mxid, room_id, connector.login_help)
            return

        await self.matrix.send_text(
            bot_mxid,
            room_id,
            "Comando non riconosciuto. Usa `help` per la lista dei comandi.",
        )

    async def _run_sync_task(self, connector: BaseConnector) -> int:
        prev = self._sync_tasks.get(connector.name)
        if prev is not None and not prev.done():
            return await prev
        task = asyncio.create_task(self.sync_connector(connector))
        self._sync_tasks[connector.name] = task
        try:
            return await task
        except asyncio.CancelledError:
            return 0
        finally:
            if self._sync_tasks.get(connector.name) is task:
                self._sync_tasks.pop(connector.name, None)

    async def _perform_login(
        self, connector: BaseConnector, room_id: str, credential_input: str
    ) -> None:
        bot_mxid = f"@{connector.bot_localpart}:{self.domain}"
        login_gen = self._session_generation.get(connector.name, 0)
        try:
            session = await connector.login_with_input(credential_input)
            if self._session_generation.get(connector.name, 0) != login_gen:
                await connector.logout()
                return
            self.store.save_session(connector.name, session)
            st = await connector.status()
            await self.matrix.send_text(
                bot_mxid,
                room_id,
                f"Successfully logged in as `{st.account_label}`.",
            )
        except Exception as exc:
            await self.matrix.send_text(
                bot_mxid,
                room_id,
                f"Login {connector.display_name} fallito: {exc}",
            )
            return

        try:
            await self._run_sync_task(connector)
        except Exception as exc:
            log.exception("Initial sync failed after %s login", connector.name)
            await self.matrix.send_text(
                bot_mxid,
                room_id,
                f"Sessione salvata, ma sincronizzazione iniziale {connector.display_name} fallita: {exc}",
            )

    def _primary_owner(self) -> str | None:
        if not self.allowed_users:
            return None
        return next(iter(sorted(self.allowed_users)))

    def _thread_creator_mxid(
        self, connector: BaseConnector, thread: ExternalThread
    ) -> str:
        peers = [p for p in thread.participants if not p.is_self]
        if peers:
            localpart = f"{connector.ghost_prefix}{sanitize_localpart_suffix(peers[0].id)}"
            return f"@{localpart}:{self.domain}"
        return f"@{connector.bot_localpart}:{self.domain}"

    async def _ensure_joined_and_send(
        self,
        ghost_mxid: str,
        creator_mxid: str,
        room_id: str,
        text: str,
    ) -> None:
        if ghost_mxid != creator_mxid:
            try:
                await self.matrix.invite_user(creator_mxid, room_id, ghost_mxid)
            except Exception:
                pass
        try:
            await self.matrix.join_room(ghost_mxid, room_id)
        except Exception:
            pass
        await self.matrix.send_text(ghost_mxid, room_id, text)

    async def _ensure_bridged_room(
        self,
        connector: BaseConnector,
        thread: ExternalThread,
        *,
        force_recreate: bool = False,
    ) -> str | None:
        if not force_recreate:
            existing = self.store.get_matrix_room(connector.name, thread.id)
            if existing:
                return existing

        owner = self._primary_owner()
        if not owner:
            log.warning("ALLOWED_USERS not set; cannot create room for thread %s", thread.id)
            return None

        peers = [p for p in thread.participants if not p.is_self]
        if peers:
            peer = peers[0]
            creator_localpart = f"{connector.ghost_prefix}{sanitize_localpart_suffix(peer.id)}"
            creator_mxid = await self.matrix.ensure_user(
                creator_localpart, displayname=peer.display_name
            )
        else:
            creator_mxid = f"@{connector.bot_localpart}:{self.domain}"

        room_id = await self.matrix.create_dm_room(
            creator_mxid=creator_mxid,
            invite_mxid=owner,
            name=thread.title,
            topic=thread.topic,
        )
        self.store.save_bridged_room(
            connector=connector.name,
            external_thread_id=thread.id,
            matrix_room_id=room_id,
            title=thread.title,
            topic=thread.topic,
        )
        return room_id

    async def sync_connector(self, connector: BaseConnector) -> int:
        gen = self._session_generation.get(connector.name, 0)
        st = await connector.status()
        if not st.connected:
            return 0

        threads, messages = await connector.fetch_updates()
        if self._session_generation.get(connector.name, 0) != gen:
            return 0
        thread_map: dict[str, ExternalThread] = {t.id: t for t in threads}
        for thread in threads:
            if self._session_generation.get(connector.name, 0) != gen:
                return 0
            await self._ensure_bridged_room(connector, thread)

        bridged_count = 0
        for msg in messages:
            if self._session_generation.get(connector.name, 0) != gen:
                return bridged_count
            if self.store.is_message_seen(connector.name, msg.id):
                continue
            if msg.sender.is_self and not connector.bridge_self_messages:
                self.store.mark_message_seen(connector.name, msg.id)
                continue

            room_id = self.store.get_matrix_room(connector.name, msg.thread_id)
            if not room_id:
                thread = thread_map.get(msg.thread_id) or ExternalThread(
                    id=msg.thread_id,
                    title=msg.sender.display_name,
                    participants=[msg.sender],
                )
                room_id = await self._ensure_bridged_room(connector, thread)
            if not room_id:
                continue

            ghost_localpart = (
                f"{connector.ghost_prefix}{sanitize_localpart_suffix(msg.sender.id)}"
            )
            ghost_mxid = await self.matrix.ensure_user(
                ghost_localpart, displayname=msg.sender.display_name
            )
            thread = thread_map.get(msg.thread_id) or ExternalThread(
                id=msg.thread_id,
                title=msg.sender.display_name,
                participants=[msg.sender],
            )
            creator_mxid = self._thread_creator_mxid(connector, thread)
            try:
                await self._ensure_joined_and_send(ghost_mxid, creator_mxid, room_id, msg.text)
            except httpx.HTTPStatusError as exc:
                if exc.response.status_code not in (403, 404):
                    log.warning(
                        "Failed sending %s message %s to %s: %s",
                        connector.name,
                        msg.id,
                        room_id,
                        exc,
                    )
                    continue
                log.warning(
                    "Ghost %s got %s in %s; recreating DM room for thread %s",
                    ghost_mxid,
                    exc.response.status_code,
                    room_id,
                    msg.thread_id,
                )
                room_id = await self._ensure_bridged_room(
                    connector, thread, force_recreate=True
                )
                if not room_id:
                    continue
                try:
                    await self._ensure_joined_and_send(
                        ghost_mxid, creator_mxid, room_id, msg.text
                    )
                except Exception as retry_exc:
                    log.warning(
                        "Retry failed for %s message %s in %s: %s",
                        connector.name,
                        msg.id,
                        room_id,
                        retry_exc,
                    )
                    continue
            except Exception as exc:
                log.warning(
                    "Failed sending %s message %s to %s: %s",
                    connector.name,
                    msg.id,
                    room_id,
                    exc,
                )
                continue
            self.store.mark_message_seen(connector.name, msg.id)
            bridged_count += 1

        return bridged_count


def create_web_app(bridge: AppserviceBridge) -> web.Application:
    """Build aiohttp web application implementing the Matrix Appservice HTTP API."""

    def _authorized(request: web.Request) -> bool:
        if not bridge.hs_token:
            return True
        auth = request.headers.get("Authorization", "")
        if auth == f"Bearer {bridge.hs_token}":
            return True
        return request.query.get("access_token") == bridge.hs_token

    async def handle_health(_: web.Request) -> web.Response:
        return web.json_response({"ok": True})

    async def handle_transaction(request: web.Request) -> web.Response:
        if not _authorized(request):
            return web.json_response({"errcode": "M_FORBIDDEN"}, status=403)
        payload = await request.json()
        events = payload.get("events") or []
        await bridge.handle_transaction(events)
        return web.json_response({})

    async def handle_user_query(request: web.Request) -> web.Response:
        if not _authorized(request):
            return web.json_response({"errcode": "M_FORBIDDEN"}, status=403)
        user_id = request.match_info["user_id"]
        if bridge.is_managed_user(user_id):
            return web.json_response({})
        return web.json_response({"errcode": "M_NOT_FOUND"}, status=404)

    async def handle_room_query(request: web.Request) -> web.Response:
        if not _authorized(request):
            return web.json_response({"errcode": "M_FORBIDDEN"}, status=403)
        return web.json_response({"errcode": "M_NOT_FOUND"}, status=404)

    app = web.Application()
    app.router.add_get("/health", handle_health)
    app.router.add_put("/_matrix/app/v1/transactions/{txn_id}", handle_transaction)
    app.router.add_put("/transactions/{txn_id}", handle_transaction)
    app.router.add_get("/_matrix/app/v1/users/{user_id}", handle_user_query)
    app.router.add_get("/users/{user_id}", handle_user_query)
    app.router.add_get("/_matrix/app/v1/rooms/{room_alias}", handle_room_query)
    app.router.add_get("/rooms/{room_alias}", handle_room_query)
    return app


async def _poll_loop(bridge: AppserviceBridge, interval_s: int) -> None:
    while True:
        for connector in bridge.connectors.values():
            try:
                await bridge._run_sync_task(connector)
            except Exception:
                log.exception("Polling failed for connector %s", connector.name)
        await asyncio.sleep(interval_s)


async def main() -> None:
    domain = os.getenv("MATRIX_DOMAIN", "example.com").strip()
    homeserver = os.getenv("MATRIX_HOMESERVER", "http://synapse:8008").strip()
    data_dir = Path(os.getenv("BRIDGE_DATA_DIR", "/data"))
    reg_as_token, reg_hs_token = load_registration_tokens(
        os.getenv("REGISTRATION_PATH", "/data/registration.yaml")
    )
    as_token = os.getenv("AS_TOKEN", reg_as_token).strip()
    hs_token = os.getenv("HS_TOKEN", reg_hs_token).strip()
    if not as_token or not hs_token:
        raise RuntimeError("AS_TOKEN and HS_TOKEN (or registration.yaml) must be configured.")

    allowed_users = parse_allowed_users(os.getenv("ALLOWED_USERS", ""))
    poll_interval = max(5, int(os.getenv("POLL_INTERVAL_SECONDS", "20")))
    listen_host = os.getenv("AS_LISTEN_HOST", "0.0.0.0")
    listen_port = int(os.getenv("AS_LISTEN_PORT", "29340"))

    store = BridgeStore(data_dir / "bridge.db")
    matrix = MatrixAppserviceClient(homeserver, as_token, domain)
    connectors: list[BaseConnector] = [
        SubitoConnector(),
        VintedConnector(),
        EbayConnector(),
    ]

    bridge = AppserviceBridge(
        matrix=matrix,
        store=store,
        connectors=connectors,
        allowed_users=allowed_users,
        hs_token=hs_token,
        domain=domain,
    )
    await bridge.initialize()

    app = create_web_app(bridge)
    runner = web.AppRunner(app)
    await runner.setup()
    site = web.TCPSite(runner, listen_host, listen_port)
    await site.start()
    log.info("custom-bridge listening on %s:%s for domain %s", listen_host, listen_port, domain)

    poll_task = asyncio.create_task(_poll_loop(bridge, poll_interval))
    try:
        await asyncio.Event().wait()
    finally:
        poll_task.cancel()
        await runner.cleanup()
        for c in connectors:
            await c.close()
        await matrix.close()
        store.close()


if __name__ == "__main__":
    asyncio.run(main())
