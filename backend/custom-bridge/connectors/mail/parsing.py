"""Turn raw RFC 822 bytes into a threaded, display-ready mail record."""

import email
import email.policy
import re
from dataclasses import dataclass
from datetime import timezone
from email.message import EmailMessage
from email.utils import parsedate_to_datetime
from html.parser import HTMLParser

from .bulk_filter import is_bulk

NO_SUBJECT = "(senza oggetto)"
SUBJECT_PREFIX = re.compile(r"^\s*(?:re|r|fwd|fw|i|aw|wg)\s*:\s*", re.IGNORECASE)
MESSAGE_ID_PATTERN = re.compile(r"<[^<>\s]+>")
QUOTE_HEADER = re.compile(
    r"^(?:On|Il)\s[^\n]*"
    r"(?:(?:wrote|ha scritto):[ \t]*$"
    r"|\n[^\n]*(?:wrote|ha scritto):[ \t]*(?=\n+[ \t]*>))",
    re.MULTILINE,
)
EXCESS_NEWLINES = re.compile(r"\n{3,}")
BLOCK_TAGS = frozenset({"p", "div", "br", "li", "tr", "h1", "h2", "h3", "h4", "h5", "h6"})
SKIPPED_TAGS = frozenset({"style", "script", "head", "blockquote"})


@dataclass(frozen=True)
class ParsedMail:
    """One incoming message reduced to the fields the connector needs."""

    message_id: str
    root_id: str
    references: tuple[str, ...]
    subject: str
    from_address: str
    from_name: str
    reply_to_addresses: tuple[str, ...]
    timestamp_ms: int
    text: str
    is_bulk: bool


class _HtmlTextExtractor(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.chunks: list[str] = []
        self.skip_depth = 0

    def handle_starttag(self, tag: str, attrs: list) -> None:
        if tag in SKIPPED_TAGS:
            self.skip_depth += 1
        elif tag in BLOCK_TAGS:
            self.chunks.append("\n")

    def handle_endtag(self, tag: str) -> None:
        if tag in SKIPPED_TAGS:
            self.skip_depth = max(0, self.skip_depth - 1)
        elif tag in BLOCK_TAGS:
            self.chunks.append("\n")

    def handle_data(self, data: str) -> None:
        if not self.skip_depth:
            self.chunks.append(data)


def clean_subject(subject: str) -> str:
    """Strip reply/forward prefixes (Re:, R:, Fwd:, Fw:, I:, AW:, WG:) repeatedly."""
    cleaned = " ".join(subject.split())
    previous = None
    while previous != cleaned:
        previous = cleaned
        cleaned = SUBJECT_PREFIX.sub("", cleaned, count=1)
    return cleaned.strip() or NO_SUBJECT


def extract_reply_text(body: str) -> str:
    """Keep only the newly written text: no quotes, quote headers or signature."""
    text = _without_quote_header(body.replace("\r\n", "\n").replace("\r", "\n"))
    kept: list[str] = []
    for line in text.split("\n"):
        if line.rstrip() == "--":
            break
        if not line.lstrip().startswith(">"):
            kept.append(line)
    return EXCESS_NEWLINES.sub("\n\n", "\n".join(kept)).strip()


def _without_quote_header(text: str) -> str:
    quote_header = QUOTE_HEADER.search(text)
    if not quote_header:
        return text
    if text[: quote_header.start()].strip():
        return text[: quote_header.start()]
    return text[quote_header.end():]


def _html_to_text(html: str) -> str:
    extractor = _HtmlTextExtractor()
    extractor.feed(html)
    extractor.close()
    lines = (" ".join(line.split()) for line in "".join(extractor.chunks).split("\n"))
    return "\n".join(lines)


def _body_text(message: EmailMessage) -> str:
    body_part = message.get_body(preferencelist=("plain", "html"))
    if body_part is None:
        return ""
    try:
        content = body_part.get_content()
    except (LookupError, UnicodeDecodeError):
        content = (body_part.get_payload(decode=True) or b"").decode("utf-8", "replace")
    return _html_to_text(content) if body_part.get_content_subtype() == "html" else content


def _message_ids(value: object) -> tuple[str, ...]:
    return tuple(MESSAGE_ID_PATTERN.findall(str(value or "")))


def _timestamp_ms(message: EmailMessage) -> int:
    raw_date = str(message.get("Date", "")).strip()
    if not raw_date:
        return 0
    try:
        moment = parsedate_to_datetime(raw_date)
    except (TypeError, ValueError, IndexError):
        return 0
    if moment.tzinfo is None:
        moment = moment.replace(tzinfo=timezone.utc)
    return int(moment.timestamp() * 1000)


def _first_address(message: EmailMessage, header: str) -> tuple[str, str]:
    addresses = getattr(message.get(header), "addresses", ())
    if not addresses:
        return "", ""
    return addresses[0].addr_spec.lower(), addresses[0].display_name


def _all_addresses(message: EmailMessage, header: str) -> tuple[str, ...]:
    return tuple(address.addr_spec.lower() for address in getattr(message.get(header), "addresses", ()))


def _attachment_note(message: EmailMessage) -> str:
    count = sum(1 for _ in message.iter_attachments())
    return f"[{count} allegati non mostrati]" if count else ""


def _displayed_text(body: str, attachment_note: str) -> str:
    reply_text = extract_reply_text(body) or EXCESS_NEWLINES.sub("\n\n", body.replace("\r\n", "\n")).strip()
    return "\n\n".join(part for part in (reply_text, attachment_note) if part)


def parse_mail(raw: bytes, fallback_id: str) -> ParsedMail:
    """Parse raw message bytes; fallback_id replaces a missing Message-ID."""
    message = email.message_from_bytes(raw, policy=email.policy.default)
    own_ids = _message_ids(message.get("Message-ID"))
    message_id = own_ids[0] if own_ids else fallback_id
    in_reply_to = _message_ids(message.get("In-Reply-To"))
    references = _message_ids(message.get("References")) or in_reply_to
    root_id = (references or in_reply_to or (message_id,))[0]
    from_address, from_name = _first_address(message, "From")
    return ParsedMail(
        message_id=message_id,
        root_id=root_id,
        references=references,
        subject=clean_subject(str(message.get("Subject", ""))),
        from_address=from_address,
        from_name=from_name,
        reply_to_addresses=_all_addresses(message, "Reply-To"),
        timestamp_ms=_timestamp_ms(message),
        text=_displayed_text(_body_text(message), _attachment_note(message)),
        is_bulk=is_bulk(message),
    )
