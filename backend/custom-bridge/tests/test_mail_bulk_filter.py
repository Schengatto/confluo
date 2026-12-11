from email.message import EmailMessage

import pytest

from connectors.mail.bulk_filter import is_bulk


def build_message(sender="Anna <anna@example.org>", **headers) -> EmailMessage:
    message = EmailMessage()
    message["From"] = sender
    message["To"] = "me@example.org"
    message["Subject"] = "Ciao"
    for name, value in headers.items():
        message[name.replace("_", "-")] = value
    message.set_content("hello")
    return message


def test_is_bulk_list_unsubscribe():
    assert is_bulk(build_message(List_Unsubscribe="<mailto:u@example.org>"))


def test_is_bulk_list_id():
    assert is_bulk(build_message(List_Id="<list.example.org>"))


@pytest.mark.parametrize("value", ["bulk", "list", "junk", "Bulk"])
def test_is_bulk_precedence_bulk(value):
    assert is_bulk(build_message(Precedence=value))


def test_precedence_other_value_not_bulk():
    assert not is_bulk(build_message(Precedence="first-class"))


def test_is_bulk_auto_submitted():
    assert is_bulk(build_message(Auto_Submitted="auto-replied"))


def test_auto_submitted_no_not_bulk():
    assert not is_bulk(build_message(Auto_Submitted="no"))


@pytest.mark.parametrize("header", ["X_Autoreply", "X_Autorespond"])
def test_is_bulk_autoreply_headers(header):
    assert is_bulk(build_message(**{header: "yes"}))


@pytest.mark.parametrize(
    "local_part",
    [
        "no-reply",
        "noreply",
        "donotreply",
        "do-not-reply",
        "mailer-daemon",
        "postmaster",
        "notifications",
        "notification",
        "newsletter",
        "NoReply",
    ],
)
def test_is_bulk_noreply_sender(local_part):
    assert is_bulk(build_message(sender=f"Service <{local_part}@example.org>"))


def test_personal_html_mail_not_bulk():
    message = EmailMessage()
    message["From"] = "Marta Rossi <marta@example.org>"
    message["To"] = "me@example.org"
    message["Subject"] = "Cena"
    message.set_content("<p>Ciao, cena sabato?</p>", subtype="html")
    assert not is_bulk(message)


def test_missing_from_not_bulk():
    message = EmailMessage()
    message["Subject"] = "x"
    message.set_content("x")
    assert not is_bulk(message)


@pytest.mark.parametrize("return_path", ["<>", " < > "])
def test_is_bulk_null_return_path(return_path):
    assert is_bulk(build_message(Return_Path=return_path))


def test_return_path_with_address_not_bulk():
    assert not is_bulk(build_message(Return_Path="<anna@example.org>"))
