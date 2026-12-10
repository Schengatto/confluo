from __future__ import annotations

import asyncio
from typing import Any

from test_appservice import (  # noqa: F401
    INVITE_EVENT,
    bridge_env,
    command_event,
    sent_texts,
    stub_background_login,
)


def test_second_background_login_awaits_cancelled_first_and_keeps_its_notifier(bridge_env) -> None:
    async def _run() -> None:
        bridge, store, matrix_transport, _, subito = bridge_env
        await bridge.initialize()
        await bridge.handle_transaction([INVITE_EVENT])
        events: list[str] = []
        second_may_finish = asyncio.Event()

        async def login(raw_input: str) -> dict[str, Any]:
            if raw_input.endswith("first"):
                try:
                    await asyncio.Event().wait()
                except asyncio.CancelledError:
                    events.append("first-cancelled")
                    raise
            events.append("second-started")
            await subito.notify_login_progress("second-progress")
            await second_may_finish.wait()
            events.append("second-finished")
            return {"token": "second"}

        stub_background_login(subito, login)
        await bridge.handle_transaction([command_event("login microsoft first")])
        await asyncio.sleep(0)
        first_task = bridge._login_tasks["subito"]

        await bridge.handle_transaction([command_event("login microsoft second", "$command2")])
        assert first_task.done()
        assert events == ["first-cancelled"]

        await asyncio.sleep(0)
        await asyncio.sleep(0)
        assert events == ["first-cancelled", "second-started"]
        assert subito._login_notifier is not None
        assert "second-progress" in sent_texts(matrix_transport)

        second_may_finish.set()
        await bridge.drain_background()

        assert events == ["first-cancelled", "second-started", "second-finished"]
        assert store.get_session("subito") == {"token": "second"}
        assert subito._login_notifier is None
        store.close()

    asyncio.run(_run())
