"""Mail account settings and login input parsing."""

import json
import re
from dataclasses import dataclass, field
from typing import Any

from .oauth_tokens import OAuthTokens

MICROSOFT_AUTH = "microsoft"
MICROSOFT_PERSONAL_DOMAINS = frozenset({
    "outlook.com", "outlook.it", "hotmail.com", "hotmail.it", "hotmail.co.uk", "hotmail.fr",
    "hotmail.de", "hotmail.es", "live.com", "live.it", "live.co.uk", "live.fr", "msn.com",
})
MICROSOFT_PASSWORD_REJECTION = (
    "Gli account Microsoft non accettano password: usa `login microsoft <email>`."
)
ALLOWED_IMAP_PORTS = frozenset({993})
ALLOWED_SMTP_PORTS = frozenset({465, 587})
ADDRESS_PATTERN = re.compile(r"^[^@\s]+@(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,}$")
CONTROL_CHARACTERS = re.compile(r"[\x00-\x1f\x7f]")
HOST_PATTERN = re.compile(r"^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$")

GMAIL_SERVERS = ("imap.gmail.com", 993, "smtp.gmail.com", 465)
ICLOUD_SERVERS = ("imap.mail.me.com", 993, "smtp.mail.me.com", 587)
KNOWN_SERVERS = {
    "gmail.com": GMAIL_SERVERS,
    "googlemail.com": GMAIL_SERVERS,
    "icloud.com": ICLOUD_SERVERS,
    "me.com": ICLOUD_SERVERS,
    "mac.com": ICLOUD_SERVERS,
    "yahoo.com": ("imap.mail.yahoo.com", 993, "smtp.mail.yahoo.com", 465),
    "libero.it": ("imapmail.libero.it", 993, "smtp.libero.it", 465),
}


@dataclass(frozen=True)
class MailAccount:
    """Credentials and server endpoints of one mailbox."""

    address: str
    password: str = field(repr=False)
    imap_host: str
    imap_port: int
    smtp_host: str
    smtp_port: int
    oauth: OAuthTokens | None = field(default=None, repr=False)

    def to_session(self) -> dict[str, Any]:
        """Serialize to the dict stored in the connector session."""
        servers = {
            "address": self.address,
            "imap_host": self.imap_host,
            "imap_port": self.imap_port,
            "smtp_host": self.smtp_host,
            "smtp_port": self.smtp_port,
        }
        if self.oauth is None:
            return {**servers, "password": self.password}
        return {**servers, "auth": MICROSOFT_AUTH, **self.oauth.to_session()}

    @classmethod
    def from_session(cls, session: dict[str, Any]) -> "MailAccount":
        """Rebuild an account from a stored session dict."""
        is_microsoft = session.get("auth") == MICROSOFT_AUTH
        return cls(
            address=session["address"],
            password="" if is_microsoft else session["password"],
            imap_host=session["imap_host"],
            imap_port=int(session["imap_port"]),
            smtp_host=session["smtp_host"],
            smtp_port=int(session["smtp_port"]),
            oauth=OAuthTokens.from_session(session) if is_microsoft else None,
        )


def default_servers(domain: str) -> tuple[str, int, str, int]:
    """Return (imap_host, imap_port, smtp_host, smtp_port) for an address domain."""
    normalized = domain.strip().lower()
    known = KNOWN_SERVERS.get(normalized)
    return known or (f"imap.{normalized}", 993, f"smtp.{normalized}", 465)


def validated_address(value: Any) -> str:
    address = str(value or "").strip().lower()
    if not ADDRESS_PATTERN.match(address) or CONTROL_CHARACTERS.search(address):
        raise ValueError("Indirizzo email non valido.")
    if not address.isascii():
        raise ValueError("L'indirizzo email deve contenere solo caratteri ASCII.")
    return address


def _validated_password(value: Any) -> str:
    password = str(value or "").strip()
    if not password:
        raise ValueError("Password mancante.")
    if not password.isascii():
        raise ValueError("La password deve contenere solo caratteri ASCII.")
    return password


def _validated_host(value: Any, default: str) -> str:
    if value is None or str(value).strip() == "":
        return default
    host = str(value).strip()
    if not HOST_PATTERN.match(host):
        raise ValueError(f"Server non valido: {host}.")
    return host


def _validated_port(value: Any, default: int, allowed: frozenset[int]) -> int:
    if value is None or str(value).strip() == "":
        return default
    try:
        port = int(str(value).strip())
    except ValueError:
        raise ValueError(f"Porta non valida: {value}.") from None
    if port not in allowed:
        allowed_text = ", ".join(str(item) for item in sorted(allowed))
        raise ValueError(f"Porta {port} non consentita (consentite: {allowed_text}).")
    return port


def _split_text_input(raw: str) -> dict[str, Any]:
    parts = raw.split(None, 1)
    return {"email": parts[0], "password": parts[1]} if len(parts) == 2 else {"email": raw}


def _load_json_input(raw: str) -> dict[str, Any]:
    try:
        fields = json.loads(raw)
    except json.JSONDecodeError:
        raise ValueError("JSON di accesso non valido.") from None
    if not isinstance(fields, dict):
        raise ValueError("JSON di accesso non valido.")
    return fields


def parse_login_input(raw: str) -> MailAccount:
    """Parse '<email> <password...>' or a JSON object into a validated account."""
    stripped = raw.strip()
    fields = _load_json_input(stripped) if stripped.startswith("{") else _split_text_input(stripped)
    address = validated_address(fields.get("email"))
    domain = address.rpartition("@")[2]
    if domain in MICROSOFT_PERSONAL_DOMAINS:
        raise ValueError(MICROSOFT_PASSWORD_REJECTION)
    password = _validated_password(fields.get("password"))
    imap_host, imap_port, smtp_host, smtp_port = default_servers(domain)
    return MailAccount(
        address=address,
        password=password,
        imap_host=_validated_host(fields.get("imap_host"), imap_host),
        imap_port=_validated_port(fields.get("imap_port"), imap_port, ALLOWED_IMAP_PORTS),
        smtp_host=_validated_host(fields.get("smtp_host"), smtp_host),
        smtp_port=_validated_port(fields.get("smtp_port"), smtp_port, ALLOWED_SMTP_PORTS),
    )
