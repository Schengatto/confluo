from __future__ import annotations

from ..base import ConnectorError, SessionExpiredError

SESSION_EXPIRED_MESSAGE = "Sessione Microsoft scaduta o revocata: ripeti `login microsoft <email>`."
PERMANENT_REFRESH_ERRORS = frozenset({
    "invalid_grant",
    "invalid_client",
    "unauthorized_client",
    "interaction_required",
})


def refresh_rejection(error: str) -> ConnectorError:
    if error in PERMANENT_REFRESH_ERRORS:
        return SessionExpiredError(SESSION_EXPIRED_MESSAGE)
    return ConnectorError(f"Rinnovo token Microsoft rifiutato ({error}).")
