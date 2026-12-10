"""Matrix Application Service for custom third-party chat bridges (e.g. Subito.it)."""

from __future__ import annotations

import asyncio
import hmac
import logging
import os
import signal
import time
from pathlib import Path
from typing import Any

import httpx
import yaml
from aiohttp import web

from connectors.base import (
    BaseConnector,
    ExternalMessage,
    ExternalThread,
    RateLimitedError,
    SessionExpiredError,
    sanitize_localpart_suffix,
)
from connectors.airbnb import AirbnbConnector
from connectors.ebay import EbayConnector
from connectors.mail.connector import EmailConnector
from connectors.subito import SubitoConnector
from connectors.vinted import VintedConnector
from connectors.wallapop import WallapopConnector
from matrix_api import MatrixAppserviceClient
from store import BridgeStore

logging.basicConfig(
    level=(os.getenv("LOG_LEVEL") or "INFO").upper(),
    format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
)
log = logging.getLogger("custom-bridge")

# Tetto del backoff esponenziale del polling dopo errori ripetuti (secondi).
MAX_POLL_BACKOFF_SECONDS = 30 * 60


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
        poll_interval_s: int = 20,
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
        self.poll_interval_s = poll_interval_s
        self._session_generation: dict[str, int] = {}
        self._sync_tasks: dict[str, asyncio.Task[int]] = {}
        # Serializza sync e invii di un connettore: il controllo "già visto" e il
        # mark-seen non possono così mai interlacciarsi tra due sync.
        self._connector_locks: dict[str, asyncio.Lock] = {}
        self._background_tasks: set[asyncio.Task[Any]] = set()
        self._login_tasks: dict[str, asyncio.Task[Any]] = {}
        self._txn_inflight: dict[str, asyncio.Task[None]] = {}
        self._sync_failures: dict[str, int] = {}
        self._next_poll_at: dict[str, float] = {}
        self._session_alerted: set[str] = set()
        # Stanze bridged di cui abbiamo già verificato che l'owner è ancora dentro (una volta per avvio).
        self._verified_rooms: set[str] = set()
        # Thread la cui stanza è stata ricreata: i loro messaggi recenti vanno ripubblicati anche se già visti.
        self._backfill_threads: dict[str, set[str]] = {}

    def is_managed_user(self, mxid: str) -> bool:
        lower = mxid.lower()
        if lower in self.bot_to_connector:
            return True
        if not lower.endswith(f":{self.domain.lower()}"):
            return False
        localpart = lower.removeprefix("@").split(":", 1)[0]
        return any(localpart.startswith(c.ghost_prefix) for c in self.connectors.values())

    def is_authorized_user(self, mxid: str) -> bool:
        # ALLOWED_USERS vuoto = nessuno autorizzato (fail closed).
        return mxid.lower() in self.allowed_users

    def _bot_mxid(self, connector: BaseConnector) -> str:
        return f"@{connector.bot_localpart}:{self.domain}"

    def _connector_lock(self, connector: BaseConnector) -> asyncio.Lock:
        return self._connector_locks.setdefault(connector.name, asyncio.Lock())

    def _spawn(self, coro: Any) -> asyncio.Task[Any]:
        """Avvia un'attività in background tenendone un riferimento fino alla fine."""
        task = asyncio.create_task(coro)
        self._background_tasks.add(task)
        task.add_done_callback(self._background_tasks.discard)
        task.add_done_callback(self._log_background_failure)
        return task

    @staticmethod
    def _log_background_failure(task: asyncio.Task[Any]) -> None:
        if not task.cancelled() and task.exception() is not None:
            log.warning("Background task failed: %s", task.exception())

    async def drain_background(self) -> None:
        """Attende la fine delle attività in background (usato dai test)."""
        while True:
            # Solo i task non finiti: gather su task già finiti non cede il controllo al loop.
            pending = [t for t in self._background_tasks if not t.done()]
            if not pending:
                return
            await asyncio.gather(*pending, return_exceptions=True)

    async def shutdown(self) -> None:
        for task in list(self._background_tasks):
            task.cancel()
        for task in list(self._sync_tasks.values()):
            task.cancel()
        await asyncio.gather(
            *self._background_tasks, *self._sync_tasks.values(), return_exceptions=True
        )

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

    async def handle_transaction(
        self, events: list[dict[str, Any]], txn_id: str | None = None
    ) -> None:
        """Gestisce una transazione Synapse una sola volta per `txn_id`.

        Synapse ripete la stessa transazione se non riceve risposta in tempo: le
        ripetizioni di una transazione già gestita (o ancora in corso) non devono
        rimandare i messaggi sui portali.
        """
        if txn_id is None:
            await self._process_events(events)
            return
        if self.store.is_transaction_processed(txn_id):
            log.info("Ignoring already processed transaction %s", txn_id)
            return
        task = self._txn_inflight.get(txn_id)
        if task is None:
            task = asyncio.create_task(self._process_transaction(txn_id, events))
            self._txn_inflight[txn_id] = task
        # shield: se Synapse chiude la connessione la transazione va comunque completata.
        await asyncio.shield(task)

    async def _process_transaction(self, txn_id: str, events: list[dict[str, Any]]) -> None:
        try:
            await self._process_events(events)
            self.store.mark_transaction_processed(txn_id)
        finally:
            self._txn_inflight.pop(txn_id, None)

    async def _process_events(self, events: list[dict[str, Any]]) -> None:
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
        membership = content.get("membership")
        if membership in ("leave", "ban"):
            target = str(event.get("state_key") or "")
            if target and target.lower() == sender.lower() and self.is_authorized_user(sender):
                # L'owner è uscito da una chat bridged (es. "Scollega" in Confluo): dimentichiamo la
                # stanza, così al prossimo sync ne creiamo una nuova invece di scrivere nel vuoto.
                forgotten = self.store.forget_bridged_room(room_id)
                self._verified_rooms.discard(room_id)
                if forgotten:
                    log.info("Owner left %s room %s; mapping dropped", forgotten[0], room_id)
            return
        if membership != "invite":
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
                self.connectors[mgmt_connector_name],
                room_id,
                sender.lower(),
                body,
                event_id=str(event.get("event_id") or ""),
            )
            return

        ext = self.store.get_external_thread(room_id)
        if ext:
            connector_name, thread_id = ext
            connector = self.connectors.get(connector_name)
            if not connector:
                return
            try:
                # Sotto il lock del connettore: un poll concorrente non può vedere il
                # messaggio appena inviato prima che sia segnato come già visto.
                async with self._connector_lock(connector):
                    try:
                        ext_msg_id = await connector.send_message(thread_id, body)
                    finally:
                        self._persist_updated_session(connector)
                    if ext_msg_id:
                        self.store.mark_message_seen(connector.name, ext_msg_id)
            except Exception as exc:
                log.warning(
                    "Outbound send failed for %s thread %s: %s",
                    connector.name,
                    thread_id,
                    exc,
                )
                bot_mxid = f"@{connector.bot_localpart}:{self.domain}"
                err_text = f"Errore invio su {connector.display_name}: {exc}"
                try:
                    await self.matrix.send_text(bot_mxid, room_id, err_text)
                except Exception:
                    mgmt = self.store.get_management_room(connector.name, sender)
                    if mgmt:
                        try:
                            await self.matrix.send_text(bot_mxid, mgmt, err_text)
                        except Exception:
                            log.warning("Could not report %s send error to %s", connector.name, mgmt)

    async def _handle_bot_command(
        self,
        connector: BaseConnector,
        room_id: str,
        sender: str,
        raw_body: str,
        event_id: str = "",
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
            await self._cancel_login_task(connector)
            self._reset_backoff(connector)
            await connector.logout()
            self.store.clear_session(connector.name)
            await self.matrix.send_text(
                bot_mxid,
                room_id,
                f"Successfully logged out ({connector.display_name}).",
            )
            return

        if lower == "sync":
            # In background e attraverso il single-flight: niente doppioni con il polling
            # e risposta immediata a Synapse.
            self._spawn(self._sync_and_report(connector, room_id, initial=False))
            return

        for login_prefix in ("login-cookie ", "login "):
            if lower.startswith(login_prefix):
                arg = cmd_text[len(login_prefix) :].strip()
                await self._cancel_login_task(connector)
                await self._redact_credentials(connector, room_id, event_id)
                if connector.runs_login_in_background(arg):
                    self._start_background_login(connector, room_id, arg)
                    return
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

    async def _redact_credentials(
        self, connector: BaseConnector, room_id: str, event_id: str
    ) -> None:
        """Cancella dalla management room il messaggio con le credenziali appena usate."""
        if not event_id:
            return
        bot_mxid = self._bot_mxid(connector)
        try:
            await self.matrix.redact_event(
                bot_mxid, room_id, event_id, reason="Credenziali rimosse dal bridge"
            )
        except Exception as exc:
            log.warning("Could not redact credentials message %s in %s: %s", event_id, room_id, exc)
            try:
                await self.matrix.send_text(
                    bot_mxid,
                    room_id,
                    "Non riesco a cancellare il messaggio con le credenziali: eliminalo a mano "
                    "(oppure dai al bot i permessi per rimuovere i messaggi).",
                )
            except Exception:
                log.warning("Could not warn about unredacted credentials in %s", room_id)

    async def _run_sync_task(self, connector: BaseConnector) -> int:
        """Sync del connettore con single-flight: le chiamate concorrenti attendono
        la sync già in corso invece di avviarne un'altra."""
        prev = self._sync_tasks.get(connector.name)
        if prev is not None and not prev.done():
            task = prev
        else:
            task = asyncio.create_task(self._tracked_sync(connector))
            self._sync_tasks[connector.name] = task
        try:
            return await asyncio.shield(task)
        except asyncio.CancelledError:
            current = asyncio.current_task()
            if current is not None and current.cancelling():
                raise
            # La sync è stata annullata (es. logout): non è un errore per chi aspettava.
            return 0
        finally:
            if task.done() and self._sync_tasks.get(connector.name) is task:
                self._sync_tasks.pop(connector.name, None)

    async def _tracked_sync(self, connector: BaseConnector) -> int:
        try:
            count = await self.sync_connector(connector)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            await self._record_sync_failure(connector, exc)
            raise
        self._reset_backoff(connector)
        return count

    def _reset_backoff(self, connector: BaseConnector) -> None:
        self._sync_failures.pop(connector.name, None)
        self._next_poll_at.pop(connector.name, None)
        self._session_alerted.discard(connector.name)

    def poll_due(self, connector: BaseConnector, now: float | None = None) -> bool:
        """True se il backoff del connettore permette un nuovo poll."""
        current = time.monotonic() if now is None else now
        return current >= self._next_poll_at.get(connector.name, 0.0)

    async def _record_sync_failure(self, connector: BaseConnector, exc: Exception) -> None:
        failures = self._sync_failures.get(connector.name, 0) + 1
        self._sync_failures[connector.name] = failures
        delay = min(self.poll_interval_s * (2 ** failures), MAX_POLL_BACKOFF_SECONDS)
        if isinstance(exc, RateLimitedError) and exc.retry_after_s:
            delay = max(delay, min(exc.retry_after_s, MAX_POLL_BACKOFF_SECONDS))
        self._next_poll_at[connector.name] = time.monotonic() + delay
        log.warning(
            "Sync %s failed (%d in a row), next poll in %ds: %s",
            connector.name,
            failures,
            delay,
            exc,
        )

        if connector.name in self._session_alerted:
            return
        if isinstance(exc, SessionExpiredError):
            text = (
                f"La sessione {connector.display_name} sembra scaduta o revocata ({exc}). "
                "Invia di nuovo `login` per ricollegare l'account: nel frattempo il bridge "
                "riprova sempre più di rado."
            )
        elif isinstance(exc, RateLimitedError):
            text = (
                f"{connector.display_name} sta limitando o bloccando le richieste del bridge ({exc}). "
                "Il polling rallenta; se il problema continua aggiorna i cookie con `login-cookie`."
            )
        else:
            return
        self._session_alerted.add(connector.name)
        await self._notify_management_rooms(connector, text)

    async def _notify_management_rooms(self, connector: BaseConnector, text: str) -> None:
        bot_mxid = self._bot_mxid(connector)
        for room_id in self.store.get_management_rooms(connector.name):
            try:
                await self.matrix.send_text(bot_mxid, room_id, text)
            except Exception as exc:
                log.warning("Could not notify management room %s: %s", room_id, exc)

    async def _sync_and_report(
        self, connector: BaseConnector, room_id: str, *, initial: bool
    ) -> None:
        """Sync in background con l'esito scritto nella management room."""
        bot_mxid = self._bot_mxid(connector)
        gen = self._session_generation.get(connector.name, 0)
        try:
            count = await self._run_sync_task(connector)
        except Exception as exc:
            log.exception("Sync of %s requested from management room failed", connector.name)
            if self._session_generation.get(connector.name, 0) != gen:
                return
            text = (
                f"Sessione salvata, ma sincronizzazione iniziale {connector.display_name} fallita: {exc}"
                if initial
                else f"Sincronizzazione {connector.display_name} fallita: {exc}"
            )
            await self.matrix.send_text(bot_mxid, room_id, text)
            return
        if not initial and self._session_generation.get(connector.name, 0) == gen:
            await self.matrix.send_text(
                bot_mxid, room_id, f"Sincronizzazione completata ({count} nuovi messaggi)."
            )

    def _start_background_login(
        self, connector: BaseConnector, room_id: str, credential_input: str
    ) -> None:
        name = connector.name
        task = self._spawn(self._perform_login(connector, room_id, credential_input))
        self._login_tasks[name] = task
        task.add_done_callback(lambda done: self._forget_login_task(name, done))

    def _forget_login_task(self, name: str, done: asyncio.Task[Any]) -> None:
        if self._login_tasks.get(name) is done:
            del self._login_tasks[name]

    async def _cancel_login_task(self, connector: BaseConnector) -> None:
        pending = self._login_tasks.pop(connector.name, None)
        if pending is None or pending.done():
            return
        pending.cancel()
        await asyncio.gather(pending, return_exceptions=True)

    async def _perform_login(
        self, connector: BaseConnector, room_id: str, credential_input: str
    ) -> None:
        bot_mxid = f"@{connector.bot_localpart}:{self.domain}"
        login_gen = self._session_generation.get(connector.name, 0)
        connector.set_login_notifier(lambda text: self.matrix.send_text(bot_mxid, room_id, text))
        try:
            session = await connector.login_with_input(credential_input)
            if self._session_generation.get(connector.name, 0) != login_gen:
                await connector.logout()
                return
            self.store.save_session(connector.name, session)
            self._reset_backoff(connector)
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
        finally:
            connector.set_login_notifier(None)

        # La prima sync può essere lunga: va in background per rispondere subito a Synapse.
        self._spawn(self._sync_and_report(connector, room_id, initial=True))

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
        owner = self._primary_owner()
        recreating = force_recreate
        if not force_recreate:
            existing = self.store.get_matrix_room(connector.name, thread.id)
            if existing and (existing in self._verified_rooms or not owner):
                return existing
            if existing:
                if await self._owner_still_in_room(connector, thread, existing, owner):
                    self._verified_rooms.add(existing)
                    return existing
                log.info(
                    "Owner no longer in %s room %s for thread %s; recreating",
                    connector.name,
                    existing,
                    thread.id,
                )
                self.store.forget_bridged_room(existing)
                recreating = True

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
        self._verified_rooms.add(room_id)
        if recreating and not force_recreate:
            # Stanza nuova al posto di una abbandonata: ripubblica i messaggi recenti del thread.
            self._backfill_threads.setdefault(connector.name, set()).add(thread.id)
            connector.invalidate_thread(thread.id)
        return room_id

    async def _owner_still_in_room(
        self,
        connector: BaseConnector,
        thread: ExternalThread,
        room_id: str,
        owner: str,
    ) -> bool:
        """True se l'owner è ancora joined/invited; in caso di dubbio (errori di rete) non ricrea."""
        try:
            membership = await self.matrix.get_membership(
                self._thread_creator_mxid(connector, thread), room_id, owner
            )
        except httpx.HTTPError as exc:
            log.warning("Membership check failed for %s: %s", room_id, exc)
            return True
        return membership in ("join", "invite")

    def _persist_updated_session(self, connector: BaseConnector) -> None:
        updated_session = connector.consume_updated_session()
        if updated_session is not None:
            self.store.save_session(connector.name, updated_session)

    async def sync_connector(self, connector: BaseConnector) -> int:
        async with self._connector_lock(connector):
            return await self._sync_connector_locked(connector)

    async def _sync_connector_locked(self, connector: BaseConnector) -> int:
        gen = self._session_generation.get(connector.name, 0)
        st = await connector.status()
        if not st.connected:
            return 0

        try:
            threads, messages = await connector.fetch_updates()
        finally:
            if self._session_generation.get(connector.name, 0) == gen:
                self._persist_updated_session(connector)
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
            backfill = msg.thread_id in self._backfill_threads.get(connector.name, set())
            if self.store.is_message_seen(connector.name, msg.id) and not backfill:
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
                connector.invalidate_thread(msg.thread_id)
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
                    connector.invalidate_thread(msg.thread_id)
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
                    connector.invalidate_thread(msg.thread_id)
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
                    connector.invalidate_thread(msg.thread_id)
                    continue
            except Exception as exc:
                log.warning(
                    "Failed sending %s message %s to %s: %s",
                    connector.name,
                    msg.id,
                    room_id,
                    exc,
                )
                connector.invalidate_thread(msg.thread_id)
                continue
            self.store.mark_message_seen(connector.name, msg.id)
            bridged_count += 1

        pending_backfill = self._backfill_threads.get(connector.name)
        if pending_backfill:
            # Ripubblicati (o ritentati come messaggi normali se l'invio è fallito): fine del recupero.
            pending_backfill.difference_update({m.thread_id for m in messages})
        return bridged_count


def create_web_app(bridge: AppserviceBridge) -> web.Application:
    """Build aiohttp web application implementing the Matrix Appservice HTTP API."""

    def _authorized(request: web.Request) -> bool:
        if not bridge.hs_token:
            return False
        auth = request.headers.get("Authorization", "")
        if auth.startswith("Bearer "):
            supplied = auth[len("Bearer ") :]
        else:
            supplied = request.query.get("access_token", "")
        return hmac.compare_digest(supplied.encode("utf-8"), bridge.hs_token.encode("utf-8"))

    async def handle_health(_: web.Request) -> web.Response:
        return web.json_response({"ok": True})

    async def handle_transaction(request: web.Request) -> web.Response:
        if not _authorized(request):
            return web.json_response({"errcode": "M_FORBIDDEN"}, status=403)
        try:
            payload = await request.json()
        except ValueError:
            return web.json_response({"errcode": "M_NOT_JSON"}, status=400)
        events = payload.get("events") or []
        await bridge.handle_transaction(events, txn_id=request.match_info["txn_id"])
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


async def poll_once(bridge: AppserviceBridge) -> None:
    """Un giro di polling: salta i connettori in backoff dopo errori recenti."""
    for connector in bridge.connectors.values():
        if not bridge.poll_due(connector):
            continue
        try:
            await bridge._run_sync_task(connector)
        except Exception:
            # Backoff e avviso all'utente sono già gestiti da _record_sync_failure.
            log.debug("Polling failed for connector %s", connector.name, exc_info=True)


async def _poll_loop(bridge: AppserviceBridge, interval_s: int) -> None:
    while True:
        await poll_once(bridge)
        await asyncio.sleep(interval_s)


def build_connectors() -> list[BaseConnector]:
    return [
        SubitoConnector(),
        VintedConnector(),
        EbayConnector(),
        AirbnbConnector(),
        WallapopConnector(),
        EmailConnector(),
    ]


async def main() -> None:
    domain = (os.getenv("MATRIX_DOMAIN") or "example.com").strip()
    homeserver = (os.getenv("MATRIX_HOMESERVER") or "http://synapse:8008").strip()
    data_dir = Path(os.getenv("BRIDGE_DATA_DIR") or "/data")
    reg_as_token, reg_hs_token = load_registration_tokens(
        os.getenv("REGISTRATION_PATH") or "/data/registration.yaml"
    )
    as_token = (os.getenv("AS_TOKEN") or reg_as_token).strip()
    hs_token = (os.getenv("HS_TOKEN") or reg_hs_token).strip()
    if not as_token or not hs_token:
        raise RuntimeError("AS_TOKEN and HS_TOKEN (or registration.yaml) must be configured.")

    allowed_users = parse_allowed_users(os.getenv("ALLOWED_USERS", ""))
    if not allowed_users:
        log.warning(
            "ALLOWED_USERS is empty: nobody can use the bridge bots. "
            "Set ALLOWED_USERS=@you:%s in .env and restart custom-bridge.",
            domain,
        )
    poll_interval = max(5, int(os.getenv("POLL_INTERVAL_SECONDS") or "20"))
    listen_host = os.getenv("AS_LISTEN_HOST") or "0.0.0.0"
    listen_port = int(os.getenv("AS_LISTEN_PORT") or "29340")

    store = BridgeStore(data_dir / "bridge.db")
    matrix = MatrixAppserviceClient(homeserver, as_token, domain)
    connectors = build_connectors()

    bridge = AppserviceBridge(
        matrix=matrix,
        store=store,
        connectors=connectors,
        allowed_users=allowed_users,
        hs_token=hs_token,
        domain=domain,
        poll_interval_s=poll_interval,
    )
    await bridge.initialize()

    app = create_web_app(bridge)
    runner = web.AppRunner(app)
    await runner.setup()
    site = web.TCPSite(runner, listen_host, listen_port)
    await site.start()
    log.info("custom-bridge listening on %s:%s for domain %s", listen_host, listen_port, domain)

    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, stop.set)
        except NotImplementedError:
            pass

    poll_task = asyncio.create_task(_poll_loop(bridge, poll_interval))
    try:
        await stop.wait()
    finally:
        poll_task.cancel()
        await bridge.shutdown()
        await runner.cleanup()
        for c in connectors:
            await c.close()
        await matrix.close()
        store.close()


if __name__ == "__main__":
    asyncio.run(main())
