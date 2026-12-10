"""Minimal async Matrix Client-Server API client for Application Services."""

from __future__ import annotations

import uuid
from typing import Any
from urllib.parse import quote

import httpx


class MatrixAppserviceClient:
    """Calls Synapse Client-Server API using `as_token` and `user_id` masquerading."""

    def __init__(
        self,
        homeserver_url: str,
        as_token: str,
        domain: str,
        http_client: httpx.AsyncClient | None = None,
    ) -> None:
        self.homeserver_url = homeserver_url.rstrip("/")
        self.as_token = as_token
        self.domain = domain
        self._owns_client = http_client is None
        self._client = http_client or httpx.AsyncClient(timeout=20.0)
        self._registered_users: set[str] = set()
        self._displaynames: dict[str, str] = {}

    async def close(self) -> None:
        if self._owns_client:
            await self._client.aclose()

    def _headers(self) -> dict[str, str]:
        return {"Authorization": f"Bearer {self.as_token}"}

    async def _request(
        self,
        method: str,
        path: str,
        *,
        user_id: str | None = None,
        json_body: dict[str, Any] | None = None,
    ) -> dict[str, Any]:
        params: dict[str, str] = {}
        if user_id:
            params["user_id"] = user_id
        resp = await self._client.request(
            method,
            f"{self.homeserver_url}{path}",
            headers=self._headers(),
            params=params,
            json=json_body,
        )
        resp.raise_for_status()
        if not resp.content:
            return {}
        return resp.json()

    async def ensure_user(
        self,
        localpart: str,
        displayname: str | None = None,
        avatar_url: str | None = None,
    ) -> str:
        """Register an appservice-managed user if needed and update its profile."""
        mxid = f"@{localpart}:{self.domain}"
        if mxid not in self._registered_users:
            try:
                await self._request(
                    "POST",
                    "/_matrix/client/v3/register",
                    json_body={"type": "m.login.application_service", "username": localpart},
                )
            except httpx.HTTPStatusError as exc:
                if exc.response.status_code != 400 or "M_USER_IN_USE" not in exc.response.text:
                    raise
            self._registered_users.add(mxid)

        # Il nome visualizzato si aggiorna solo quando cambia: ogni PUT genera un evento
        # m.room.member in tutte le stanze del ghost.
        if displayname and self._displaynames.get(mxid) != displayname:
            try:
                await self._request(
                    "PUT",
                    f"/_matrix/client/v3/profile/{quote(mxid)}/displayname",
                    user_id=mxid,
                    json_body={"displayname": displayname},
                )
                self._displaynames[mxid] = displayname
            except httpx.HTTPError:
                pass

        if avatar_url and avatar_url.startswith("mxc://"):
            try:
                await self._request(
                    "PUT",
                    f"/_matrix/client/v3/profile/{quote(mxid)}/avatar_url",
                    user_id=mxid,
                    json_body={"avatar_url": avatar_url},
                )
            except httpx.HTTPError:
                pass

        return mxid

    async def create_dm_room(
        self,
        creator_mxid: str,
        invite_mxid: str,
        name: str,
        topic: str = "",
    ) -> str:
        """Create a direct Matrix room and invite the target Matrix user."""
        body: dict[str, Any] = {
            "preset": "trusted_private_chat",
            "is_direct": True,
            "invite": [invite_mxid],
            "name": name,
        }
        if topic:
            body["topic"] = topic
        data = await self._request(
            "POST",
            "/_matrix/client/v3/createRoom",
            user_id=creator_mxid,
            json_body=body,
        )
        return str(data["room_id"])

    async def join_room(self, user_mxid: str, room_id: str) -> None:
        await self._request(
            "POST",
            f"/_matrix/client/v3/join/{quote(room_id)}",
            user_id=user_mxid,
            json_body={},
        )

    async def get_membership(self, as_user: str, room_id: str, target_mxid: str) -> str | None:
        """Membership of target_mxid in room_id as seen by as_user (None if unknown or no access)."""
        try:
            data = await self._request(
                "GET",
                f"/_matrix/client/v3/rooms/{quote(room_id)}/state/m.room.member/{quote(target_mxid)}",
                user_id=as_user,
            )
        except httpx.HTTPStatusError as exc:
            if exc.response.status_code in (403, 404):
                return None
            raise
        membership = data.get("membership")
        return str(membership) if membership else None

    async def invite_user(self, inviter_mxid: str, room_id: str, target_mxid: str) -> None:
        """Invite a managed user to an existing room."""
        await self._request(
            "POST",
            f"/_matrix/client/v3/rooms/{quote(room_id)}/invite",
            user_id=inviter_mxid,
            json_body={"user_id": target_mxid},
        )

    async def send_text(
        self,
        sender_mxid: str,
        room_id: str,
        text: str,
        html: str | None = None,
    ) -> str:
        txn_id = uuid.uuid4().hex
        body: dict[str, Any] = {
            "msgtype": "m.text",
            "body": text,
        }
        if html:
            body["format"] = "org.matrix.custom.html"
            body["formatted_body"] = html
        data = await self._request(
            "PUT",
            f"/_matrix/client/v3/rooms/{quote(room_id)}/send/m.room.message/{txn_id}",
            user_id=sender_mxid,
            json_body=body,
        )
        return str(data.get("event_id", ""))

    async def redact_event(
        self,
        sender_mxid: str,
        room_id: str,
        event_id: str,
        reason: str | None = None,
    ) -> None:
        """Redact an event (requires the sender to have redaction power in the room)."""
        txn_id = uuid.uuid4().hex
        body: dict[str, Any] = {"reason": reason} if reason else {}
        await self._request(
            "PUT",
            f"/_matrix/client/v3/rooms/{quote(room_id)}/redact/{quote(event_id, safe='')}/{txn_id}",
            user_id=sender_mxid,
            json_body=body,
        )
