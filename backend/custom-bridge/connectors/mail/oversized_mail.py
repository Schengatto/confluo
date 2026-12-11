"""Size guard for IMAP downloads: oversized messages become a headers-only notice."""

import email
import email.policy
import logging
import re

logger = logging.getLogger(__name__)

MAX_MESSAGE_BYTES = 25 * 1024 * 1024
MESSAGE_SIZE_PATTERN = re.compile(rb"RFC822\.SIZE (\d+)")
BODY_HEADERS = ("Content-Type", "Content-Transfer-Encoding", "Content-Disposition")


def message_size(fetch_response: list) -> int | None:
    """RFC822.SIZE reported by a FETCH response, or None when the server omits it."""
    for item in fetch_response:
        line = item[0] if isinstance(item, tuple) else item
        match = MESSAGE_SIZE_PATTERN.search(line or b"")
        if match:
            return int(match.group(1))
    return None


def is_oversized(size: int | None) -> bool:
    return size is not None and size > MAX_MESSAGE_BYTES


def oversized_notice(raw_headers: bytes, size: int) -> bytes:
    """Rebuild a message from its headers alone, with a short notice as the body."""
    message = email.message_from_bytes(raw_headers, policy=email.policy.default)
    logger.warning("Email %s is %s bytes: bridging its headers only", message.get("Message-ID"), size)
    for name in BODY_HEADERS:
        del message[name]
    size_megabytes = max(1, round(size / (1024 * 1024)))
    message.set_content(
        f"[Messaggio troppo grande ({size_megabytes} MB): aprilo nel tuo client di posta]"
    )
    return message.as_bytes()
