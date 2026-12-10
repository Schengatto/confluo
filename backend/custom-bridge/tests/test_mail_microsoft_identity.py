from __future__ import annotations

import asyncio
from urllib.parse import parse_qs

import httpx
import pytest

from connectors.base import ConnectorError, SessionExpiredError
from connectors.mail.device_login import device_code_message, wait_for_device_tokens
from connectors.mail.microsoft_identity import (
    DeviceAuthorization,
    MicrosoftIdentityClient,
    MicrosoftIdentitySettings,
    load_microsoft_identity_settings,
)
from connectors.mail.oauth_tokens import OAuthTokens

SCOPE = (
    "offline_access https://outlook.office.com/IMAP.AccessAsUser.All "
    "https://outlook.office.com/SMTP.Send"
)
ACCESS = "access-secret-value"
REFRESH = "refresh-secret-value"
DEVICE_CODE = "device-secret-value"
NOW = 1_000_000.0

AUTHORIZATION = DeviceAuthorization(
    device_code=DEVICE_CODE,
    user_code="ABCD-1234",
    verification_uri="https://microsoft.com/devicelogin",
    expires_in=900,
    interval=5,
)


def token_success(refresh_token: str | None = REFRESH, expires_in: int = 3600) -> tuple:
    body = {"access_token": ACCESS, "expires_in": expires_in}
    if refresh_token is not None:
        body["refresh_token"] = refresh_token
    return 200, body


def pending(error: str = "authorization_pending") -> tuple:
    return 400, {"error": error}


def build_response(status: int, body) -> httpx.Response:
    if isinstance(body, str):
        return httpx.Response(status, content=body.encode())
    return httpx.Response(status, json=body)


class FakeTokenEndpoint:
    def __init__(self, token_responses=(), device_response=None):
        self.token_responses = list(token_responses)
        self.device_response = device_response
        self.requests: list[tuple[str, dict[str, str]]] = []

    def handler(self, request: httpx.Request) -> httpx.Response:
        form = {key: values[0] for key, values in parse_qs(request.content.decode()).items()}
        self.requests.append((request.url.path, form))
        if request.url.path.endswith("/devicecode"):
            if isinstance(self.device_response, Exception):
                raise self.device_response
            return build_response(*self.device_response)
        item = self.token_responses.pop(0)
        if isinstance(item, Exception):
            raise item
        return build_response(*item)


def make_client(endpoint: FakeTokenEndpoint, tenant: str = "common") -> MicrosoftIdentityClient:
    return MicrosoftIdentityClient(
        MicrosoftIdentitySettings(client_id="client-1", tenant=tenant),
        transport=httpx.MockTransport(endpoint.handler),
        clock=lambda: NOW,
    )


def run_login(endpoint: FakeTokenEndpoint, clock=None) -> tuple[OAuthTokens, list[float]]:
    sleeps: list[float] = []

    async def fake_sleep(seconds: float) -> None:
        sleeps.append(seconds)

    kwargs = {"clock": clock} if clock else {}
    tokens = asyncio.run(
        wait_for_device_tokens(make_client(endpoint), AUTHORIZATION, sleep=fake_sleep, **kwargs)
    )
    return tokens, sleeps


def login_error(endpoint: FakeTokenEndpoint, clock=None) -> ConnectorError:
    with pytest.raises(ConnectorError) as raised:
        run_login(endpoint, clock)
    return raised.value


def make_tokens(expires_at: float = NOW + 3600) -> OAuthTokens:
    return OAuthTokens(ACCESS, REFRESH, expires_at)


def test_settings_disabled_without_client_id():
    assert load_microsoft_identity_settings({}) is None
    assert load_microsoft_identity_settings({"EMAIL_MS_CLIENT_ID": "  "}) is None


def test_settings_default_tenant_common():
    settings = load_microsoft_identity_settings({"EMAIL_MS_CLIENT_ID": " abc "})
    assert settings == MicrosoftIdentitySettings(client_id="abc", tenant="common")


