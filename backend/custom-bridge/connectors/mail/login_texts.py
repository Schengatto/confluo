MICROSOFT_HELP_LINE = "- `login microsoft <email>` (Outlook, Hotmail, Live, Microsoft 365)\n"
MICROSOFT_UNAVAILABLE_LINE = (
    "- Accesso Microsoft non disponibile: il server non ha un client id Microsoft "
    "(EMAIL_MS_CLIENT_ID)\n"
)


def login_help_text(microsoft_configured: bool) -> str:
    microsoft_line = MICROSOFT_HELP_LINE if microsoft_configured else MICROSOFT_UNAVAILABLE_LINE
    return (
        "Invia le credenziali della casella email (con password: usa una password per app, "
        "non quella dell'account):\n"
        "- `login <email> <password per app>`\n"
        f"{microsoft_line}"
        "- `login {\"email\": \"...\", \"password\": \"...\", \"imap_host\": \"...\", "
        "\"imap_port\": 993, \"smtp_host\": \"...\", \"smtp_port\": 465}` "
        "(host e porte sono opzionali; SMTP: 465 o 587)"
    )


def unauthenticated_detail(microsoft_configured: bool) -> str:
    microsoft_hint = " o `login microsoft <email>`" if microsoft_configured else ""
    return (
        f"Non autenticato: invia `login <email> <password per app>`{microsoft_hint} "
        "per collegare l'email."
    )
