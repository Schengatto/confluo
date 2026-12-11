"""Heuristics that tell automated or list mail from personal mail."""

from email.message import EmailMessage
from email.utils import parseaddr

BULK_PRECEDENCE_VALUES = frozenset({"bulk", "list", "junk"})
BULK_PRESENCE_HEADERS = ("List-Unsubscribe", "List-Id", "X-Autoreply", "X-Autorespond")
AUTOMATED_SENDER_LOCAL_PARTS = frozenset(
    {
        "no-reply",
        "noreply",
        "donotreply",
        "do-not-reply",
        "mailer-daemon",
        "postmaster",
        "notifications",
        "notification",
        "newsletter",
    }
)


def _has_automated_sender(message: EmailMessage) -> bool:
    _, address = parseaddr(str(message.get("From", "")))
    local_part = address.partition("@")[0].strip().lower()
    return local_part in AUTOMATED_SENDER_LOCAL_PARTS


def _has_bulk_headers(message: EmailMessage) -> bool:
    if any(message.get(name) is not None for name in BULK_PRESENCE_HEADERS):
        return True
    precedence = str(message.get("Precedence", "")).strip().lower()
    return precedence in BULK_PRECEDENCE_VALUES


def _is_auto_submitted(message: EmailMessage) -> bool:
    value = message.get("Auto-Submitted")
    return value is not None and str(value).strip().lower() != "no"


def _has_null_return_path(message: EmailMessage) -> bool:
    return_path = message.get("Return-Path")
    return return_path is not None and "".join(str(return_path).split()) == "<>"


def is_bulk(message: EmailMessage) -> bool:
    """Return True for newsletters, notifications, list mail, auto-replies and bounces."""
    return (
        _has_bulk_headers(message)
        or _is_auto_submitted(message)
        or _has_automated_sender(message)
        or _has_null_return_path(message)
    )
