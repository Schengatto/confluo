from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from ..base import ConnectorError

REFRESH_MARGIN_SECONDS = 300
DEFAULT_LIFETIME_SECONDS = 3600
INVALID_LIFETIME_MESSAGE = "Microsoft ha restituito una scadenza del token non valida."
MISSING_REFRESH_TOKEN_MESSAGE = (
    "Microsoft non ha restituito un refresh token: verifica lo scope offline_access."
)


@dataclass(frozen=True)
class OAuthTokens:
    access_token: str = field(repr=False)
    refresh_token: str = field(repr=False)
    expires_at: float

    def expires_soon(self, now: float) -> bool:
        return self.expires_at - now <= REFRESH_MARGIN_SECONDS

    def to_session(self) -> dict[str, Any]:
        return {
            "access_token": self.access_token,
            "refresh_token": self.refresh_token,
            "access_token_expires_at": self.expires_at,
        }

    @classmethod
    def from_session(cls, session: dict[str, Any]) -> OAuthTokens:
        access_token = session["access_token"]
        refresh_token = session["refresh_token"]
        if not isinstance(access_token, str) or not isinstance(refresh_token, str):
            raise TypeError("tokens must be strings")
        return cls(access_token, refresh_token, float(session["access_token_expires_at"]))

    @classmethod
    def from_token_response(
        cls, payload: dict[str, Any], now: float, previous_refresh_token: str = ""
    ) -> OAuthTokens:
        access_token = payload.get("access_token")
        if not access_token:
            raise ConnectorError("Microsoft non ha restituito un access token.")
        refresh_token = payload.get("refresh_token") or previous_refresh_token
        if not refresh_token:
            raise ConnectorError(MISSING_REFRESH_TOKEN_MESSAGE)
        try:
            lifetime = int(payload.get("expires_in", DEFAULT_LIFETIME_SECONDS))
        except (TypeError, ValueError, OverflowError):
            raise ConnectorError(INVALID_LIFETIME_MESSAGE) from None
        return cls(access_token, refresh_token, now + lifetime)
