"""In-memory reply targets per email thread."""

from dataclasses import dataclass

from .parsing import ParsedMail
from .settings import ADDRESS_PATTERN


@dataclass(frozen=True)
class ReplyTarget:
    """Where and how to answer a thread: latest non-self message."""

    peer_address: str
    subject: str
    last_message_id: str
    references: tuple[str, ...]

    def reply_references(self) -> tuple[str, ...]:
        """References header for a reply: earlier references plus the message answered."""
        return (*self.references, self.last_message_id)


def angle_bracketed(message_id: str) -> str:
    """Wrap a bare id in angle brackets, as required inside mail headers."""
    return message_id if message_id.startswith("<") else f"<{message_id}>"


def _reply_addresses(mail: ParsedMail, own_address: str) -> str:
    valid_reply_to = [
        address for address in mail.reply_to_addresses
        if ADDRESS_PATTERN.match(address) and address != own_address.lower()
    ]
    return ", ".join(dict.fromkeys(valid_reply_to)) or mail.from_address


def reply_target_from(mail: ParsedMail, own_address: str) -> ReplyTarget:
    """Build the reply target that answers the given incoming message."""
    return ReplyTarget(
        peer_address=_reply_addresses(mail, own_address),
        subject=mail.subject,
        last_message_id=angle_bracketed(mail.message_id),
        references=tuple(angle_bracketed(reference) for reference in mail.references),
    )


def latest_peer_message(mails: list[ParsedMail], own_address: str) -> ParsedMail | None:
    """Most recent message not written by the account itself."""
    peer_mails = [mail for mail in mails if mail.from_address and mail.from_address != own_address]
    if not peer_mails:
        return None
    return max(reversed(peer_mails), key=lambda mail: mail.timestamp_ms)
