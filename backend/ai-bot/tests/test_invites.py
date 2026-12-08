import asyncio
from unittest.mock import AsyncMock, MagicMock

import pytest
from nio import InviteMemberEvent
from nio.rooms import MatrixInvitedRoom

import bot as bot_module

BOT_USER_ID = "@claudebot:example.com"
ALLOWED_USER = "@alice:example.com"
STRANGER = "@mallory:example.com"


@pytest.fixture(autouse=True)
def allowed_users(monkeypatch):
    monkeypatch.setattr(bot_module, "ALLOWED_USERS", {ALLOWED_USER})


def invited_room(room_id: str, inviter: str) -> MatrixInvitedRoom:
    room = MatrixInvitedRoom(room_id, BOT_USER_ID)
    room.inviter = inviter
    return room


def make_bot(pending_invites: list[MatrixInvitedRoom]) -> bot_module.Bot:
    bot = bot_module.Bot("claudebot", "secret", provider=MagicMock())
    client = MagicMock()
    client.user_id = BOT_USER_ID
    client.invited_rooms = {}

    async def initial_sync(**_kwargs):
        client.invited_rooms = {room.room_id: room for room in pending_invites}

    client.sync = AsyncMock(side_effect=initial_sync)
    client.sync_forever = AsyncMock()
    client.join = AsyncMock()
    client.room_leave = AsyncMock()
    bot.client = client
    bot.login = AsyncMock()
    return bot


def test_run_joins_invites_received_while_offline():
    bot = make_bot([invited_room("!pending:example.com", ALLOWED_USER)])

    asyncio.run(bot.run())

    bot.client.join.assert_awaited_once_with("!pending:example.com")
    bot.client.room_leave.assert_not_awaited()


def test_run_leaves_pending_invites_from_users_not_allowed():
    bot = make_bot([invited_room("!spam:example.com", STRANGER)])

    asyncio.run(bot.run())

    bot.client.room_leave.assert_awaited_once_with("!spam:example.com")
    bot.client.join.assert_not_awaited()


def test_run_handles_pending_invites_before_live_sync_starts():
    bot = make_bot([invited_room("!pending:example.com", ALLOWED_USER)])
    bot.client.sync_forever = AsyncMock(side_effect=lambda **_: bot.client.join.assert_awaited())

    asyncio.run(bot.run())

    bot.client.sync_forever.assert_awaited_once()


def test_live_invite_from_allowed_user_is_accepted():
    bot = make_bot([])
    room = invited_room("!live:example.com", ALLOWED_USER)
    event = MagicMock(spec=InviteMemberEvent, state_key=BOT_USER_ID, membership="invite", sender=ALLOWED_USER)

    asyncio.run(bot.on_invite(room, event))

    bot.client.join.assert_awaited_once_with("!live:example.com")


def test_live_invite_for_another_user_is_ignored():
    bot = make_bot([])
    room = invited_room("!other:example.com", ALLOWED_USER)
    event = MagicMock(spec=InviteMemberEvent, state_key="@bob:example.com", membership="invite", sender=ALLOWED_USER)

    asyncio.run(bot.on_invite(room, event))

    bot.client.join.assert_not_awaited()
    bot.client.room_leave.assert_not_awaited()
