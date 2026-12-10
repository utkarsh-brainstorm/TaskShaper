#!/usr/bin/env python3
"""
TaskShaper Desktop SQLite Storage + Decentralized Two-Peer CDC & Sync Engine.

Maintains the EXACT SAME SQLite schema (version 3) and trigger-based CDC architecture
as Android TaskShaper (Room AppDatabase v3 + SqliteSyncEngine.kt).
Also auto-migrates legacy TaskMan and HabitShaper JSON files on first startup.
"""

import hashlib
import json
import os
import random
import socket
import sqlite3
import time
import uuid
from datetime import datetime, timedelta
from typing import Any, Dict, List, Optional, Tuple

SCHEMA_VERSION = 3
SYNCED_TABLES = (
    "tasks",
    "reminders",
    "productivity_entries",
    "streaks",
    "streak_history",
)

NOW_MS_EXPR = "(CAST(strftime('%s','now') AS INTEGER) * 1000 + CAST(substr(strftime('%f','now'), 4, 3) AS INTEGER))"


class SqliteSyncEngine:
    def __init__(self, db_path: str, device_name: Optional[str] = None):
        self.db_path = db_path
        os.makedirs(os.path.dirname(os.path.abspath(db_path)), exist_ok=True)
        self._device_name = device_name or self._default_device_name()
        self.init_database()

    def _default_device_name(self) -> str:
        try:
            host = socket.gethostname().strip()
            if host:
                return f"{host} (GNOME)"
        except Exception:
            pass
        return "Linux GNOME Desktop"

    def connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(self.db_path, timeout=15.0, isolation_level=None)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        conn.execute("PRAGMA synchronous=NORMAL;")
        conn.execute("PRAGMA busy_timeout=5000;")
        return conn

    def init_database(self) -> None:
        conn = self.connect()
        try:
            conn.execute("BEGIN IMMEDIATE")
            # 5 Domain Tables — identical to Android Room Entities v3
            conn.execute("""
                CREATE TABLE IF NOT EXISTS tasks (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    dateKey TEXT NOT NULL,
                    text TEXT NOT NULL,
                    isDone INTEGER NOT NULL DEFAULT 0,
                    createdAt INTEGER NOT NULL,
                    orderIndex INTEGER NOT NULL DEFAULT 0,
                    category TEXT NOT NULL DEFAULT 'General',
                    syncId TEXT NOT NULL,
                    updatedAt INTEGER NOT NULL DEFAULT 0
                )
            """)
            conn.execute("CREATE INDEX IF NOT EXISTS index_tasks_dateKey ON tasks(dateKey)")
            conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS index_tasks_syncId ON tasks(syncId)")

            conn.execute("""
                CREATE TABLE IF NOT EXISTS reminders (
                    id TEXT PRIMARY KEY NOT NULL,
                    dateKey TEXT NOT NULL,
                    text TEXT NOT NULL,
                    time TEXT NOT NULL,
                    isDismissed INTEGER NOT NULL DEFAULT 0,
                    snoozedUntil TEXT,
                    firedAt TEXT,
                    scheduledTimestamp INTEGER NOT NULL DEFAULT 0,
                    syncId TEXT NOT NULL,
                    updatedAt INTEGER NOT NULL DEFAULT 0
                )
            """)
            conn.execute("CREATE INDEX IF NOT EXISTS index_reminders_dateKey ON reminders(dateKey)")
            conn.execute("CREATE INDEX IF NOT EXISTS index_reminders_isDismissed ON reminders(isDismissed)")
            conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS index_reminders_syncId ON reminders(syncId)")

            conn.execute("""
                CREATE TABLE IF NOT EXISTS productivity_entries (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    dateKey TEXT NOT NULL,
                    title TEXT NOT NULL,
                    sanity INTEGER NOT NULL,
                    score INTEGER NOT NULL,
                    createdAt INTEGER NOT NULL,
                    syncId TEXT NOT NULL,
                    updatedAt INTEGER NOT NULL DEFAULT 0
                )
            """)
            conn.execute("CREATE INDEX IF NOT EXISTS index_productivity_entries_dateKey ON productivity_entries(dateKey)")
            conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS index_productivity_entries_syncId ON productivity_entries(syncId)")

            conn.execute("""
                CREATE TABLE IF NOT EXISTS streaks (
                    id INTEGER PRIMARY KEY NOT NULL,
                    name TEXT NOT NULL,
                    score INTEGER NOT NULL,
                    createdDateKey TEXT NOT NULL,
                    syncId TEXT NOT NULL,
                    updatedAt INTEGER NOT NULL DEFAULT 0
                )
            """)
            conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS index_streaks_syncId ON streaks(syncId)")

            conn.execute("""
                CREATE TABLE IF NOT EXISTS streak_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    streakId INTEGER NOT NULL,
                    dateKey TEXT NOT NULL,
                    isChecked INTEGER NOT NULL,
                    syncId TEXT NOT NULL,
                    updatedAt INTEGER NOT NULL DEFAULT 0
                )
            """)
            conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS index_streak_history_streakId_dateKey ON streak_history(streakId, dateKey)")
            conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS index_streak_history_syncId ON streak_history(syncId)")

            # 7 Sync Metadata & CDC Tables — identical to Android AppDatabase v3
            conn.execute("""
                CREATE TABLE IF NOT EXISTS sync_control (
                    id INTEGER PRIMARY KEY NOT NULL,
                    isApplyingRemote INTEGER NOT NULL DEFAULT 0
                )
            """)
            conn.execute("""
                CREATE TABLE IF NOT EXISTS sync_local_clock (
                    id INTEGER PRIMARY KEY NOT NULL,
                    nodeId TEXT NOT NULL,
                    deviceName TEXT NOT NULL,
                    lastMs INTEGER NOT NULL,
                    counter INTEGER NOT NULL,
                    schemaVersion INTEGER NOT NULL DEFAULT 3
                )
            """)
            conn.execute("""
                CREATE TABLE IF NOT EXISTS sync_peers (
                    peerId TEXT PRIMARY KEY NOT NULL,
                    peerName TEXT NOT NULL,
                    platform TEXT NOT NULL,
                    sharedSecretHex TEXT NOT NULL,
                    lastHost TEXT,
                    lastPort INTEGER NOT NULL DEFAULT 47822,
                    lastAckedOutSeq INTEGER NOT NULL DEFAULT 0,
                    lastInSeqSeen INTEGER NOT NULL DEFAULT 0,
                    lastSyncAtMs INTEGER NOT NULL DEFAULT 0,
                    lastDigest TEXT,
                    autoSyncEnabled INTEGER NOT NULL DEFAULT 1,
                    pairedAtMs INTEGER NOT NULL DEFAULT 0
                )
            """)
            conn.execute("""
                CREATE TABLE IF NOT EXISTS change_log (
                    seq INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    tableName TEXT NOT NULL,
                    rowSyncId TEXT NOT NULL,
                    opType TEXT NOT NULL,
                    hlcTs TEXT NOT NULL,
                    changedAtMs INTEGER NOT NULL
                )
            """)
            conn.execute("CREATE INDEX IF NOT EXISTS index_change_log_tableName_rowSyncId ON change_log(tableName, rowSyncId)")
            conn.execute("""
                CREATE TABLE IF NOT EXISTS tombstones (
                    tableName TEXT NOT NULL,
                    rowSyncId TEXT NOT NULL,
                    deletedHlc TEXT NOT NULL,
                    deletedAtMs INTEGER NOT NULL,
                    PRIMARY KEY (tableName, rowSyncId)
                )
            """)
            conn.execute("""
                CREATE TABLE IF NOT EXISTS row_metadata (
                    tableName TEXT NOT NULL,
                    rowSyncId TEXT NOT NULL,
                    hlcTs TEXT NOT NULL,
                    originNode TEXT NOT NULL,
                    PRIMARY KEY (tableName, rowSyncId)
                )
            """)
            conn.execute("""
                CREATE TABLE IF NOT EXISTS applied_changes (
                    changeId TEXT PRIMARY KEY NOT NULL,
                    sourceNodeId TEXT NOT NULL,
                    sourceSeq INTEGER NOT NULL,
                    appliedAtMs INTEGER NOT NULL
                )
            """)
            conn.execute("CREATE INDEX IF NOT EXISTS index_applied_changes_sourceNodeId_sourceSeq ON applied_changes(sourceNodeId, sourceSeq)")

            now_ms = int(time.time() * 1000)
            conn.execute("INSERT OR IGNORE INTO sync_control (id, isApplyingRemote) VALUES (1, 0)")
            conn.execute(
                "INSERT OR IGNORE INTO sync_local_clock (id, nodeId, deviceName, lastMs, counter, schemaVersion) VALUES (1, ?, ?, ?, 0, ?)",
                (str(uuid.uuid4()), self._device_name, now_ms, SCHEMA_VERSION),
            )

            advance_sql = f"""
                UPDATE sync_local_clock SET
                    counter = CASE WHEN {NOW_MS_EXPR} <= lastMs THEN counter + 1 ELSE 0 END,
                    lastMs = MAX(lastMs, {NOW_MS_EXPR})
                WHERE id = 1;
            """

            for tbl in SYNCED_TABLES:
                conn.execute(f"""
                    CREATE TRIGGER IF NOT EXISTS trg_{tbl}_ai
                    AFTER INSERT ON {tbl}
                    WHEN (SELECT COALESCE(MAX(isApplyingRemote), 0) FROM sync_control) = 0
                    BEGIN
                        {advance_sql}
                        DELETE FROM tombstones WHERE tableName = '{tbl}' AND rowSyncId = NEW.syncId;
                        INSERT OR REPLACE INTO row_metadata (tableName, rowSyncId, hlcTs, originNode)
                            SELECT '{tbl}', NEW.syncId, printf('%013d:%06d:%s', lastMs, counter, nodeId), nodeId
                            FROM sync_local_clock WHERE id = 1;
                        INSERT INTO change_log (tableName, rowSyncId, opType, hlcTs, changedAtMs)
                            SELECT '{tbl}', NEW.syncId, 'INSERT', printf('%013d:%06d:%s', lastMs, counter, nodeId), lastMs
                            FROM sync_local_clock WHERE id = 1;
                    END;
                """)
                conn.execute(f"""
                    CREATE TRIGGER IF NOT EXISTS trg_{tbl}_au
                    AFTER UPDATE ON {tbl}
                    WHEN (SELECT COALESCE(MAX(isApplyingRemote), 0) FROM sync_control) = 0
                    BEGIN
                        {advance_sql}
                        INSERT OR REPLACE INTO row_metadata (tableName, rowSyncId, hlcTs, originNode)
                            SELECT '{tbl}', NEW.syncId, printf('%013d:%06d:%s', lastMs, counter, nodeId), nodeId
                            FROM sync_local_clock WHERE id = 1;
                        INSERT INTO change_log (tableName, rowSyncId, opType, hlcTs, changedAtMs)
                            SELECT '{tbl}', NEW.syncId, 'UPDATE', printf('%013d:%06d:%s', lastMs, counter, nodeId), lastMs
                            FROM sync_local_clock WHERE id = 1;
                    END;
                """)
                conn.execute(f"""
                    CREATE TRIGGER IF NOT EXISTS trg_{tbl}_ad
                    AFTER DELETE ON {tbl}
                    WHEN (SELECT COALESCE(MAX(isApplyingRemote), 0) FROM sync_control) = 0
                    BEGIN
                        {advance_sql}
                        DELETE FROM row_metadata WHERE tableName = '{tbl}' AND rowSyncId = OLD.syncId;
                        INSERT OR REPLACE INTO tombstones (tableName, rowSyncId, deletedHlc, deletedAtMs)
                            SELECT '{tbl}', OLD.syncId, printf('%013d:%06d:%s', lastMs, counter, nodeId), lastMs
                            FROM sync_local_clock WHERE id = 1;
                        INSERT INTO change_log (tableName, rowSyncId, opType, hlcTs, changedAtMs)
                            SELECT '{tbl}', OLD.syncId, 'DELETE', printf('%013d:%06d:%s', lastMs, counter, nodeId), lastMs
                            FROM sync_local_clock WHERE id = 1;
                    END;
                """)
            conn.execute("COMMIT")
        except Exception:
            conn.execute("ROLLBACK")
            raise
        finally:
            conn.close()

    # ── Node & Peer Management ──

    def get_local_node_info(self) -> Dict[str, Any]:
        conn = self.connect()
        try:
            row = conn.execute(
                "SELECT nodeId, deviceName, lastMs, counter, schemaVersion FROM sync_local_clock WHERE id = 1"
            ).fetchone()
            return dict(row)
        finally:
            conn.close()

    def set_device_name(self, name: str) -> None:
        conn = self.connect()
        try:
            conn.execute("UPDATE sync_local_clock SET deviceName = ? WHERE id = 1", (name.strip(),))
        finally:
            conn.close()

    def get_max_change_seq(self) -> int:
        conn = self.connect()
        try:
            row = conn.execute("SELECT COALESCE(MAX(seq), 0) AS m FROM change_log").fetchone()
            return int(row["m"])
        finally:
            conn.close()

    def get_peer(self, peer_id: str) -> Optional[Dict[str, Any]]:
        conn = self.connect()
        try:
            row = conn.execute("SELECT * FROM sync_peers WHERE peerId = ?", (peer_id,)).fetchone()
            return dict(row) if row else None
        finally:
            conn.close()

    def get_all_peers(self) -> List[Dict[str, Any]]:
        conn = self.connect()
        try:
            rows = conn.execute("SELECT * FROM sync_peers ORDER BY pairedAtMs ASC").fetchall()
            return [dict(r) for r in rows]
        finally:
            conn.close()

    def save_peer(self, peer: Dict[str, Any]) -> None:
        conn = self.connect()
        try:
            conn.execute(
                """
                INSERT OR REPLACE INTO sync_peers (
                    peerId, peerName, platform, sharedSecretHex, lastHost, lastPort,
                    lastAckedOutSeq, lastInSeqSeen, lastSyncAtMs, lastDigest,
                    autoSyncEnabled, pairedAtMs
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    peer["peerId"],
                    peer["peerName"],
                    peer.get("platform", "android"),
                    peer["sharedSecretHex"],
                    peer.get("lastHost"),
                    int(peer.get("lastPort", 47822)),
                    int(peer.get("lastAckedOutSeq", 0)),
                    int(peer.get("lastInSeqSeen", 0)),
                    int(peer.get("lastSyncAtMs", 0)),
                    peer.get("lastDigest"),
                    1 if peer.get("autoSyncEnabled", True) else 0,
                    int(peer.get("pairedAtMs", int(time.time() * 1000))),
                ),
            )
        finally:
            conn.close()

    def delete_peer(self, peer_id: str) -> None:
        conn = self.connect()
        try:
            conn.execute("BEGIN IMMEDIATE")
            conn.execute("DELETE FROM sync_peers WHERE peerId = ?", (peer_id,))
            conn.execute("DELETE FROM applied_changes WHERE sourceNodeId = ?", (peer_id,))
            conn.execute("COMMIT")
        finally:
            conn.close()

    def set_peer_auto_sync(self, peer_id: str, enabled: bool) -> None:
        conn = self.connect()
        try:
            conn.execute(
                "UPDATE sync_peers SET autoSyncEnabled = ? WHERE peerId = ?",
                (1 if enabled else 0, peer_id),
            )
        finally:
            conn.close()

    def update_peer_endpoint(self, peer_id: str, host: Optional[str], port: int) -> None:
        conn = self.connect()
        try:
            conn.execute(
                "UPDATE sync_peers SET lastHost = ?, lastPort = ? WHERE peerId = ?",
                (host, port, peer_id),
            )
        finally:
            conn.close()

    # ── Sync Protocol Engine (CDC Extraction, Atomic Apply, Digest, Compaction) ──

    @staticmethod
    def compute_batch_sha256(changes: List[Dict[str, Any]]) -> str:
        lines = []
        for obj in changes:
            lines.append(
                f"{obj['changeId']}|{obj['tableName']}|{obj['rowSyncId']}|{obj['op']}|{obj['hlcTs']}\n"
            )
        return hashlib.sha256("".join(lines).encode("utf-8")).hexdigest()

    def build_outbound_batch(self, since_seq: int) -> Dict[str, Any]:
        conn = self.connect()
        try:
            info = conn.execute("SELECT * FROM sync_local_clock WHERE id = 1").fetchone()
            node_id = info["nodeId"]
            max_seq = int(conn.execute("SELECT COALESCE(MAX(seq), 0) FROM change_log").fetchone()[0])

            if max_seq <= since_seq:
                return {
                    "fromSeq": since_seq,
                    "toSeq": since_seq,
                    "changes": [],
                    "batchSha256": self.compute_batch_sha256([]),
                }

            rows = conn.execute(
                "SELECT seq, tableName, rowSyncId, opType, hlcTs FROM change_log WHERE seq > ? AND seq <= ? ORDER BY seq ASC",
                (since_seq, max_seq),
            ).fetchall()

            latest_by_key: Dict[Tuple[str, str], sqlite3.Row] = {}
            for r in rows:
                latest_by_key[(r["tableName"], r["rowSyncId"])] = r

            table_order = {
                "streaks": 1,
                "streak_history": 2,
                "tasks": 3,
                "reminders": 4,
                "productivity_entries": 5,
            }
            sorted_items = sorted(
                latest_by_key.values(),
                key=lambda r: (table_order.get(r["tableName"], 99), r["seq"]),
            )

            changes = []
            for item in sorted_items:
                tbl = item["tableName"]
                sync_id = item["rowSyncId"]
                seq = int(item["seq"])
                ev: Dict[str, Any] = {
                    "changeId": f"{node_id}:{seq}",
                    "sourceNodeId": node_id,
                    "sourceSeq": seq,
                    "tableName": tbl,
                    "rowSyncId": sync_id,
                }
                if item["opType"] == "DELETE":
                    ev["op"] = "DELETE"
                    ev["hlcTs"] = self._get_tombstone_hlc(conn, tbl, sync_id) or item["hlcTs"]
                    ev["data"] = None
                else:
                    snap = self._read_row_snapshot(conn, tbl, sync_id)
                    if snap is not None:
                        ev["op"] = "UPSERT"
                        ev["hlcTs"] = self._get_row_metadata_hlc(conn, tbl, sync_id) or item["hlcTs"]
                        ev["data"] = snap
                    else:
                        ev["op"] = "DELETE"
                        ev["hlcTs"] = self._get_tombstone_hlc(conn, tbl, sync_id) or item["hlcTs"]
                        ev["data"] = None
                changes.append(ev)

            return {
                "fromSeq": since_seq,
                "toSeq": max_seq,
                "changes": changes,
                "batchSha256": self.compute_batch_sha256(changes),
            }
        finally:
            conn.close()

    def build_full_state_snapshot(self) -> Dict[str, Any]:
        conn = self.connect()
        try:
            info = conn.execute("SELECT * FROM sync_local_clock WHERE id = 1").fetchone()
            node_id = info["nodeId"]
            max_seq = int(conn.execute("SELECT COALESCE(MAX(seq), 0) FROM change_log").fetchone()[0])
            default_hlc = f"{info['lastMs']:013d}:{info['counter']:06d}:{node_id}"
            changes = []
            synth_seq = 1

            for tbl in ("streaks", "streak_history", "tasks", "reminders", "productivity_entries"):
                rows = conn.execute(f"SELECT syncId FROM {tbl} ORDER BY syncId ASC").fetchall()
                for r in rows:
                    sync_id = r["syncId"]
                    snap = self._read_row_snapshot(conn, tbl, sync_id)
                    if snap is None:
                        continue
                    hlc = self._get_row_metadata_hlc(conn, tbl, sync_id) or default_hlc
                    changes.append({
                        "changeId": f"{node_id}:snap:{synth_seq}",
                        "sourceNodeId": node_id,
                        "sourceSeq": synth_seq,
                        "tableName": tbl,
                        "rowSyncId": sync_id,
                        "op": "UPSERT",
                        "hlcTs": hlc,
                        "data": snap,
                    })
                    synth_seq += 1

            for r in conn.execute("SELECT tableName, rowSyncId, deletedHlc FROM tombstones").fetchall():
                changes.append({
                    "changeId": f"{node_id}:snap:{synth_seq}",
                    "sourceNodeId": node_id,
                    "sourceSeq": synth_seq,
                    "tableName": r["tableName"],
                    "rowSyncId": r["rowSyncId"],
                    "op": "DELETE",
                    "hlcTs": r["deletedHlc"],
                    "data": None,
                })
                synth_seq += 1

            return {
                "fromSeq": 0,
                "toSeq": max_seq,
                "changes": changes,
                "batchSha256": self.compute_batch_sha256(changes),
            }
        finally:
            conn.close()

    def apply_inbound_batch(
        self,
        peer_id: str,
        changes: List[Dict[str, Any]],
        remote_to_seq: int,
        expected_sha256: Optional[str] = None,
        is_snapshot_reconcile: bool = False,
    ) -> Dict[str, Any]:
        if expected_sha256 is not None:
            actual_sha = self.compute_batch_sha256(changes)
            if actual_sha.lower() != expected_sha256.lower():
                raise PermissionError("Batch SHA-256 integrity verification failed")

        conn = self.connect()
        applied = 0
        skipped_dupes = 0
        conflicts_local_win = 0
        max_source_seq = 0
        max_incoming_hlc: Optional[str] = None
        now_ms = int(time.time() * 1000)

        try:
            conn.execute("BEGIN IMMEDIATE")
            conn.execute("UPDATE sync_control SET isApplyingRemote = 1 WHERE id = 1")

            for ev in changes:
                change_id = ev["changeId"]
                source_node_id = ev["sourceNodeId"]
                source_seq = int(ev["sourceSeq"])
                tbl = ev["tableName"]
                row_sync_id = ev["rowSyncId"]
                op = ev["op"]
                incoming_hlc = ev["hlcTs"]

                if not is_snapshot_reconcile and source_seq > max_source_seq:
                    max_source_seq = source_seq
                if max_incoming_hlc is None or incoming_hlc > max_incoming_hlc:
                    max_incoming_hlc = incoming_hlc

                if not is_snapshot_reconcile and self._is_change_applied(conn, change_id):
                    skipped_dupes += 1
                    continue

                local_hlc = self._get_effective_local_hlc(conn, tbl, row_sync_id)
                if local_hlc is not None and incoming_hlc < local_hlc:
                    conflicts_local_win += 1
                    if not is_snapshot_reconcile:
                        self._record_applied_change(conn, change_id, source_node_id, source_seq, now_ms)
                    continue

                if op == "DELETE":
                    self._delete_row_by_sync_id(conn, tbl, row_sync_id)
                    conn.execute(
                        "DELETE FROM row_metadata WHERE tableName = ? AND rowSyncId = ?",
                        (tbl, row_sync_id),
                    )
                    conn.execute(
                        "INSERT OR REPLACE INTO tombstones (tableName, rowSyncId, deletedHlc, deletedAtMs) VALUES (?, ?, ?, ?)",
                        (tbl, row_sync_id, incoming_hlc, now_ms),
                    )
                    applied += 1
                elif op == "UPSERT":
                    data = ev["data"]
                    if self._upsert_row_from_json(conn, tbl, row_sync_id, data):
                        conn.execute(
                            "DELETE FROM tombstones WHERE tableName = ? AND rowSyncId = ?",
                            (tbl, row_sync_id),
                        )
                        conn.execute(
                            "INSERT OR REPLACE INTO row_metadata (tableName, rowSyncId, hlcTs, originNode) VALUES (?, ?, ?, ?)",
                            (tbl, row_sync_id, incoming_hlc, source_node_id),
                        )
                        applied += 1

                if not is_snapshot_reconcile:
                    self._record_applied_change(conn, change_id, source_node_id, source_seq, now_ms)

            if max_incoming_hlc is not None:
                self._advance_local_clock_past(conn, max_incoming_hlc)

            if not is_snapshot_reconcile and remote_to_seq > 0:
                conn.execute(
                    "UPDATE sync_peers SET lastInSeqSeen = MAX(lastInSeqSeen, ?) WHERE peerId = ?",
                    (remote_to_seq, peer_id),
                )

            conn.execute("UPDATE sync_control SET isApplyingRemote = 0 WHERE id = 1")
            conn.execute("COMMIT")
        except Exception:
            try:
                conn.execute("UPDATE sync_control SET isApplyingRemote = 0 WHERE id = 1")
                conn.execute("ROLLBACK")
            except Exception:
                pass
            raise
        finally:
            conn.close()

        return {
            "appliedCount": applied,
            "skippedDuplicates": skipped_dupes,
            "conflictsResolvedLocalWin": conflicts_local_win,
            "maxSourceSeqCommitted": max(max_source_seq, remote_to_seq),
            "localDigest": self.compute_canonical_state_digest(),
        }

    def record_peer_ack_and_compact(self, peer_id: str, acked_out_seq: int, remote_digest: Optional[str]) -> None:
        conn = self.connect()
        now_ms = int(time.time() * 1000)
        try:
            conn.execute("BEGIN IMMEDIATE")
            conn.execute(
                "UPDATE sync_peers SET lastAckedOutSeq = MAX(lastAckedOutSeq, ?), lastSyncAtMs = ?, lastDigest = ? WHERE peerId = ?",
                (acked_out_seq, now_ms, remote_digest, peer_id),
            )
            rows = conn.execute("SELECT lastAckedOutSeq FROM sync_peers").fetchall()
            if rows:
                min_ack = min(int(r["lastAckedOutSeq"]) for r in rows)
                if min_ack > 0:
                    conn.execute("DELETE FROM change_log WHERE seq <= ?", (min_ack,))
            thirty_days_ago = now_ms - (30 * 24 * 60 * 60 * 1000)
            conn.execute("DELETE FROM tombstones WHERE deletedAtMs < ?", (thirty_days_ago,))
            conn.execute("COMMIT")
        except Exception:
            conn.execute("ROLLBACK")
            raise
        finally:
            conn.close()

    def compute_canonical_state_digest(self) -> str:
        conn = self.connect()
        try:
            lines: List[str] = []
            for r in conn.execute(
                "SELECT syncId, dateKey, text, isDone, orderIndex, category FROM tasks ORDER BY syncId ASC"
            ):
                lines.append(
                    f"T|{r['syncId']}|{r['dateKey']}|{r['text']}|{int(r['isDone'])}|{int(r['orderIndex'])}|{r['category']}"
                )
            for r in conn.execute(
                "SELECT syncId, id, dateKey, text, time, isDismissed, snoozedUntil, firedAt, scheduledTimestamp FROM reminders ORDER BY syncId ASC"
            ):
                snoozed = "" if r["snoozedUntil"] is None else r["snoozedUntil"]
                fired = "" if r["firedAt"] is None else r["firedAt"]
                lines.append(
                    f"R|{r['syncId']}|{r['id']}|{r['dateKey']}|{r['text']}|{r['time']}|{int(r['isDismissed'])}|{snoozed}|{fired}|{int(r['scheduledTimestamp'])}"
                )
            for r in conn.execute(
                "SELECT syncId, dateKey, title, sanity, score FROM productivity_entries ORDER BY syncId ASC"
            ):
                lines.append(
                    f"P|{r['syncId']}|{r['dateKey']}|{r['title']}|{int(r['sanity'])}|{int(r['score'])}"
                )
            for r in conn.execute(
                "SELECT syncId, name, score, createdDateKey FROM streaks ORDER BY syncId ASC"
            ):
                lines.append(f"S|{r['syncId']}|{r['name']}|{int(r['score'])}|{r['createdDateKey']}")
            for r in conn.execute(
                """
                SELECT sh.syncId, COALESCE(s.syncId, CAST(sh.streakId AS TEXT)) AS sSyncId, sh.dateKey, sh.isChecked
                FROM streak_history sh
                LEFT JOIN streaks s ON sh.streakId = s.id
                ORDER BY 2 ASC, sh.dateKey ASC
                """
            ):
                lines.append(f"H|{r['syncId']}|{r['sSyncId']}|{r['dateKey']}|{int(r['isChecked'])}")

            return hashlib.sha256("\n".join(lines).encode("utf-8")).hexdigest()
        finally:
            conn.close()

    # ── Internal CDC Helpers ──

    def _read_row_snapshot(self, conn: sqlite3.Connection, tbl: str, sync_id: str) -> Optional[Dict[str, Any]]:
        if tbl == "tasks":
            r = conn.execute(
                "SELECT dateKey, text, isDone, createdAt, orderIndex, category, syncId, updatedAt FROM tasks WHERE syncId = ? LIMIT 1",
                (sync_id,),
            ).fetchone()
            if not r:
                return None
            return {
                "dateKey": r["dateKey"],
                "text": r["text"],
                "isDone": bool(r["isDone"]),
                "createdAt": int(r["createdAt"]),
                "orderIndex": int(r["orderIndex"]),
                "category": r["category"],
                "syncId": r["syncId"],
                "updatedAt": int(r["updatedAt"]),
            }
        elif tbl == "reminders":
            r = conn.execute(
                "SELECT id, dateKey, text, time, isDismissed, snoozedUntil, firedAt, scheduledTimestamp, syncId, updatedAt FROM reminders WHERE syncId = ? LIMIT 1",
                (sync_id,),
            ).fetchone()
            if not r:
                return None
            return {
                "id": r["id"],
                "dateKey": r["dateKey"],
                "text": r["text"],
                "time": r["time"],
                "isDismissed": bool(r["isDismissed"]),
                "snoozedUntil": r["snoozedUntil"],
                "firedAt": r["firedAt"],
                "scheduledTimestamp": int(r["scheduledTimestamp"]),
                "syncId": r["syncId"],
                "updatedAt": int(r["updatedAt"]),
            }
        elif tbl == "productivity_entries":
            r = conn.execute(
                "SELECT dateKey, title, sanity, score, createdAt, syncId, updatedAt FROM productivity_entries WHERE syncId = ? LIMIT 1",
                (sync_id,),
            ).fetchone()
            if not r:
                return None
            return {
                "dateKey": r["dateKey"],
                "title": r["title"],
                "sanity": int(r["sanity"]),
                "score": int(r["score"]),
                "createdAt": int(r["createdAt"]),
                "syncId": r["syncId"],
                "updatedAt": int(r["updatedAt"]),
            }
        elif tbl == "streaks":
            r = conn.execute(
                "SELECT id, name, score, createdDateKey, syncId, updatedAt FROM streaks WHERE syncId = ? LIMIT 1",
                (sync_id,),
            ).fetchone()
            if not r:
                return None
            return {
                "id": int(r["id"]),
                "name": r["name"],
                "score": int(r["score"]),
                "createdDateKey": r["createdDateKey"],
                "syncId": r["syncId"],
                "updatedAt": int(r["updatedAt"]),
            }
        elif tbl == "streak_history":
            r = conn.execute(
                """
                SELECT sh.streakId, sh.dateKey, sh.isChecked, sh.syncId, sh.updatedAt, s.syncId AS streakSyncId
                FROM streak_history sh
                LEFT JOIN streaks s ON sh.streakId = s.id
                WHERE sh.syncId = ? LIMIT 1
                """,
                (sync_id,),
            ).fetchone()
            if not r:
                return None
            return {
                "streakId": int(r["streakId"]),
                "dateKey": r["dateKey"],
                "isChecked": bool(r["isChecked"]),
                "syncId": r["syncId"],
                "updatedAt": int(r["updatedAt"]),
                "streakSyncId": r["streakSyncId"],
            }
        return None

    def _upsert_row_from_json(self, conn: sqlite3.Connection, tbl: str, sync_id: str, data: Dict[str, Any]) -> bool:
        now_ms = int(time.time() * 1000)
        if tbl == "tasks":
            existing = conn.execute("SELECT id FROM tasks WHERE syncId = ? LIMIT 1", (sync_id,)).fetchone()
            vals = (
                data["dateKey"],
                data["text"],
                1 if data.get("isDone", False) else 0,
                int(data.get("createdAt", now_ms)),
                int(data.get("orderIndex", 0)),
                data.get("category", "General"),
                int(data.get("updatedAt", now_ms)),
            )
            if existing:
                conn.execute(
                    "UPDATE tasks SET dateKey=?, text=?, isDone=?, createdAt=?, orderIndex=?, category=?, updatedAt=? WHERE id=?",
                    vals + (int(existing["id"]),),
                )
            else:
                conn.execute(
                    "INSERT INTO tasks (dateKey, text, isDone, createdAt, orderIndex, category, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    vals[:-1] + (sync_id, vals[-1]),
                )
            return True
        elif tbl == "reminders":
            conn.execute(
                """
                INSERT OR REPLACE INTO reminders (id, dateKey, text, time, isDismissed, snoozedUntil, firedAt, scheduledTimestamp, syncId, updatedAt)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    data.get("id", sync_id),
                    data["dateKey"],
                    data["text"],
                    data["time"],
                    1 if data.get("isDismissed", False) else 0,
                    data.get("snoozedUntil"),
                    data.get("firedAt"),
                    int(data.get("scheduledTimestamp", 0)),
                    sync_id,
                    int(data.get("updatedAt", now_ms)),
                ),
            )
            return True
        elif tbl == "productivity_entries":
            existing = conn.execute("SELECT id FROM productivity_entries WHERE syncId = ? LIMIT 1", (sync_id,)).fetchone()
            vals = (
                data["dateKey"],
                data["title"],
                int(data["sanity"]),
                int(data["score"]),
                int(data.get("createdAt", now_ms)),
                int(data.get("updatedAt", now_ms)),
            )
            if existing:
                conn.execute(
                    "UPDATE productivity_entries SET dateKey=?, title=?, sanity=?, score=?, createdAt=?, updatedAt=? WHERE id=?",
                    vals + (int(existing["id"]),),
                )
            else:
                conn.execute(
                    "INSERT INTO productivity_entries (dateKey, title, sanity, score, createdAt, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    vals[:-1] + (sync_id, vals[-1]),
                )
            return True
        elif tbl == "streaks":
            existing = conn.execute("SELECT id FROM streaks WHERE syncId = ? LIMIT 1", (sync_id,)).fetchone()
            if existing:
                conn.execute(
                    "UPDATE streaks SET name=?, score=?, createdDateKey=?, updatedAt=? WHERE id=?",
                    (data["name"], int(data["score"]), data["createdDateKey"], int(data.get("updatedAt", now_ms)), int(existing["id"])),
                )
            else:
                pk_id = int(data["id"])
                clash = conn.execute("SELECT id FROM streaks WHERE id = ?", (pk_id,)).fetchone()
                if clash:
                    pk_id = now_ms + random.randint(1, 9999)
                conn.execute(
                    "INSERT INTO streaks (id, name, score, createdDateKey, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?)",
                    (pk_id, data["name"], int(data["score"]), data["createdDateKey"], sync_id, int(data.get("updatedAt", now_ms))),
                )
            return True
        elif tbl == "streak_history":
            remote_sid = int(data["streakId"])
            streak_sync_id = data.get("streakSyncId")
            local_sid = None
            if streak_sync_id:
                sr = conn.execute("SELECT id FROM streaks WHERE syncId = ? LIMIT 1", (streak_sync_id,)).fetchone()
                if sr:
                    local_sid = int(sr["id"])
            if local_sid is None:
                sr = conn.execute("SELECT id FROM streaks WHERE id = ? LIMIT 1", (remote_sid,)).fetchone()
                if sr:
                    local_sid = int(sr["id"])
            final_sid = local_sid if local_sid is not None else remote_sid
            date_key = data["dateKey"]
            is_checked = 1 if data.get("isChecked", False) else 0
            updated_at = int(data.get("updatedAt", now_ms))

            by_sync = conn.execute("SELECT id FROM streak_history WHERE syncId = ? LIMIT 1", (sync_id,)).fetchone()
            by_nat = conn.execute(
                "SELECT id FROM streak_history WHERE streakId = ? AND dateKey = ? LIMIT 1",
                (final_sid, date_key),
            ).fetchone()
            target = by_sync or by_nat
            if target:
                conn.execute(
                    "UPDATE streak_history SET streakId=?, dateKey=?, isChecked=?, syncId=?, updatedAt=? WHERE id=?",
                    (final_sid, date_key, is_checked, sync_id, updated_at, int(target["id"])),
                )
            else:
                conn.execute(
                    "INSERT INTO streak_history (streakId, dateKey, isChecked, syncId, updatedAt) VALUES (?, ?, ?, ?, ?)",
                    (final_sid, date_key, is_checked, sync_id, updated_at),
                )
            return True
        return False

    def _delete_row_by_sync_id(self, conn: sqlite3.Connection, tbl: str, sync_id: str) -> None:
        if tbl == "streaks":
            sr = conn.execute("SELECT id FROM streaks WHERE syncId = ? LIMIT 1", (sync_id,)).fetchone()
            if sr:
                conn.execute("DELETE FROM streak_history WHERE streakId = ?", (int(sr["id"]),))
        conn.execute(f"DELETE FROM {tbl} WHERE syncId = ?", (sync_id,))

    def _get_row_metadata_hlc(self, conn: sqlite3.Connection, tbl: str, sync_id: str) -> Optional[str]:
        r = conn.execute(
            "SELECT hlcTs FROM row_metadata WHERE tableName = ? AND rowSyncId = ? LIMIT 1",
            (tbl, sync_id),
        ).fetchone()
        return r["hlcTs"] if r else None

    def _get_tombstone_hlc(self, conn: sqlite3.Connection, tbl: str, sync_id: str) -> Optional[str]:
        r = conn.execute(
            "SELECT deletedHlc FROM tombstones WHERE tableName = ? AND rowSyncId = ? LIMIT 1",
            (tbl, sync_id),
        ).fetchone()
        return r["deletedHlc"] if r else None

    def _get_effective_local_hlc(self, conn: sqlite3.Connection, tbl: str, sync_id: str) -> Optional[str]:
        meta = self._get_row_metadata_hlc(conn, tbl, sync_id)
        tomb = self._get_tombstone_hlc(conn, tbl, sync_id)
        if meta is None:
            return tomb
        if tomb is None:
            return meta
        return meta if meta >= tomb else tomb

    def _is_change_applied(self, conn: sqlite3.Connection, change_id: str) -> bool:
        return (
            conn.execute("SELECT 1 FROM applied_changes WHERE changeId = ? LIMIT 1", (change_id,)).fetchone()
            is not None
        )

    def _record_applied_change(
        self, conn: sqlite3.Connection, change_id: str, source_node_id: str, source_seq: int, now_ms: int
    ) -> None:
        conn.execute(
            "INSERT OR IGNORE INTO applied_changes (changeId, sourceNodeId, sourceSeq, appliedAtMs) VALUES (?, ?, ?, ?)",
            (change_id, source_node_id, source_seq, now_ms),
        )

    def _advance_local_clock_past(self, conn: sqlite3.Connection, remote_hlc: str) -> None:
        parts = remote_hlc.split(":", 2)
        if len(parts) < 2:
            return
        try:
            remote_ms = int(parts[0])
            remote_counter = int(parts[1])
        except ValueError:
            return
        row = conn.execute("SELECT lastMs, counter FROM sync_local_clock WHERE id = 1").fetchone()
        if not row:
            return
        cur_ms = int(row["lastMs"])
        cur_counter = int(row["counter"])
        now_ms = int(time.time() * 1000)
        new_ms = max(now_ms, cur_ms, remote_ms)
        if new_ms > cur_ms and new_ms > remote_ms:
            new_counter = 0
        elif new_ms == cur_ms and new_ms == remote_ms:
            new_counter = max(cur_counter, remote_counter) + 1
        elif new_ms == remote_ms:
            new_counter = remote_counter + 1
        else:
            new_counter = cur_counter + 1
        conn.execute(
            "UPDATE sync_local_clock SET lastMs = ?, counter = ? WHERE id = 1",
            (new_ms, new_counter),
        )

    # ── Domain CRUD & Mathematical Parity Helpers for GNOME Extension UI ──

    @staticmethod
    def today_key() -> str:
        return datetime.now().strftime("%Y-%m-%d")

    def add_task(self, date_key: str, text: str, category: str = "General") -> int:
        if date_key < self.today_key() or not text.strip():
            return -1
        now_ms = int(time.time() * 1000)
        conn = self.connect()
        try:
            cur = conn.execute(
                "INSERT INTO tasks (dateKey, text, isDone, createdAt, orderIndex, category, syncId, updatedAt) VALUES (?, ?, 0, ?, 0, ?, ?, ?)",
                (date_key, text.strip(), now_ms, category, str(uuid.uuid4()), now_ms),
            )
            return int(cur.lastrowid)
        finally:
            conn.close()

    def toggle_task(self, task_id: int) -> None:
        conn = self.connect()
        try:
            row = conn.execute("SELECT dateKey, isDone FROM tasks WHERE id = ?", (task_id,)).fetchone()
            if not row or row["dateKey"] < self.today_key():
                return
            now_ms = int(time.time() * 1000)
            conn.execute(
                "UPDATE tasks SET isDone = ?, updatedAt = ? WHERE id = ?",
                (0 if row["isDone"] else 1, now_ms, task_id),
            )
        finally:
            conn.close()

    def delete_task(self, task_id: int) -> None:
        conn = self.connect()
        try:
            row = conn.execute("SELECT dateKey FROM tasks WHERE id = ?", (task_id,)).fetchone()
            if not row or row["dateKey"] < self.today_key():
                return
            conn.execute("DELETE FROM tasks WHERE id = ?", (task_id,))
        finally:
            conn.close()

    def add_reminder(self, date_key: str, text: str, time_str: str, scheduled_ts: int = 0) -> Optional[str]:
        if date_key < self.today_key() or not text.strip():
            return None
        now_ms = int(time.time() * 1000)
        rem_id = f"rem_{now_ms}_{random.randint(1000, 9999)}"
        if scheduled_ts == 0:
            try:
                dt = datetime.strptime(f"{date_key} {time_str}", "%Y-%m-%d %H:%M")
                scheduled_ts = int(dt.timestamp() * 1000)
            except Exception:
                scheduled_ts = now_ms
        conn = self.connect()
        try:
            conn.execute(
                "INSERT INTO reminders (id, dateKey, text, time, isDismissed, snoozedUntil, firedAt, scheduledTimestamp, syncId, updatedAt) VALUES (?, ?, ?, ?, 0, NULL, NULL, ?, ?, ?)",
                (rem_id, date_key, text.strip(), time_str, scheduled_ts, rem_id, now_ms),
            )
            return rem_id
        finally:
            conn.close()

    def mark_reminder_fired(self, rem_id: str) -> None:
        conn = self.connect()
        try:
            conn.execute(
                "UPDATE reminders SET firedAt = ?, updatedAt = ? WHERE id = ?",
                (datetime.now().isoformat(), int(time.time() * 1000), rem_id),
            )
        finally:
            conn.close()

    def dismiss_reminder(self, rem_id: str) -> None:
        conn = self.connect()
        try:
            conn.execute(
                "UPDATE reminders SET isDismissed = 1, updatedAt = ? WHERE id = ?",
                (int(time.time() * 1000), rem_id),
            )
        finally:
            conn.close()

    def snooze_reminder(self, rem_id: str, minutes: int = 5) -> None:
        snooze_dt = (datetime.now() + timedelta(minutes=minutes)).isoformat()
        conn = self.connect()
        try:
            conn.execute(
                "UPDATE reminders SET snoozedUntil = ?, firedAt = NULL, updatedAt = ? WHERE id = ?",
                (snooze_dt, int(time.time() * 1000), rem_id),
            )
        finally:
            conn.close()

    def get_active_reminders(self) -> List[Dict[str, Any]]:
        today = self.today_key()
        conn = self.connect()
        try:
            # Auto-dismiss past reminders logically (matches Android fix)
            conn.execute(
                "UPDATE reminders SET isDismissed = 1, updatedAt = ? WHERE isDismissed = 0 AND dateKey < ?",
                (int(time.time() * 1000), today),
            )
            rows = conn.execute("SELECT * FROM reminders WHERE isDismissed = 0 ORDER BY dateKey ASC, time ASC").fetchall()
            return [dict(r) for r in rows]
        finally:
            conn.close()

    def add_productivity_entry(self, date_key: str, title: str, sanity: int, score: int) -> int:
        if not title.strip():
            return -1
        now_ms = int(time.time() * 1000)
        sanity = max(1, min(3, int(sanity)))
        score = max(1, min(5, int(score)))
        conn = self.connect()
        try:
            cur = conn.execute(
                "INSERT INTO productivity_entries (dateKey, title, sanity, score, createdAt, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?)",
                (date_key, title.strip(), sanity, score, now_ms, str(uuid.uuid4()), now_ms),
            )
            return int(cur.lastrowid)
        finally:
            conn.close()

    def delete_productivity_entry(self, entry_id: int) -> None:
        conn = self.connect()
        try:
            conn.execute("DELETE FROM productivity_entries WHERE id = ?", (entry_id,))
        finally:
            conn.close()

    def add_streak(self, name: str, score: int) -> int:
        if not name.strip():
            return -1
        now_ms = int(time.time() * 1000)
        today = self.today_key()
        conn = self.connect()
        try:
            conn.execute(
                "INSERT INTO streaks (id, name, score, createdDateKey, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?)",
                (now_ms, name.strip(), int(score), today, str(uuid.uuid4()), now_ms),
            )
            return now_ms
        finally:
            conn.close()

    def delete_streak(self, streak_id: int) -> None:
        conn = self.connect()
        try:
            conn.execute("BEGIN IMMEDIATE")
            conn.execute("DELETE FROM streak_history WHERE streakId = ?", (streak_id,))
            conn.execute("DELETE FROM streaks WHERE id = ?", (streak_id,))
            conn.execute("COMMIT")
        finally:
            conn.close()

    def toggle_streak(self, streak_id: int, date_key: str) -> None:
        if date_key < self.today_key():
            return
        now_ms = int(time.time() * 1000)
        conn = self.connect()
        try:
            row = conn.execute(
                "SELECT id, isChecked FROM streak_history WHERE streakId = ? AND dateKey = ? LIMIT 1",
                (streak_id, date_key),
            ).fetchone()
            if row:
                conn.execute(
                    "UPDATE streak_history SET isChecked = ?, updatedAt = ? WHERE id = ?",
                    (0 if row["isChecked"] else 1, now_ms, int(row["id"])),
                )
            else:
                conn.execute(
                    "INSERT INTO streak_history (streakId, dateKey, isChecked, syncId, updatedAt) VALUES (?, ?, 1, ?, ?)",
                    (streak_id, date_key, str(uuid.uuid4()), now_ms),
                )
        finally:
            conn.close()

    def get_streak_count(self, conn: sqlite3.Connection, streak_id: int, target_date_key: str) -> int:
        rows = conn.execute(
            "SELECT dateKey, isChecked FROM streak_history WHERE streakId = ?",
            (streak_id,),
        ).fetchall()
        hist = {r["dateKey"]: bool(r["isChecked"]) for r in rows}
        base_dt = datetime.strptime(target_date_key, "%Y-%m-%d").date()

        streak = 0
        pre_gap_streak = 0
        missed = 0
        post_miss_checked = 0

        for offset in range(364, -1, -1):
            check_key = (base_dt - timedelta(days=offset)).strftime("%Y-%m-%d")
            if hist.get(check_key, False):
                if missed == 0:
                    streak += 1
                else:
                    post_miss_checked += 1
                    if post_miss_checked >= missed * 2:
                        streak = pre_gap_streak + missed + post_miss_checked
                        pre_gap_streak = 0
                        missed = 0
                        post_miss_checked = 0
            else:
                if missed == 0:
                    if streak > 0:
                        pre_gap_streak = streak
                        streak = 0
                        missed = 1
                        post_miss_checked = 0
                else:
                    if post_miss_checked > 0:
                        # Interrupting an unrecovered run discards the older pre-gap streak
                        pre_gap_streak = post_miss_checked
                        missed = 1
                        post_miss_checked = 0
                    else:
                        missed += 1
                        if missed > 30:
                            pre_gap_streak = 0
                            missed = 0
                            post_miss_checked = 0

        return post_miss_checked if missed > 0 else streak

    def calculate_day_metric(self, conn: sqlite3.Connection, date_key: str, today_key: str) -> float:
        entries = conn.execute(
            "SELECT sanity, score FROM productivity_entries WHERE dateKey = ?",
            (date_key,),
        ).fetchall()
        total_sum = 0.0
        valid_count = 0
        for e in entries:
            if e["sanity"] == 1:
                total_sum += e["score"]
                valid_count += 1
            elif e["sanity"] == 2:
                total_sum -= e["score"]
                valid_count += 1

        streaks = conn.execute("SELECT id, score, createdDateKey FROM streaks").fetchall()
        for s in streaks:
            if s["createdDateKey"] > date_key:
                continue
            hist = conn.execute(
                "SELECT isChecked FROM streak_history WHERE streakId = ? AND dateKey = ? LIMIT 1",
                (int(s["id"]), date_key),
            ).fetchone()
            checked = bool(hist["isChecked"]) if hist else False
            if checked:
                total_sum += s["score"]
                valid_count += 1
            elif date_key < today_key:
                total_sum -= s["score"]
                valid_count += 1

        if valid_count == 0:
            return 0.0
        avg = total_sum / valid_count
        return max(-5.0, min(5.0, avg))

    def get_ui_state_snapshot(self, date_key: str, year: int, month: int) -> Dict[str, Any]:
        today = self.today_key()
        conn = self.connect()
        try:
            tasks = [
                dict(r)
                for r in conn.execute(
                    "SELECT id, dateKey, text, isDone, category, syncId FROM tasks WHERE dateKey = ? ORDER BY isDone ASC, orderIndex ASC, id ASC",
                    (date_key,),
                )
            ]
            reminders = [
                dict(r)
                for r in conn.execute(
                    "SELECT id, dateKey, text, time, isDismissed, snoozedUntil, firedAt FROM reminders WHERE dateKey = ? AND isDismissed = 0 ORDER BY time ASC",
                    (date_key,),
                )
            ]
            prod_entries = [
                dict(r)
                for r in conn.execute(
                    "SELECT id, dateKey, title, sanity, score, syncId FROM productivity_entries WHERE dateKey = ? ORDER BY id ASC",
                    (date_key,),
                )
            ]
            streaks_raw = conn.execute("SELECT id, name, score, createdDateKey, syncId FROM streaks ORDER BY id ASC").fetchall()
            streaks = []
            for s in streaks_raw:
                h = conn.execute(
                    "SELECT isChecked FROM streak_history WHERE streakId = ? AND dateKey = ? LIMIT 1",
                    (int(s["id"]), date_key),
                ).fetchone()
                cnt = self.get_streak_count(conn, int(s["id"]), date_key)
                streaks.append({
                    "id": int(s["id"]),
                    "name": s["name"],
                    "score": int(s["score"]),
                    "createdDateKey": s["createdDateKey"],
                    "isChecked": bool(h["isChecked"]) if h else False,
                    "streakCount": cnt,
                })

            # Last 7 days productivity metrics (for panel boxes)
            today_dt = datetime.strptime(today, "%Y-%m-%d").date()
            seven_days = []
            for i in range(7):
                d_key = (today_dt - timedelta(days=i)).strftime("%Y-%m-%d")
                seven_days.append({
                    "dateKey": d_key,
                    "metric": self.calculate_day_metric(conn, d_key, today),
                })

            # Month summary (for calendar cells)
            prefix = f"{year:04d}-{month:02d}-%"
            month_tasks: Dict[str, Dict[str, int]] = {}
            for r in conn.execute(
                "SELECT dateKey, COUNT(*) AS total, SUM(CASE WHEN isDone != 0 THEN 1 ELSE 0 END) AS done FROM tasks WHERE dateKey LIKE ? GROUP BY dateKey",
                (prefix,),
            ):
                month_tasks[r["dateKey"]] = {"total": int(r["total"]), "done": int(r["done"] or 0)}

            month_metrics: Dict[str, float] = {}
            for day in range(1, 32):
                dk = f"{year:04d}-{month:02d}-{day:02d}"
                month_metrics[dk] = self.calculate_day_metric(conn, dk, today)

            all_streaks = [dict(s) for s in streaks_raw]
            all_entries = [
                dict(e)
                for e in conn.execute(
                    "SELECT id, dateKey, title, sanity, score FROM productivity_entries ORDER BY dateKey DESC, id DESC LIMIT 100"
                )
            ]

            return {
                "todayKey": today,
                "selectedDateKey": date_key,
                "tasks": tasks,
                "reminders": reminders,
                "productivityEntries": prod_entries,
                "streaks": streaks,
                "dayMetric": self.calculate_day_metric(conn, date_key, today),
                "sevenDayMetrics": seven_days,
                "monthTasks": month_tasks,
                "monthMetrics": month_metrics,
                "allStreaks": all_streaks,
                "allEntries": all_entries,
                "digest": self.compute_canonical_state_digest(),
            }
        finally:
            conn.close()

    # ── Legacy GNOME Extensions Migration & Unified JSON Import/Export ──

    def migrate_legacy_gnome_extensions_if_empty(self) -> int:
        conn = self.connect()
        try:
            count = (
                conn.execute("SELECT COUNT(*) FROM tasks").fetchone()[0]
                + conn.execute("SELECT COUNT(*) FROM productivity_entries").fetchone()[0]
                + conn.execute("SELECT COUNT(*) FROM streaks").fetchone()[0]
            )
            if count > 0:
                return 0
        finally:
            conn.close()

        data_home = os.environ.get("XDG_DATA_HOME", os.path.expanduser("~/.local/share"))
        taskman_file = os.path.join(data_home, "taskman-utkarsh-brainstorm.github.io", "data.json")
        habit_dir = os.path.join(data_home, "ProductivityTracker")
        habit_data_file = os.path.join(habit_dir, "data.json")
        habit_streaks_file = os.path.join(habit_dir, "streaks.json")

        migrated = 0
        unified: Dict[str, Any] = {}
        if os.path.exists(taskman_file):
            try:
                with open(taskman_file, "r", encoding="utf-8") as f:
                    unified["taskman"] = json.load(f)
            except Exception:
                pass
        if os.path.exists(habit_data_file):
            try:
                with open(habit_data_file, "r", encoding="utf-8") as f:
                    unified["productivity_tracker"] = json.load(f)
            except Exception:
                pass
        if os.path.exists(habit_streaks_file):
            try:
                with open(habit_streaks_file, "r", encoding="utf-8") as f:
                    unified["streaks"] = json.load(f)
            except Exception:
                pass

        if unified:
            migrated = self.import_unified_json(json.dumps(unified))
        return migrated

    def export_unified_json(self) -> str:
        conn = self.connect()
        try:
            taskman: Dict[str, Any] = {}
            for r in conn.execute("SELECT * FROM tasks ORDER BY dateKey ASC, orderIndex ASC, id ASC"):
                taskman.setdefault(r["dateKey"], []).append({
                    "text": r["text"],
                    "done": bool(r["isDone"]),
                    "category": r["category"],
                    "syncId": r["syncId"],
                })
            rems: Dict[str, Any] = {}
            for r in conn.execute("SELECT * FROM reminders ORDER BY dateKey ASC, time ASC"):
                rems.setdefault(r["dateKey"], []).append({
                    "id": r["id"],
                    "text": r["text"],
                    "time": r["time"],
                    "dismissed": bool(r["isDismissed"]),
                    "snoozedUntil": r["snoozedUntil"],
                    "firedAt": r["firedAt"],
                })
            taskman["_reminders"] = rems

            prod: Dict[str, Any] = {}
            for r in conn.execute("SELECT * FROM productivity_entries ORDER BY dateKey ASC, id ASC"):
                prod.setdefault(r["dateKey"], []).append({
                    "title": r["title"],
                    "sanity": int(r["sanity"]),
                    "score": int(r["score"]),
                    "syncId": r["syncId"],
                })

            streaks_arr = []
            for r in conn.execute("SELECT * FROM streaks ORDER BY id ASC"):
                streaks_arr.append({
                    "id": int(r["id"]),
                    "name": r["name"],
                    "score": int(r["score"]),
                    "createdDateKey": r["createdDateKey"],
                    "syncId": r["syncId"],
                })
            hist_obj: Dict[str, Any] = {}
            for r in conn.execute("SELECT * FROM streak_history"):
                hist_obj.setdefault(r["dateKey"], {})[str(r["streakId"])] = bool(r["isChecked"])

            return json.dumps({
                "taskman": taskman,
                "productivity_tracker": prod,
                "streaks": {"streaks": streaks_arr, "history": hist_obj},
            }, indent=2)
        finally:
            conn.close()

    def import_unified_json(self, json_str: str) -> int:
        root = json.loads(json_str)
        now_ms = int(time.time() * 1000)
        imported = 0
        conn = self.connect()
        try:
            conn.execute("BEGIN IMMEDIATE")
            if "taskman" in root:
                tm = root["taskman"]
                for k, v in tm.items():
                    if k == "_reminders" and isinstance(v, dict):
                        for rd, rlist in v.items():
                            for item in rlist:
                                rid = item.get("id") or f"rem_{now_ms}_{random.randint(1000,9999)}"
                                conn.execute(
                                    "INSERT OR REPLACE INTO reminders (id, dateKey, text, time, isDismissed, snoozedUntil, firedAt, scheduledTimestamp, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?)",
                                    (rid, rd, item.get("text", ""), item.get("time", "12:00"), 1 if item.get("dismissed", False) else 0, item.get("snoozedUntil"), item.get("firedAt"), rid, now_ms),
                                )
                                imported += 1
                    elif isinstance(v, list):
                        for idx, item in enumerate(v):
                            txt = item.get("text", "").strip()
                            if txt:
                                sid = item.get("syncId") or str(uuid.uuid4())
                                conn.execute(
                                    "INSERT OR IGNORE INTO tasks (dateKey, text, isDone, createdAt, orderIndex, category, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                                    (k, txt, 1 if item.get("done", False) else 0, now_ms, idx, item.get("category", "General"), sid, now_ms),
                                )
                                imported += 1

            if "productivity_tracker" in root:
                for dk, plist in root["productivity_tracker"].items():
                    if not isinstance(plist, list):
                        continue
                    for item in plist:
                        title = item.get("title", "").strip()
                        if title:
                            sid = item.get("syncId") or str(uuid.uuid4())
                            conn.execute(
                                "INSERT OR IGNORE INTO productivity_entries (dateKey, title, sanity, score, createdAt, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?, ?)",
                                (dk, title, int(item.get("sanity", 3)), int(item.get("score", 1)), now_ms, sid, now_ms),
                            )
                            imported += 1

            if "streaks" in root:
                sobj = root["streaks"]
                for s in sobj.get("streaks", []):
                    sid_pk = int(s.get("id", now_ms))
                    created_dk = s.get("createdDateKey") or datetime.fromtimestamp(sid_pk / 1000.0).strftime("%Y-%m-%d")
                    conn.execute(
                        "INSERT OR IGNORE INTO streaks (id, name, score, createdDateKey, syncId, updatedAt) VALUES (?, ?, ?, ?, ?, ?)",
                        (sid_pk, s.get("name", "Streak"), int(s.get("score", 1)), created_dk, s.get("syncId") or str(uuid.uuid4()), now_ms),
                    )
                    imported += 1
                for dk, hmap in sobj.get("history", {}).items():
                    for sid_str, checked in hmap.items():
                        try:
                            sid_pk = int(sid_str)
                        except ValueError:
                            continue
                        conn.execute(
                            "INSERT OR IGNORE INTO streak_history (streakId, dateKey, isChecked, syncId, updatedAt) VALUES (?, ?, ?, ?, ?)",
                            (sid_pk, dk, 1 if checked else 0, str(uuid.uuid4()), now_ms),
                        )
                        imported += 1

            conn.execute("COMMIT")
            return imported
        except Exception:
            conn.execute("ROLLBACK")
            raise
        finally:
            conn.close()

    def clear_all_data(self) -> None:
        conn = self.connect()
        try:
            conn.execute("BEGIN IMMEDIATE")
            for tbl in ("tasks", "reminders", "productivity_entries", "streaks", "streak_history"):
                conn.execute(f"DELETE FROM {tbl}")
            conn.execute("COMMIT")
        except Exception:
            conn.execute("ROLLBACK")
            raise
        finally:
            conn.close()
