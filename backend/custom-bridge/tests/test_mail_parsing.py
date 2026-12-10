from email.message import EmailMessage

from connectors.mail.parsing import clean_subject, extract_reply_text, parse_mail


def build_raw(
    body="Ciao",
    subtype="plain",
    subject="Cena",
    sender="Marta Rossi <Marta@Example.org>",
    attachments=0,
    **headers,
) -> bytes:
    message = EmailMessage()
    message["From"] = sender
    message["To"] = "me@example.org"
    message["Subject"] = subject
    for name, value in headers.items():
        message[name.replace("_", "-")] = value
    message.set_content(body, subtype=subtype)
    for index in range(attachments):
        message.add_attachment(
            b"data", maintype="application", subtype="pdf", filename=f"f{index}.pdf"
        )
    return message.as_bytes()


def test_root_id_prefers_first_reference():
    raw = build_raw(
        Message_ID="<c@x>",
        In_Reply_To="<b@x>",
        References="<a@x> <b@x>",
    )
    parsed = parse_mail(raw, "fallback")
    assert parsed.message_id == "<c@x>"
    assert parsed.root_id == "<a@x>"
    assert parsed.references == ("<a@x>", "<b@x>")


def test_root_id_falls_back_to_in_reply_to_then_message_id():
    reply = parse_mail(build_raw(Message_ID="<c@x>", In_Reply_To="<b@x>"), "fb")
    assert reply.root_id == "<b@x>"
    first = parse_mail(build_raw(Message_ID="<c@x>"), "fb")
    assert first.root_id == "<c@x>"
    assert first.references == ()


def test_missing_message_id_uses_fallback():
    parsed = parse_mail(build_raw(), "uid-1-5@confluo")
    assert parsed.message_id == "uid-1-5@confluo"
    assert parsed.root_id == "uid-1-5@confluo"


def test_sender_fields_and_lowercase_address():
    parsed = parse_mail(build_raw(), "fb")
    assert parsed.from_address == "marta@example.org"
    assert parsed.from_name == "Marta Rossi"


def test_timestamp_from_date_header():
    parsed = parse_mail(build_raw(Date="Thu, 01 Jan 1970 00:00:10 +0000"), "fb")
    assert parsed.timestamp_ms == 10_000


def test_timestamp_zero_when_missing_or_invalid():
    assert parse_mail(build_raw(), "fb").timestamp_ms == 0
    assert parse_mail(build_raw(Date="garbage"), "fb").timestamp_ms == 0


def test_clean_subject_strips_nested_prefixes():
    assert clean_subject("Re: R: Fwd: Cena") == "Cena"
    assert clean_subject("AW: WG: I: Fw: fwd: re: Pranzo") == "Pranzo"


def test_clean_subject_empty():
    assert clean_subject("") == "(senza oggetto)"
    assert clean_subject("Re:  ") == "(senza oggetto)"


def test_clean_subject_keeps_inner_re():
    assert clean_subject("Report Re: x") == "Report Re: x"


def test_rfc2047_subject_and_name_decoded():
    raw = (
        b"From: =?UTF-8?Q?Jos=C3=A9_Mu=C3=B1oz?= <jose@example.org>\r\n"
        b"To: me@example.org\r\n"
        b"Subject: =?UTF-8?B?UmU6IENhZmbDqCBkb21hbmk=?=\r\n"
        b"\r\nciao\r\n"
    )
    parsed = parse_mail(raw, "fb")
    assert parsed.subject == "Caffè domani"
    assert parsed.from_name == "José Muñoz"


def test_html_only_body_becomes_text():
    html = "<html><style>p{}</style><body><p>Ciao <b>Anna</b></p><p>A &amp; B</p></body></html>"
    parsed = parse_mail(build_raw(body=html, subtype="html"), "fb")
    assert "Ciao Anna" in parsed.text
    assert "A & B" in parsed.text
    assert "<" not in parsed.text
    assert "p{}" not in parsed.text


def test_html_blockquote_dropped():
    html = "<div>Reply</div><blockquote>old quoted</blockquote>"
    parsed = parse_mail(build_raw(body=html, subtype="html"), "fb")
    assert parsed.text == "Reply"


