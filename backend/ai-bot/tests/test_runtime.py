import asyncio
from unittest.mock import AsyncMock, MagicMock

import pytest

import bot as bot_module

BOT_USER_ID = "@claudebot:example.com"
ALLOWED_USER = "@alice:example.com"


@pytest.fixture(autouse=True)
def fast_retries(monkeypatch):
    monkeypatch.setattr(bot_module, "ALLOWED_USERS", {ALLOWED_USER})
    monkeypatch.setattr(bot_module, "RETRY_INITIAL_SECONDS", 0.01)
    monkeypatch.setattr(bot_module, "RETRY_MAX_SECONDS", 0.05)


class SlowProvider:
    """Replies only when the test releases the matching prompt."""

    def __init__(self) -> None:
        self.release: dict[str, asyncio.Event] = {}
        self.started: list[str] = []

    async def reply(self, history):
        prompt = history[-1]["content"]
        self.started.append(prompt)
        event = self.release.setdefault(prompt, asyncio.Event())
        await event.wait()
        return f"re: {prompt}", f"re: {prompt}"


def make_bot(provider) -> bot_module.Bot:
    bot = bot_module.Bot("claudebot", "secret", provider=provider)
    client = MagicMock()
    client.user_id = BOT_USER_ID
    client.room_typing = AsyncMock()
    client.room_send = AsyncMock()
    client.close = AsyncMock()
    bot.client = client
    return bot


def dm(room_id: str) -> MagicMock:
    room = MagicMock()
    room.room_id = room_id
    room.member_count = 2
    return room


def text_event(body: str) -> MagicMock:
    event = MagicMock()
    event.sender = ALLOWED_USER
    event.body = body
    return event


def sent_bodies(bot) -> list[tuple[str, str]]:
    return [(c.args[0], c.args[2]["body"]) for c in bot.client.room_send.await_args_list]


def test_on_message_does_not_block_sync_and_keeps_room_order():
    async def _run():
        provider = SlowProvider()
        bot = make_bot(provider)

        # The callback returns immediately even though the model has not answered yet.
        await asyncio.wait_for(bot.on_message(dm("!a"), text_event("uno")), 0.5)
        await asyncio.wait_for(bot.on_message(dm("!a"), text_event("due")), 0.5)
        await asyncio.wait_for(bot.on_message(dm("!b"), text_event("altro")), 0.5)
        await asyncio.sleep(0.01)

        # Room !b is served while room !a is still waiting; "due" waits for "uno".
        assert provider.started == ["uno", "altro"]
        provider.release.setdefault("altro", asyncio.Event()).set()
        await asyncio.sleep(0.01)
        assert ("!b", "re: altro") in sent_bodies(bot)

        provider.release.setdefault("due", asyncio.Event()).set()
        provider.release.setdefault("uno", asyncio.Event()).set()
        while bot.tasks:
            await asyncio.sleep(0.01)
        room_a = [body for room, body in sent_bodies(bot) if room == "!a"]
        assert room_a == ["re: uno", "re: due"]

    asyncio.run(_run())


def test_close_cancels_pending_replies():
    async def _run():
        bot = make_bot(SlowProvider())
        await bot.on_message(dm("!a"), text_event("ciao"))
        await asyncio.sleep(0.01)
        assert len(bot.tasks) == 1
        await bot.close()
        assert not bot.tasks
        bot.client.close.assert_awaited_once()

    asyncio.run(_run())


def test_run_forever_retries_after_login_error_until_stopped():
    async def _run():
        stop = asyncio.Event()
        bot = make_bot(MagicMock())
        attempts = 0

        async def flaky_run():
            nonlocal attempts
            attempts += 1
            if attempts < 3:
                raise RuntimeError("Login di claudebot fallito: M_FORBIDDEN")
            stop.set()

        bot.run = flaky_run
        await asyncio.wait_for(bot.run_forever(stop), 2)
        assert attempts == 3

    asyncio.run(_run())


def test_failing_bot_does_not_stop_the_others():
    async def _run():
        stop = asyncio.Event()
        broken = make_bot(MagicMock())
        healthy = make_bot(MagicMock())
        broken_attempts = 0
        healthy_running = asyncio.Event()

        async def always_fails():
            nonlocal broken_attempts
            broken_attempts += 1
            raise RuntimeError("boom")

        async def runs_until_cancelled():
            healthy_running.set()
            await asyncio.Event().wait()

        broken.run = always_fails
        healthy.run = runs_until_cancelled
        tasks = [
            asyncio.create_task(broken.run_forever(stop)),
            asyncio.create_task(healthy.run_forever(stop)),
        ]
        await healthy_running.wait()
        while broken_attempts < 3:
            await asyncio.sleep(0.01)
        assert not tasks[1].done()

        stop.set()
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)

    asyncio.run(_run())
