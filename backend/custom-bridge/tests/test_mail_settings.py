import json

import pytest

from connectors.mail.settings import MailAccount, default_servers, parse_login_input


def test_parse_login_input_text_keeps_spaces_in_password():
    account = parse_login_input("a@gmail.com abcd efgh")
    assert account.address == "a@gmail.com"
    assert account.password == "abcd efgh"
    assert account.imap_host == "imap.gmail.com"
    assert account.imap_port == 993
    assert account.smtp_host == "smtp.gmail.com"
    assert account.smtp_port == 465


def test_parse_login_input_text_strips_surrounding_whitespace():
    account = parse_login_input("  Me@Gmail.com    secret  \n")
    assert account.address == "me@gmail.com"
    assert account.password == "secret"


def test_parse_login_input_json_defaults():
    raw = json.dumps({"email": "x@icloud.com", "password": "pw"})
    account = parse_login_input(raw)
    assert (account.imap_host, account.imap_port) == ("imap.mail.me.com", 993)
    assert (account.smtp_host, account.smtp_port) == ("smtp.mail.me.com", 587)


def test_parse_login_input_json_custom_servers():
    raw = json.dumps(
        {
            "email": "x@example.org",
            "password": "pw",
            "imap_host": "mail.example.net",
            "imap_port": "993",
            "smtp_host": "smtp.example.net",
            "smtp_port": 587,
        }
    )
    account = parse_login_input(raw)
    assert account.imap_host == "mail.example.net"
    assert account.imap_port == 993
    assert account.smtp_host == "smtp.example.net"
    assert account.smtp_port == 587


@pytest.mark.parametrize("port", [25, 143, 2525, "abc", 0])
def test_parse_login_input_rejects_disallowed_smtp_port(port):
    raw = json.dumps({"email": "x@example.org", "password": "pw", "smtp_port": port})
    with pytest.raises(ValueError):
        parse_login_input(raw)


def test_parse_login_input_rejects_port_25():
    raw = json.dumps({"email": "x@example.org", "password": "pw", "smtp_port": 25})
    with pytest.raises(ValueError):
        parse_login_input(raw)


def test_parse_login_input_rejects_disallowed_imap_port():
    raw = json.dumps({"email": "x@example.org", "password": "pw", "imap_port": 143})
    with pytest.raises(ValueError):
        parse_login_input(raw)


@pytest.mark.parametrize(
    "raw",
    [
        "not-an-address pw",
        "@gmail.com pw",
        "a@ pw",
        json.dumps({"email": "nodomain", "password": "pw"}),
        json.dumps({"email": "a@", "password": "pw"}),
        json.dumps({"password": "pw"}),
    ],
)
def test_parse_login_input_rejects_invalid_address(raw):
    with pytest.raises(ValueError):
        parse_login_input(raw)


@pytest.mark.parametrize(
    "raw",
    [
        "a@ex_ample.org:99 pw",
        "a@example.org:99 pw",
        "a@exa mple.org pw",
        "a@-example.org pw",
        "a@example..org pw",
        "a@example.o1 pw",
        json.dumps({"email": "a@ex_ample.org", "password": "pw"}),
    ],
)
def test_parse_login_input_rejects_non_hostname_domain(raw):
    with pytest.raises(ValueError):
        parse_login_input(raw)


@pytest.mark.parametrize(
    "raw",
    ["a@gmail.com", "a@gmail.com   ", "", json.dumps({"email": "a@gmail.com"})],
)
def test_parse_login_input_rejects_missing_password(raw):
    with pytest.raises(ValueError):
        parse_login_input(raw)


def test_parse_login_input_rejects_malformed_json():
    with pytest.raises(ValueError):
        parse_login_input("{not json")


@pytest.mark.parametrize(
    "domain,expected",
    [
        ("gmail.com", ("imap.gmail.com", 993, "smtp.gmail.com", 465)),
        ("googlemail.com", ("imap.gmail.com", 993, "smtp.gmail.com", 465)),
        ("icloud.com", ("imap.mail.me.com", 993, "smtp.mail.me.com", 587)),
        ("me.com", ("imap.mail.me.com", 993, "smtp.mail.me.com", 587)),
        ("mac.com", ("imap.mail.me.com", 993, "smtp.mail.me.com", 587)),
        ("yahoo.com", ("imap.mail.yahoo.com", 993, "smtp.mail.yahoo.com", 465)),
        ("libero.it", ("imapmail.libero.it", 993, "smtp.libero.it", 465)),
        ("example.org", ("imap.example.org", 993, "smtp.example.org", 465)),
    ],
)
def test_default_servers(domain, expected):
    assert default_servers(domain) == expected


def test_session_roundtrip():
    account = parse_login_input("a@gmail.com abcd efgh")
    restored = MailAccount.from_session(account.to_session())
    assert restored == account
    assert json.loads(json.dumps(account.to_session())) == account.to_session()


def test_account_repr_hides_password():
    account = parse_login_input("a@gmail.com supersecret")
    assert "supersecret" not in repr(account)


def test_parse_login_input_rejects_non_ascii_password():
    with pytest.raises(ValueError, match="password deve contenere solo caratteri ASCII"):
        parse_login_input("a@gmail.com pàssword")


def test_parse_login_input_rejects_non_ascii_local_part():
    with pytest.raises(ValueError, match="indirizzo email deve contenere solo caratteri ASCII"):
        parse_login_input("josé@gmail.com secret")