def test_settings_reject_invalid_tenant(caplog):
    environ = {"EMAIL_MS_CLIENT_ID": "abc", "EMAIL_MS_TENANT": "evil/../x"}
    assert load_microsoft_identity_settings(environ) is None
    assert "EMAIL_MS_TENANT" in caplog.text


def test_start_device_authorization_posts_client_id_and_scope():
    endpoint = FakeTokenEndpoint(
        device_response=(
            200,
            {
                "device_code": DEVICE_CODE,
                "user_code": "ABCD-1234",
                "verification_uri": "https://microsoft.com/devicelogin",
                "expires_in": 900,
            },
        )
    )
    result = asyncio.run(make_client(endpoint).start_device_authorization())
    path, form = endpoint.requests[0]
    assert path == "/common/oauth2/v2.0/devicecode"
    assert form == {"client_id": "client-1", "scope": SCOPE}
    assert result.user_code == "ABCD-1234"
    assert result.verification_uri == "https://microsoft.com/devicelogin"
    assert result.expires_in == 900
    assert result.interval == 5
    assert "device_code" not in repr(result)


def test_start_device_authorization_error_names_code_not_body():
    endpoint = FakeTokenEndpoint(
        device_response=(400, {"error": "invalid_client", "error_description": "secret-detail"})
    )
    with pytest.raises(ConnectorError) as raised:
        asyncio.run(make_client(endpoint).start_device_authorization())
    assert str(raised.value) == "Impossibile avviare l'accesso Microsoft (invalid_client)."


def test_device_login_waits_pending_then_succeeds():
    endpoint = FakeTokenEndpoint([pending(), pending(), token_success()])
    tokens, sleeps = run_login(endpoint)
    assert tokens.access_token == ACCESS
    assert sleeps == [5, 5, 5]
    path, form = endpoint.requests[-1]
    assert path == "/common/oauth2/v2.0/token"
    assert form["grant_type"] == "urn:ietf:params:oauth:grant-type:device_code"
    assert form["device_code"] == DEVICE_CODE
    assert form["client_id"] == "client-1"


def test_device_login_slow_down_increases_interval():
    endpoint = FakeTokenEndpoint([pending("slow_down"), token_success()])
    _, sleeps = run_login(endpoint)
    assert sleeps == [5, 10]


def test_device_login_keeps_polling_when_endpoint_unreachable():
    endpoint = FakeTokenEndpoint([(503, {}), httpx.ConnectError("down"), token_success()])
    tokens, sleeps = run_login(endpoint)
    assert tokens.refresh_token == REFRESH
    assert sleeps == [5, 5, 5]


def test_device_login_declined():
    error = login_error(FakeTokenEndpoint([pending("authorization_declined")]))
    assert str(error) == "Accesso Microsoft rifiutato: l'autorizzazione è stata negata."


def test_device_login_expired_token():
    expired = "Codice Microsoft scaduto: ripeti `login microsoft <email>`."
    assert str(login_error(FakeTokenEndpoint([pending("expired_token")]))) == expired
    assert str(login_error(FakeTokenEndpoint([pending("bad_verification_code")]))) == expired


def test_device_login_deadline_passed():
    times = iter([0.0, 901.0])
    error = login_error(FakeTokenEndpoint([]), clock=lambda: next(times))
    assert str(error) == "Codice Microsoft scaduto: ripeti `login microsoft <email>`."


def test_device_login_other_error():
    error = login_error(FakeTokenEndpoint([pending("invalid_client")]))
    assert str(error) == "Accesso Microsoft non riuscito (invalid_client)."