def test_plain_preferred_over_html():
    message = EmailMessage()
    message["From"] = "a@example.org"
    message["Subject"] = "s"
    message.set_content("plain version")
    message.add_alternative("<p>html version</p>", subtype="html")
    assert parse_mail(message.as_bytes(), "fb").text == "plain version"


def test_reply_text_drops_quote_and_signature():
    english = "Sounds good\n> old line\n\nOn Mon, 1 Jan 2024, Anna <a@x> wrote:\n> quoted\nmore"
    assert extract_reply_text(english) == "Sounds good"
    italian = "Va bene\nIl giorno lun 1 gen 2024 Anna <a@x> ha scritto:\n> citato"
    assert extract_reply_text(italian) == "Va bene"
    signed = "Ciao\n\n-- \nMarta\nTel 123"
    assert extract_reply_text(signed) == "Ciao"


def test_reply_text_keeps_body_starting_with_on_or_il():
    english = "On second thought, yes.\n\nAnna wrote:\n> hi"
    assert extract_reply_text(english) == "On second thought, yes.\n\nAnna wrote:"
    italian = "Il pranzo va bene.\nOk?\nMarco ha scritto:\n> x"
    assert extract_reply_text(italian) == "Il pranzo va bene.\nOk?\nMarco ha scritto:"


def test_reply_text_cuts_wrapped_gmail_header():
    wrapped = "Thanks\n\nOn Mon, 1 Jan 2024 at 10:00, Anna Rossi <anna@example.org>\nwrote:\n> old"
    assert extract_reply_text(wrapped) == "Thanks"
    wrapped_italian = "Grazie\nIl giorno lun 1 gen 2024 Anna Rossi <anna@example.org>\nha scritto:\n\n> vecchio"
    assert extract_reply_text(wrapped_italian) == "Grazie"


def test_reply_text_keeps_bottom_posted_reply():
    english = "On Mon, Mario wrote:\n> ciao\n\nBene grazie, e tu?\n"
    assert extract_reply_text(english) == "Bene grazie, e tu?"
    italian = "Il giorno lun 1 gen 2024 Mario <m@x> ha scritto:\n> domanda?\n\nrisposta"
    assert extract_reply_text(italian) == "risposta"
    wrapped = "On Mon, 1 Jan 2024 at 10:00, Anna Rossi <anna@example.org>\nwrote:\n> old\n\nnew"
    assert extract_reply_text(wrapped) == "new"


def test_reply_text_keeps_wrapped_lookalike_without_quote():
    text = "On Monday I met Anna\nwho wrote:\nnothing else"
    assert extract_reply_text(text) == text


def test_unknown_charset_falls_back_to_utf8():
    for charset in ("bogus", "unknown-8bit"):
        raw = (
            b"From: a@example.org\r\nSubject: s\r\n"
            b"Content-Type: text/plain; charset=" + charset.encode() + b"\r\n"
            b"Content-Transfer-Encoding: 8bit\r\n\r\ncaff\xc3\xa8 ok\r\n"
        )
        assert parse_mail(raw, "fb").text == "caffè ok"


def test_reply_text_collapses_blank_lines_and_strips():
    assert extract_reply_text("\n\na\n\n\n\n\nb\n\n") == "a\n\nb"


def test_reply_text_handles_crlf():
    assert extract_reply_text("a\r\n> q\r\n\r\n-- \r\nsig") == "a"


def test_attachments_noted():
    parsed = parse_mail(build_raw(body="Vedi allegati", attachments=2), "fb")
    assert parsed.text == "Vedi allegati\n\n[2 allegati non mostrati]"


def test_attachments_only_body_empty():
    parsed = parse_mail(build_raw(body="", attachments=1), "fb")
    assert parsed.text == "[1 allegati non mostrati]"


def test_is_bulk_flag_propagated():
    assert parse_mail(build_raw(List_Id="<l.example.org>"), "fb").is_bulk
    assert not parse_mail(build_raw(), "fb").is_bulk
