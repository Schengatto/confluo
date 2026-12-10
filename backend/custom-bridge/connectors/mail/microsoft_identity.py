from __future__ import annotations

import logging
import os
import re
import time
from collections.abc import Callable, Mapping
from dataclasses import dataclass, field
from typing import Any

import httpx

from ..base import ConnectorError, SessionExpiredError
from .oauth_tokens import OAuthTokens

logger = logging.getLogger(__name__)

AUTHORITY = "https://login.microsoftonline.com"
SCOPE = (
    "offline_access https://outlook.office.com/IMAP.AccessAsUser.All "
    "https://outlook.office.com/SMTP.Send"
)
DEVICE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
REFRESH_GRANT_TYPE = "refresh_token"
DEFAULT_TENANT = "common"
DEFAULT_INTERVAL_SECONDS = 5
REQUEST_TIMEOUT_SECONDS = 20
TENANT_PATTERN = re.compile(r"^[A-Za-z0-9.-]+$")
ERROR_CODE_PATTERN = re.compile(r"[a-z_]{1,40}")
UNREACHABLE = "unreachable"
SESSION_EXPIRED_MESSAGE = "Sessione Microsoft scaduta o revocata: ripeti `login microsoft <email>`."
REFRESH_TRANSIENT_MESSAGE = "Rinnovo token Microsoft non riuscito: riprovo più tardi."


@dataclass(frozen=True)
class MicrosoftIdentitySettings:
    client_id: str
    tenant: str


@dataclass(frozen=True)
class DeviceAuthorization:
    device_code: str = field(repr=False)
    user_code: str
    verification_uri: str
    expires_in: int
    interval: int


@dataclass(frozen=True)
class TokenPoll:
    tokens: OAuthTokens | None
    error: str


def load_microsoft_identity_settings(
    environ: Mapping[str, str] = os.environ,
) -> MicrosoftIdentitySettings | None:
    client_id = environ.get("EMAIL_MS_CLIENT_ID", "").strip()
    if not client_id:
        return None
    tenant = environ.get("EMAIL_MS_TENANT", "").strip() or DEFAULT_TENANT
    if not TENANT_PATTERN.match(tenant):
        logger.warning("EMAIL_MS_TENANT is invalid: Microsoft login is disabled")
        return None
    return MicrosoftIdentitySettings(client_id=client_id, tenant=tenant)


def _json_body(response: httpx.Response) -> dict[str, Any]:
    try:
        body = response.json()
    except ValueError:
        return {}
    return body if isinstance(body, dict) else {}


def _error_code(response: httpx.Response) -> str:
    error = _json_body(response).get("error")
    if error is None:
        return f"http_{response.status_code}"
    if isinstance(error, str) and ERROR_CODE_PATTERN.fullmatch(error):
        return error
    return "unknown_error"


class MicrosoftIdentityClient:
    def __init__(
        self,
        settings: MicrosoftIdentitySettings,
        transport: httpx.AsyncBaseTransport | None = None,
        clock: Callable[[], float] = time.time,
    ) -> None:
        self._settings = settings
        self._transport = transport
        self._clock = clock

    def _endpoint(self, name: str) -> str:
        return f"{AUTHORITY}/{self._settings.tenant}/oauth2/v2.0/{name}"

    async def _post(self, name: str, form: dict[str, str]) -> httpx.Response:
        async with httpx.AsyncClient(
            transport=self._transport, timeout=REQUEST_TIMEOUT_SECONDS
        ) as client:
            return await client.post(self._endpoint(name), data=form)

    async def start_device_authorization(self) -> DeviceAuthorization:
        form = {"client_id": self._settings.client_id, "scope": SCOPE}
        try:
            response = await self._post("devicecode", form)
        except httpx.HTTPError as error:
            raise ConnectorError(
                f"Impossibile avviare l'accesso Microsoft ({type(error).__name__})."
            ) from None
        if response.status_code != 200:
            raise ConnectorError(
                f"Impossibile avviare l'accesso Microsoft ({_error_code(response)})."
            )
        body = _json_body(response)
        try:
            return DeviceAuthorization(
                device_code=str(body["device_code"]),
                user_code=str(body["user_code"]),
                verification_uri=str(body["verification_uri"]),
                expires_in=int(body["expires_in"]),
                interval=int(body.get("interval") or DEFAULT_INTERVAL_SECONDS),
            )
        except (KeyError, TypeError, ValueError):
            raise ConnectorError(
                "Impossibile avviare l'accesso Microsoft (risposta non valida)."
            ) from None

    async def poll_device_token(self, authorization: DeviceAuthorization) -> TokenPoll:
        form = {
            "client_id": self._settings.client_id,
            "grant_type": DEVICE_GRANT_TYPE,
            "device_code": authorization.device_code,
        }
        try:
            response = await self._post("token", form)
        except httpx.HTTPError:
            return TokenPoll(tokens=None, error=UNREACHABLE)
        if response.status_code >= 500:
            return TokenPoll(tokens=None, error=UNREACHABLE)
        if response.status_code != 200:
            return TokenPoll(tokens=None, error=_error_code(response))
        tokens = OAuthTokens.from_token_response(_json_body(response), self._clock())
        return TokenPoll(tokens=tokens, error="")

    async def refresh(self, tokens: OAuthTokens) -> OAuthTokens:
        form = {
            "client_id": self._settings.client_id,
            "grant_type": REFRESH_GRANT_TYPE,
            "refresh_token": tokens.refresh_token,
            "scope": SCOPE,
        }
        try:
            response = await self._post("token", form)
        except httpx.HTTPError:
            raise ConnectorError(REFRESH_TRANSIENT_MESSAGE) from None
        if response.status_code >= 500:
            raise ConnectorError(REFRESH_TRANSIENT_MESSAGE)
        if response.status_code != 200:
            raise self._refresh_rejection(response)
        body = _json_body(response)
        if not body:
            raise ConnectorError(REFRESH_TRANSIENT_MESSAGE)
        return OAuthTokens.from_token_response(
            body, self._clock(), previous_refresh_token=tokens.refresh_token
        )

    @staticmethod
    def _refresh_rejection(response: httpx.Response) -> ConnectorError:
        error = _error_code(response)
        if error == "invalid_grant":
            return SessionExpiredError(SESSION_EXPIRED_MESSAGE)
        return ConnectorError(f"Rinnovo token Microsoft rifiutato ({error}).")
