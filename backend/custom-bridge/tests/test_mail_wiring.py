from __future__ import annotations

from pathlib import Path

import yaml

from appservice import build_connectors
from connectors import EmailConnector

BRIDGE_DIRECTORY = Path(__file__).resolve().parent.parent


def test_build_connectors_includes_email_connector():
    connectors = build_connectors()

    assert any(isinstance(connector, EmailConnector) for connector in connectors)


def test_build_connectors_names_are_unique():
    names = [connector.name for connector in build_connectors()]

    assert len(names) == len(set(names))


def test_registration_example_reserves_email_namespaces():
    registration = yaml.safe_load(
        (BRIDGE_DIRECTORY / "registration.yaml.example").read_text(encoding="utf-8")
    )
    exclusive_regexes = {
        entry["regex"] for entry in registration["namespaces"]["users"] if entry["exclusive"]
    }

    expected_networks = ("subito", "vinted", "ebay", "wallapop", "airbnb", "email")
    for network in expected_networks:
        assert f"@{network}bot:.*" in exclusive_regexes
        assert f"@{network}_.*:.*" in exclusive_regexes
    assert len(registration["namespaces"]["users"]) == 2 * len(expected_networks)
