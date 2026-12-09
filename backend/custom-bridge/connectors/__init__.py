"""Portal connectors for custom-bridge."""

from connectors.base import (
    BaseConnector,
    ConnectorStatus,
    ExternalMessage,
    ExternalSender,
    ExternalThread,
)
from connectors.ebay import EbayConnector
from connectors.subito import SubitoConnector
from connectors.vinted import VintedConnector

__all__ = [
    "BaseConnector",
    "ConnectorStatus",
    "EbayConnector",
    "ExternalMessage",
    "ExternalSender",
    "ExternalThread",
    "SubitoConnector",
    "VintedConnector",
]
