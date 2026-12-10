from __future__ import annotations

import asyncio
import time
from collections.abc import Awaitable, Callable
from dataclasses import replace

from ..base import ConnectorError, LoginNotifier, SessionExpiredError
from .device_login import device_code_message, wait_for_device_tokens
from .microsoft_identity import MicrosoftIdentityClient, load_microsoft_identity_settings
from .microsoft_settings import microsoft_account
from .oauth_tokens import OAuthTokens
from .settings import MailAccount

NOT_CONFIGURED_MESSAGE = (
    "Login Microsoft non configurato sul server: imposta EMAIL_MS_CLIENT_ID "
    "(vedi README del custom-bridge)."
)
LOGIN_PENDING_MESSAGE = "Un login Microsoft è già in corso."


class MicrosoftSessions:
    def __init__(
        self,
        identity: MicrosoftIdentityClient | None,
        sleep: Callable[[float], Awaitable[None]] = asyncio.sleep,
        clock: Callable[[], float] = time.time,
    ) -> None:
        self._identity = identity
        self._sleep = sleep
        self._clock = clock
        self._login_pending = False
        self._refresh_lock = asyncio.Lock()
        self._refreshed: dict[str, OAuthTokens] = {}

    @property
    def configured(self) -> bool:
        return self._identity is not None

    async def sign_in(self, address: str, notify: LoginNotifier) -> MailAccount:
        if self._identity is None:
            raise ConnectorError(NOT_CONFIGURED_MESSAGE)
        if self._login_pending:
            raise ConnectorError(LOGIN_PENDING_MESSAGE)
        self._login_pending = True
        try:
            authorization = await self._identity.start_device_authorization()
            await notify(device_code_message(authorization))
            tokens = await wait_for_device_tokens(
                self._identity, authorization, self._sleep, self._clock
            )
        finally:
            self._login_pending = False
        self._refreshed.pop(address, None)
        return microsoft_account(address, tokens)

    def forget_refreshed_tokens(self) -> None:
        self._refreshed.clear()

    async def ensure_fresh(self, account: MailAccount) -> MailAccount:
        if not self._needs_refresh(account):
            return account
        if self._identity is None:
            raise SessionExpiredError(NOT_CONFIGURED_MESSAGE)
        async with self._refresh_lock:
            account = self._newest(account)
            if not self._needs_refresh(account):
                return account
            refreshed = replace(account, oauth=await self._identity.refresh(account.oauth))
            self._refreshed[refreshed.address] = refreshed.oauth
            return refreshed

    def _newest(self, account: MailAccount) -> MailAccount:
        known = self._refreshed.get(account.address)
        if known is None or known.expires_at <= account.oauth.expires_at:
            return account
        return replace(account, oauth=known)

    def _needs_refresh(self, account: MailAccount) -> bool:
        return account.oauth is not None and account.oauth.expires_soon(self._clock())


def default_microsoft_sessions() -> MicrosoftSessions:
    settings = load_microsoft_identity_settings()
    return MicrosoftSessions(MicrosoftIdentityClient(settings) if settings else None)
