from __future__ import annotations

import json
from typing import Any

from .oauth_tokens import OAuthTokens
from .settings import MICROSOFT_PERSONAL_DOMAINS, MailAccount, validated_address

MICROSOFT_PROVIDER = "microsoft"
IMAP_HOST = "outlook.office365.com"
IMAP_PORT = 993
SMTP_PORT = 587
PERSONAL_SMTP_HOST = "smtp-mail.outlook.com"
BUSINESS_SMTP_HOST = "smtp.office365.com"


def _json_address(stripped: str) -> Any:
    try:
        fields = json.loads(stripped)
    except json.JSONDecodeError:
        return None
    if not isinstance(fields, dict):
        return None
    if str(fields.get("provider") or "").strip().lower() != MICROSOFT_PROVIDER:
        return None
    return fields.get("email")


def _text_address(stripped: str) -> Any:
    parts = stripped.split(None, 1)
    if not parts or parts[0].lower() != MICROSOFT_PROVIDER:
        return None
    return parts[1] if len(parts) == 2 else ""


def parse_microsoft_login_input(raw: str) -> str | None:
    stripped = raw.strip()
    address = _json_address(stripped) if stripped.startswith("{") else _text_address(stripped)
    if address is None:
        return None
    return validated_address(address)


def microsoft_account(address: str, tokens: OAuthTokens) -> MailAccount:
    smtp_host = (
        PERSONAL_SMTP_HOST
        if address.rpartition("@")[2] in MICROSOFT_PERSONAL_DOMAINS
        else BUSINESS_SMTP_HOST
    )
    return MailAccount(
        address=address,
        password="",
        imap_host=IMAP_HOST,
        imap_port=IMAP_PORT,
        smtp_host=smtp_host,
        smtp_port=SMTP_PORT,
        oauth=tokens,
    )
