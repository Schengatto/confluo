"""SQLite persistence for custom-bridge room mappings, message deduplication, and sessions."""

from __future__ import annotations

import json
import sqlite3
from pathlib import Path
from typing import Any


class BridgeStore:
    """Thread-safe SQLite state store for bridged rooms, management rooms, and sessions."""

    def __init__(self, db_path: str | Path) -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._conn = sqlite3.connect(self.db_path, check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        self._init_schema()

    def _init_schema(self) -> None:
        with self._conn:
            self._conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS bridged_rooms (
                    connector TEXT NOT NULL,
                    external_thread_id TEXT NOT NULL,
                    matrix_room_id TEXT NOT NULL UNIQUE,
                    title TEXT NOT NULL DEFAULT '',
                    topic TEXT NOT NULL DEFAULT '',
                    PRIMARY KEY (connector, external_thread_id)
                );

                CREATE TABLE IF NOT EXISTS management_rooms (
                    connector TEXT NOT NULL,
                    owner_mxid TEXT NOT NULL,
                    matrix_room_id TEXT NOT NULL UNIQUE,
                    PRIMARY KEY (connector, owner_mxid)
                );

                CREATE TABLE IF NOT EXISTS seen_messages (
                    connector TEXT NOT NULL,
                    external_message_id TEXT NOT NULL,
                    created_at INTEGER NOT NULL DEFAULT (strftime('%s', 'now')),
                    PRIMARY KEY (connector, external_message_id)
                );

                CREATE TABLE IF NOT EXISTS processed_transactions (
                    txn_id TEXT PRIMARY KEY,
                    created_at INTEGER NOT NULL DEFAULT (strftime('%s', 'now'))
                );

                CREATE TABLE IF NOT EXISTS connector_sessions (
                    connector TEXT PRIMARY KEY,
                    session_json TEXT NOT NULL
                );
                """
            )

    def get_matrix_room(self, connector: str, external_thread_id: str) -> str | None:
        row = self._conn.execute(
            "SELECT matrix_room_id FROM bridged_rooms WHERE connector = ? AND external_thread_id = ?",
            (connector, external_thread_id),
        ).fetchone()
        return str(row["matrix_room_id"]) if row else None

    def get_external_thread(self, matrix_room_id: str) -> tuple[str, str] | None:
        row = self._conn.execute(
            "SELECT connector, external_thread_id FROM bridged_rooms WHERE matrix_room_id = ?",
            (matrix_room_id,),
        ).fetchone()
        if not row:
            return None
        return str(row["connector"]), str(row["external_thread_id"])

    def save_bridged_room(
        self,
        connector: str,
        external_thread_id: str,
        matrix_room_id: str,
        title: str = "",
        topic: str = "",
    ) -> None:
        with self._conn:
            self._conn.execute(
                """
                INSERT INTO bridged_rooms (connector, external_thread_id, matrix_room_id, title, topic)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(connector, external_thread_id) DO UPDATE SET
                    matrix_room_id = excluded.matrix_room_id,
                    title = excluded.title,
                    topic = excluded.topic
                """,
                (connector, external_thread_id, matrix_room_id, title, topic),
            )

    def forget_bridged_room(self, matrix_room_id: str) -> tuple[str, str] | None:
        """Drop the mapping of a room the owner left; returns (connector, thread) if it existed."""
        found = self.get_external_thread(matrix_room_id)
        if found:
            with self._conn:
                self._conn.execute(
                    "DELETE FROM bridged_rooms WHERE matrix_room_id = ?", (matrix_room_id,)
                )
        return found

    def get_management_room(self, connector: str, owner_mxid: str) -> str | None:
        row = self._conn.execute(
            "SELECT matrix_room_id FROM management_rooms WHERE connector = ? AND owner_mxid = ?",
            (connector, owner_mxid),
        ).fetchone()
        return str(row["matrix_room_id"]) if row else None

    def get_management_connector(self, matrix_room_id: str) -> str | None:
        row = self._conn.execute(
            "SELECT connector FROM management_rooms WHERE matrix_room_id = ?",
            (matrix_room_id,),
        ).fetchone()
        return str(row["connector"]) if row else None

    def save_management_room(self, connector: str, owner_mxid: str, matrix_room_id: str) -> None:
        with self._conn:
            self._conn.execute(
                """
                INSERT INTO management_rooms (connector, owner_mxid, matrix_room_id)
                VALUES (?, ?, ?)
                ON CONFLICT(connector, owner_mxid) DO UPDATE SET
                    matrix_room_id = excluded.matrix_room_id
                """,
                (connector, owner_mxid, matrix_room_id),
            )

    def get_management_rooms(self, connector: str) -> list[str]:
        rows = self._conn.execute(
            "SELECT matrix_room_id FROM management_rooms WHERE connector = ?",
            (connector,),
        ).fetchall()
        return [str(row["matrix_room_id"]) for row in rows]

    def is_transaction_processed(self, txn_id: str) -> bool:
        row = self._conn.execute(
            "SELECT 1 FROM processed_transactions WHERE txn_id = ?",
            (txn_id,),
        ).fetchone()
        return row is not None

    def mark_transaction_processed(self, txn_id: str, keep_seconds: int = 7 * 86400) -> None:
        """Registra una transazione Synapse gestita ed elimina quelle più vecchie di `keep_seconds`."""
        with self._conn:
            self._conn.execute(
                "INSERT OR IGNORE INTO processed_transactions (txn_id) VALUES (?)",
                (txn_id,),
            )
            self._conn.execute(
                "DELETE FROM processed_transactions WHERE created_at < strftime('%s', 'now') - ?",
                (keep_seconds,),
            )

    def is_message_seen(self, connector: str, external_message_id: str) -> bool:
        row = self._conn.execute(
            "SELECT 1 FROM seen_messages WHERE connector = ? AND external_message_id = ?",
            (connector, external_message_id),
        ).fetchone()
        return row is not None

    def mark_message_seen(self, connector: str, external_message_id: str) -> None:
        with self._conn:
            self._conn.execute(
                "INSERT OR IGNORE INTO seen_messages (connector, external_message_id) VALUES (?, ?)",
                (connector, external_message_id),
            )

    def get_session(self, connector: str) -> dict[str, Any]:
        row = self._conn.execute(
            "SELECT session_json FROM connector_sessions WHERE connector = ?",
            (connector,),
        ).fetchone()
        if not row:
            return {}
        try:
            data = json.loads(str(row["session_json"]))
            return data if isinstance(data, dict) else {}
        except json.JSONDecodeError:
            return {}

    def save_session(self, connector: str, session: dict[str, Any]) -> None:
        with self._conn:
            self._conn.execute(
                """
                INSERT INTO connector_sessions (connector, session_json)
                VALUES (?, ?)
                ON CONFLICT(connector) DO UPDATE SET
                    session_json = excluded.session_json
                """,
                (connector, json.dumps(session)),
            )

    def clear_session(self, connector: str) -> None:
        with self._conn:
            self._conn.execute(
                "DELETE FROM connector_sessions WHERE connector = ?",
                (connector,),
            )

    def close(self) -> None:
        self._conn.close()
