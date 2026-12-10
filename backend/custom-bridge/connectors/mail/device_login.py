from __future__ import annotations

import asyncio
import time
from collections.abc import Awaitable, Callable

from ..base import ConnectorError
from .microsoft_identity import DeviceAuthorization, MicrosoftIdentityClient
from .oauth_tokens import OAuthTokens

SLOW_DOWN_INCREMENT_SECONDS = 5
CONTINUE_ERRORS = frozenset({"authorization_pending", "unreachable"})
EXPIRED_ERRORS = frozenset({"expired_token", "bad_verification_code"})
CODE_EXPIRED_MESSAGE = "Codice Microsoft scaduto: ripeti `login microsoft <email>`."
DECLINED_MESSAGE = "Accesso Microsoft rifiutato: l'autorizzazione è stata negata."


def device_code_message(authorization: DeviceAuthorization) -> str:
    minutes = max(1, authorization.expires_in // 60)
    return (
        f"Accesso Microsoft: apri {authorization.verification_uri} "
        f"e inserisci il codice `{authorization.user_code}`. "
        f"Il codice scade tra {minutes} minuti."
    )


def _failure_for(error: str) -> ConnectorError:
    if error == "authorization_declined":
        return ConnectorError(DECLINED_MESSAGE)
    if error in EXPIRED_ERRORS:
        return ConnectorError(CODE_EXPIRED_MESSAGE)
    return ConnectorError(f"Accesso Microsoft non riuscito ({error}).")


async def wait_for_device_tokens(
    client: MicrosoftIdentityClient,
    authorization: DeviceAuthorization,
    sleep: Callable[[float], Awaitable[None]] = asyncio.sleep,
    clock: Callable[[], float] = time.monotonic,
) -> OAuthTokens:
    deadline = clock() + authorization.expires_in
    interval = authorization.interval
    while True:
        await sleep(interval)
        if clock() > deadline:
            raise ConnectorError(CODE_EXPIRED_MESSAGE)
        poll = await client.poll_device_token(authorization)
        if poll.tokens is not None:
            return poll.tokens
        if poll.error == "slow_down":
            interval += SLOW_DOWN_INCREMENT_SECONDS
        elif poll.error not in CONTINUE_ERRORS:
            raise _failure_for(poll.error)
