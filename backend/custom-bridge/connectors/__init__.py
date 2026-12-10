"""Portal connectors for custom-bridge."""

from connectors.base import (
    BaseConnector,
    ConnectorStatus,
    ExternalMessage,
    ExternalSender,
    ExternalThread,
)
from connectors.airbnb import AirbnbConnector
from connectors.ebay import EbayConnector
from connectors.mail.connector import EmailConnector
from connectors.subito import SubitoConnector
from connectors.vinted import VintedConnector

__all__ = [
    "AirbnbConnector",
    "BaseConnector",
    "ConnectorStatus",
    "EbayConnector",
    "EmailConnector",
    "ExternalMessage",
    "ExternalSender",
    "ExternalThread",
    "SubitoConnector",
    "VintedConnector",
]
