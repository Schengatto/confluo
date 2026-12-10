from __future__ import annotations

from typing import Any


def xoauth2_payload(address: str, access_token: str) -> str:
    return f"user={address}\x01auth=Bearer {access_token}\x01\x01"


class Xoauth2Responder:
    def __init__(self, address: str, access_token: str) -> None:
        self._payload = xoauth2_payload(address, access_token)
        self._answered = False

    def __call__(self, challenge: Any = None) -> str:
        if self._answered:
            return ""
        self._answered = True
        return self._payload
