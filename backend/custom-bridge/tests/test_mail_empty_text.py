from __future__ import annotations

from connectors.mail.parsing import parse_mail
from test_mail_connector import MailboxState, make_connector, raw_mail, run_logged_in
from test_mail_parsing import build_raw

QUOTE_ONLY_BODY = "Il giorno lun 3 mar 2025 Marta ha scritto:\n> Ci vediamo?\n"


def test_quote_only_reply_falls_back_to_the_unstripped_body():
    parsed = parse_mail(build_raw(body=QUOTE_ONLY_BODY), "fb")

    assert parsed.text == "Il giorno lun 3 mar 2025 Marta ha scritto:\n> Ci vediamo?"


def test_signature_only_body_falls_back_to_the_unstripped_body():
    parsed = parse_mail(build_raw(body="--\r\nMario Rossi\r\n"), "fb")

    assert parsed.text == "--\nMario Rossi"


def test_empty_body_without_attachments_has_no_text():
    assert parse_mail(build_raw(body=""), "fb").text == ""


def test_mail_without_any_text_is_not_bridged():
    state = MailboxState({
        1: build_raw(body="", Message_ID="<empty@x>"),
        2: raw_mail(message_id="<m2@x>"),
    })
    connector = make_connector(state)

    threads, messages = run_logged_in(connector, connector.fetch_updates)

    assert [message.id for message in messages] == ["<m2@x>"]
    assert [thread.id for thread in threads] == ["<m2@x>"]