def test_refresh_rotates_refresh_token():
    endpoint = FakeTokenEndpoint([token_success("new-refresh", expires_in=1800)])
    refreshed = asyncio.run(make_client(endpoint).refresh(make_tokens()))
    _, form = endpoint.requests[0]
    assert form["grant_type"] == "refresh_token"
    assert form["refresh_token"] == REFRESH
    assert form["scope"] == SCOPE
    assert refreshed.refresh_token == "new-refresh"
    assert refreshed.expires_at == NOW + 1800


def test_refresh_keeps_previous_refresh_token_when_absent():
    endpoint = FakeTokenEndpoint([token_success(refresh_token=None)])
    refreshed = asyncio.run(make_client(endpoint).refresh(make_tokens()))
    assert refreshed.refresh_token == REFRESH


def test_refresh_invalid_grant_is_session_expired():
    endpoint = FakeTokenEndpoint([pending("invalid_grant")])
    with pytest.raises(SessionExpiredError) as raised:
        asyncio.run(make_client(endpoint).refresh(make_tokens()))
    assert str(raised.value) == (
        "Sessione Microsoft scaduta o revocata: ripeti `login microsoft <email>`."
    )


def test_refresh_server_error_is_transient():
    endpoint = FakeTokenEndpoint([(500, {}), httpx.ConnectError("down")])
    for _ in range(2):
        with pytest.raises(ConnectorError) as raised:
            asyncio.run(make_client(endpoint).refresh(make_tokens()))
        assert not isinstance(raised.value, SessionExpiredError)
        assert str(raised.value) == "Rinnovo token Microsoft non riuscito: riprovo più tardi."


def test_refresh_other_client_error_is_rejected():
    endpoint = FakeTokenEndpoint([pending("invalid_scope")])
    with pytest.raises(ConnectorError) as raised:
        asyncio.run(make_client(endpoint).refresh(make_tokens()))
    assert str(raised.value) == "Rinnovo token Microsoft rifiutato (invalid_scope)."


def test_tokens_never_in_repr_or_errors():
    endpoint = FakeTokenEndpoint(
        [pending("invalid_grant"), (500, {"access_token": ACCESS}), pending("invalid_scope")]
    )
    messages = [repr(make_tokens())]
    for _ in range(3):
        with pytest.raises(ConnectorError) as raised:
            asyncio.run(make_client(endpoint).refresh(make_tokens()))
        messages.append(str(raised.value))
    messages.append(str(login_error(FakeTokenEndpoint([pending("authorization_declined")]))))
    for message in messages:
        assert ACCESS not in message
        assert REFRESH not in message
        assert DEVICE_CODE not in message


def test_device_code_message_format():
    assert device_code_message(AUTHORIZATION) == (
        "Accesso Microsoft: apri https://microsoft.com/devicelogin e inserisci il codice "
        "`ABCD-1234`. Il codice scade tra 15 minuti."
    )


def test_device_code_message_minimum_one_minute():
    short = DeviceAuthorization("d", "CODE", "https://x", 30, 5)
    assert "scade tra 1 minuti" in device_code_message(short)


def test_tokens_expires_soon_margin():
    tokens = make_tokens(expires_at=NOW + 300)
    assert tokens.expires_soon(NOW) is True
    assert tokens.expires_soon(NOW - 1) is False


def test_tokens_session_roundtrip():
    tokens = make_tokens()
    assert OAuthTokens.from_session(tokens.to_session()) == tokens


def test_tokens_from_session_rejects_bad_data():
    with pytest.raises(KeyError):
        OAuthTokens.from_session({"access_token": ACCESS})
    with pytest.raises(TypeError):
        OAuthTokens.from_session(
            {"access_token": 1, "refresh_token": REFRESH, "access_token_expires_at": 1.0}
        )
    with pytest.raises(ValueError):
        OAuthTokens.from_session(
            {"access_token": ACCESS, "refresh_token": REFRESH, "access_token_expires_at": "x"}
        )


def test_tokens_from_response_requires_refresh_token():
    with pytest.raises(ConnectorError) as raised:
        OAuthTokens.from_token_response({"access_token": ACCESS, "expires_in": 60}, NOW)
    assert str(raised.value) == (
        "Microsoft non ha restituito un refresh token: verifica lo scope offline_access."
    )


