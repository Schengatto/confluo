"""SMTP delivery of plain-text replies (implicit TLS on 465, mandatory STARTTLS on 587)."""

import smtplib
import ssl
from email.message import EmailMessage
from email.utils import formatdate, make_msgid

from ..base import ConnectorError, SessionExpiredError
from .settings import ALLOWED_SMTP_PORTS, MailAccount
from .thread_ids import outgoing_message_id
from .xoauth2 import Xoauth2Responder

CONNECTION_TIMEOUT_SECONDS = 20
IMPLICIT_TLS_PORT = 465
CREDENTIAL_REJECTION_CODES = frozenset({530, 534, 535})
UNSUPPORTED_ADDRESS_MESSAGE = "Indirizzo non supportato per l'accesso Microsoft."


class SmtpSender:
    """Opens one authenticated connection per operation; every method is blocking."""

    def __init__(self, account: MailAccount) -> None:
        if account.smtp_port not in ALLOWED_SMTP_PORTS:
            raise ValueError(f"Porta SMTP {account.smtp_port} non consentita.")
        self._account = account

    def verify_login(self) -> None:
        """Connect and authenticate, sending nothing."""
        with self._open_session():
            return None

    def send(
        self,
        to_address: str,
        subject: str,
        text: str,
        in_reply_to: str,
        references: tuple[str, ...],
        thread_id: str = "",
    ) -> str:
        """Send a threaded reply and return its generated Message-ID."""
        message = self._build_message(to_address, subject, text, in_reply_to, references, thread_id)
        with self._open_session() as session:
            try:
                session.send_message(message)
            except (smtplib.SMTPException, OSError) as exc:
                raise ConnectorError(f"Invio email fallito: {exc}") from exc
        return message["Message-ID"]

    def _build_message(
        self,
        to_address: str,
        subject: str,
        text: str,
        in_reply_to: str,
        references: tuple[str, ...],
        thread_id: str,
    ) -> EmailMessage:
        domain = self._account.address.rpartition("@")[2]
        message = EmailMessage()
        message["From"] = self._account.address
        message["To"] = to_address
        message["Subject"] = subject
        message["Date"] = formatdate(localtime=False)
        message["Message-ID"] = (
            outgoing_message_id(thread_id, domain) if thread_id else make_msgid(domain=domain)
        )
        if in_reply_to:
            message["In-Reply-To"] = in_reply_to
        if references:
            message["References"] = " ".join(references)
        message.set_content(text)
        return message

    def _open_session(self) -> "_AuthenticatedSmtp":
        return _AuthenticatedSmtp(self._account)


class _AuthenticatedSmtp:
    def __init__(self, account: MailAccount) -> None:
        self._account = account
        self._client: smtplib.SMTP | None = None

    def _authenticate(self, client: smtplib.SMTP) -> None:
        account = self._account
        if account.oauth is None:
            client.login(account.address, account.password)
            return
        responder = Xoauth2Responder(account.address, account.oauth.access_token)
        client.ehlo_or_helo_if_needed()
        client.auth("XOAUTH2", responder, initial_response_ok=True)

    def __enter__(self) -> smtplib.SMTP:
        context = ssl.create_default_context()
        account = self._account
        try:
            if account.smtp_port == IMPLICIT_TLS_PORT:
                client = smtplib.SMTP_SSL(
                    account.smtp_host, account.smtp_port,
                    context=context, timeout=CONNECTION_TIMEOUT_SECONDS,
                )
                self._client = client
            else:
                client = smtplib.SMTP(
                    account.smtp_host, account.smtp_port, timeout=CONNECTION_TIMEOUT_SECONDS
                )
                self._client = client
                client.starttls(context=context)
            self._authenticate(client)
        except smtplib.SMTPAuthenticationError as exc:
            self._quit()
            if exc.smtp_code in CREDENTIAL_REJECTION_CODES:
                raise SessionExpiredError(f"Accesso SMTP rifiutato: {exc}") from exc
            raise ConnectorError(f"Autenticazione SMTP temporaneamente non riuscita: {exc}") from exc
        except UnicodeEncodeError as exc:
            self._quit()
            raise ConnectorError(UNSUPPORTED_ADDRESS_MESSAGE) from exc
        except (smtplib.SMTPException, OSError) as exc:
            self._quit()
            raise ConnectorError(f"Connessione SMTP fallita: {exc}") from exc
        return client

    def __exit__(self, *exc_info: object) -> None:
        self._quit()

    def _quit(self) -> None:
        client, self._client = self._client, None
        if client is None:
            return
        try:
            client.quit()
        except (smtplib.SMTPException, OSError):
            pass