def test_tokens_from_response_requires_access_token():
    with pytest.raises(ConnectorError):
        OAuthTokens.from_token_response({"refresh_token": REFRESH}, NOW)


MALFORMED_BODIES = [
    (200, "<html>bad gateway</html>"),
    (200, []),
    (200, {"access_token": ACCESS, "refresh_token": REFRESH, "expires_in": None}),
    (200, {"access_token": ACCESS, "refresh_token": REFRESH, "expires_in": "soon"}),
]


@pytest.mark.parametrize("response", MALFORMED_BODIES)
def test_poll_malformed_success_body_raises_connector_error(response):
    endpoint = FakeTokenEndpoint([response])
    with pytest.raises(ConnectorError) as raised:
        asyncio.run(make_client(endpoint).poll_device_token(AUTHORIZATION))
    assert not isinstance(raised.value, SessionExpiredError)


@pytest.mark.parametrize("response", MALFORMED_BODIES)
def test_refresh_malformed_success_body_raises_connector_error(response):
    endpoint = FakeTokenEndpoint([response])
    with pytest.raises(ConnectorError) as raised:
        asyncio.run(make_client(endpoint).refresh(make_tokens()))
    assert not isinstance(raised.value, SessionExpiredError)


@pytest.mark.parametrize("body", ["<html>bad gateway</html>", []])
def test_refresh_non_object_body_is_transient(body):
    endpoint = FakeTokenEndpoint([(200, body)])
    with pytest.raises(ConnectorError) as raised:
        asyncio.run(make_client(endpoint).refresh(make_tokens()))
    assert str(raised.value) == "Rinnovo token Microsoft non riuscito: riprovo più tardi."


@pytest.mark.parametrize("body", ["<html>bad gateway</html>", []])
def test_start_device_authorization_non_object_body(body):
    endpoint = FakeTokenEndpoint(device_response=(200, body))
    with pytest.raises(ConnectorError) as raised:
        asyncio.run(make_client(endpoint).start_device_authorization())
    assert not isinstance(raised.value, SessionExpiredError)
    assert str(raised.value) == "Impossibile avviare l'accesso Microsoft (risposta non valida)."


def test_start_device_authorization_network_failure():
    endpoint = FakeTokenEndpoint(device_response=httpx.ConnectError("secret-detail"))
    with pytest.raises(ConnectorError) as raised:
        asyncio.run(make_client(endpoint).start_device_authorization())
    assert str(raised.value) == "Impossibile avviare l'accesso Microsoft (ConnectError)."


def test_poll_non_json_error_status_uses_http_code():
    endpoint = FakeTokenEndpoint([(400, "<html>nope</html>"), (502, "<html>bad</html>")])
    client = make_client(endpoint)
    assert asyncio.run(client.poll_device_token(AUTHORIZATION)).error == "http_400"
    assert asyncio.run(client.poll_device_token(AUTHORIZATION)).error == "unreachable"


@pytest.mark.parametrize(
    "error", ["Bad<Code>", "x" * 41, "", 42, ["invalid_grant"], "invalid-grant"]
)
def test_error_code_outside_allowed_shape_is_unknown(error):
    endpoint = FakeTokenEndpoint([(400, {"error": error})])
    poll = asyncio.run(make_client(endpoint).poll_device_token(AUTHORIZATION))
    assert poll.error == "unknown_error"


def test_device_login_unreachable_stops_at_deadline():
    times = iter([0.0, 1.0, 901.0])
    endpoint = FakeTokenEndpoint([httpx.ConnectError("down")])
    error = login_error(endpoint, clock=lambda: next(times))
    assert str(error) == "Codice Microsoft scaduto: ripeti `login microsoft <email>`."
    assert len(endpoint.requests) == 1
