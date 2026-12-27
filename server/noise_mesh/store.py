"""SQLite WAL storage for Noise Mesh."""

from __future__ import annotations

import base64
import hashlib
import json
import re
import secrets
import sqlite3
import uuid
from contextlib import contextmanager
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any, Iterator

from .config import (
    DEFAULT_THRESHOLDS,
    Settings,
    utcnow,
    validate_retention_days,
    validate_thresholds,
    validate_timezone,
)
from .timeutil import format_utc, parse_utc

CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
SENSOR_ID_RE = re.compile(r"^[a-z0-9][a-z0-9-]{7,63}$")
TOKEN_PREFIX = "nm_"

SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS sensors (
    sensor_id TEXT PRIMARY KEY,
    display_name TEXT NOT NULL,
    room TEXT NOT NULL,
    app_version TEXT,
    device_model TEXT,
    audio_config TEXT,
    token_hash TEXT NOT NULL UNIQUE,
    thresholds TEXT NOT NULL,
    paired_at TEXT NOT NULL,
    last_seen_at TEXT,
    revoked_at TEXT
);

CREATE TABLE IF NOT EXISTS pairing_codes (
    code TEXT PRIMARY KEY,
    created_at TEXT NOT NULL,
    expires_at TEXT NOT NULL,
    used_at TEXT,
    revoked_at TEXT
);

CREATE TABLE IF NOT EXISTS measurements (
    sensor_id TEXT NOT NULL,
    session_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    captured_at TEXT NOT NULL,
    received_at TEXT NOT NULL,
    duration_ms INTEGER NOT NULL,
    rms_dbfs REAL NOT NULL,
    peak_dbfs REAL NOT NULL,
    quality_flags TEXT NOT NULL,
    PRIMARY KEY (sensor_id, session_id, seq)
);
CREATE INDEX IF NOT EXISTS idx_measurements_time
    ON measurements (captured_at, sensor_id, session_id, seq);

CREATE TABLE IF NOT EXISTS events (
    sensor_id TEXT NOT NULL,
    id TEXT NOT NULL,
    session_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    started_at TEXT NOT NULL,
    ended_at TEXT,
    peak_dbfs REAL NOT NULL,
    threshold_dbfs REAL NOT NULL,
    class_label TEXT,
    confidence REAL,
    quality_flags TEXT NOT NULL,
    received_at TEXT NOT NULL,
    PRIMARY KEY (sensor_id, session_id, seq)
);
CREATE INDEX IF NOT EXISTS idx_events_time
    ON events (started_at, sensor_id, session_id, seq);
CREATE INDEX IF NOT EXISTS idx_events_id
    ON events (sensor_id, id);

CREATE TABLE IF NOT EXISTS heartbeats (
    sensor_id TEXT NOT NULL,
    session_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    captured_at TEXT NOT NULL,
    received_at TEXT NOT NULL,
    battery_pct INTEGER,
    charging INTEGER,
    sampling_state TEXT NOT NULL,
    queue_size INTEGER NOT NULL,
    app_version TEXT NOT NULL,
    PRIMARY KEY (sensor_id, session_id, seq)
);
CREATE INDEX IF NOT EXISTS idx_heartbeats_time
    ON heartbeats (sensor_id, captured_at);

CREATE TABLE IF NOT EXISTS settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    timezone TEXT NOT NULL,
    retention_measurements_days INTEGER NOT NULL,
    retention_events_days INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS tags (
    id TEXT PRIMARY KEY,
    sensor_id TEXT,
    label TEXT NOT NULL,
    note TEXT NOT NULL,
    started_at TEXT NOT NULL,
    ended_at TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_tags_time
    ON tags (started_at, id);
CREATE INDEX IF NOT EXISTS idx_tags_sensor
    ON tags (sensor_id, started_at);
"""


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def _normalize_tag_label(value: Any) -> str:
    if not isinstance(value, str):
        raise ValueError("label must be a string")
    label = value.strip()
    if not label:
        raise ValueError("label must not be empty")
    if len(label) > 100:
        raise ValueError("label must be at most 100 characters")
    return label


def _normalize_tag_note(value: Any) -> str:
    if value is None:
        return ""
    if not isinstance(value, str):
        raise ValueError("note must be a string")
    note = value.strip()
    if len(note) > 1000:
        raise ValueError("note must be at most 1000 characters")
    return note


def _encode_cursor(values: list[Any]) -> str:
    raw = json.dumps(values, separators=(",", ":")).encode("utf-8")
    return base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")


def _decode_cursor(cursor: str) -> list[Any]:
    padded = cursor + "=" * (-len(cursor) % 4)
    try:
        value = json.loads(base64.urlsafe_b64decode(padded.encode("ascii")).decode("utf-8"))
    except (ValueError, UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise ValueError("invalid cursor") from exc
    if not isinstance(value, list):
        raise ValueError("invalid cursor")
    return value


class Store:
    def __init__(self, settings: Settings):
        self.settings = settings
        self.db_path = Path(settings.db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._initialize()

    @contextmanager
    def _connect(self) -> Iterator[sqlite3.Connection]:
        conn = sqlite3.connect(self.db_path, timeout=10.0)
        conn.row_factory = sqlite3.Row
        try:
            conn.execute("PRAGMA journal_mode=WAL")
            conn.execute("PRAGMA foreign_keys=ON")
            yield conn
            conn.commit()
        except Exception:
            conn.rollback()
            raise
        finally:
            conn.close()

    def _initialize(self) -> None:
        with self._connect() as conn:
            conn.executescript(SCHEMA_SQL)
            conn.execute(
                "INSERT OR IGNORE INTO settings (id, timezone, retention_measurements_days, "
                "retention_events_days) VALUES (1, ?, ?, ?)",
                (
                    self.settings.timezone,
                    self.settings.retention_measurements_days,
                    self.settings.retention_events_days,
                ),
            )

    # --- pairing and sensors -------------------------------------------------

    def create_pairing_code(self, ttl_seconds: int | None = None, now: datetime | None = None) -> dict[str, Any]:
        now = now or utcnow()
        ttl = ttl_seconds if ttl_seconds is not None else self.settings.pairing_code_ttl_seconds
        if ttl <= 0:
            raise ValueError("ttl_seconds must be positive")
        expires = now + timedelta(seconds=ttl)
        with self._connect() as conn:
            for _ in range(20):
                code = (
                    "".join(secrets.choice(CODE_ALPHABET) for _ in range(4))
                    + "-"
                    + "".join(secrets.choice(CODE_ALPHABET) for _ in range(4))
                )
                try:
                    conn.execute(
                        "INSERT INTO pairing_codes (code, created_at, expires_at) VALUES (?, ?, ?)",
                        (code, format_utc(now), format_utc(expires)),
                    )
                    return {
                        "version": 1,
                        "code": code,
                        "created_at": format_utc(now),
                        "expires_at": format_utc(expires),
                    }
                except sqlite3.IntegrityError:
                    continue
        raise RuntimeError("failed to allocate a unique pairing code")

    def list_pairing_codes(self, now: datetime | None = None) -> list[dict[str, Any]]:
        now = now or utcnow()
        with self._connect() as conn:
            rows = conn.execute(
                "SELECT code, created_at, expires_at, used_at, revoked_at FROM pairing_codes "
                "WHERE used_at IS NULL AND revoked_at IS NULL AND expires_at > ? "
                "ORDER BY expires_at",
                (format_utc(now),),
            ).fetchall()
        return [dict(row) for row in rows]

    def revoke_pairing_code(self, code: str, now: datetime | None = None) -> str | None:
        now = now or utcnow()
        with self._connect() as conn:
            current = conn.execute(
                "SELECT revoked_at FROM pairing_codes WHERE code = ?", (code,)
            ).fetchone()
            if current is None:
                return None
            if current["revoked_at"] is None:
                conn.execute(
                    "UPDATE pairing_codes SET revoked_at = ? WHERE code = ? AND revoked_at IS NULL",
                    (format_utc(now), code),
                )
                return format_utc(now)
            return current["revoked_at"]

    def pair(self, code: str, payload: dict[str, Any], now: datetime | None = None) -> dict[str, Any]:
        now = now or utcnow()
        with self._connect() as conn:
            conn.execute("BEGIN IMMEDIATE")
            row = conn.execute(
                "SELECT code, expires_at, used_at, revoked_at FROM pairing_codes WHERE code = ?", (code,)
            ).fetchone()
            if row is None or row["used_at"] is not None or row["revoked_at"] is not None:
                raise ValueError("invalid pairing code")
            if parse_utc(row["expires_at"]) <= now:
                raise ValueError("invalid pairing code")

            sensor_id = self._generate_sensor_id(conn)
            token = TOKEN_PREFIX + secrets.token_urlsafe(32)
            validate_thresholds(DEFAULT_THRESHOLDS)
            thresholds = json.dumps(DEFAULT_THRESHOLDS)
            audio_config = payload.get("audio_config")
            display_name = payload.get("display_name") or payload["room"]
            conn.execute(
                "INSERT INTO sensors (sensor_id, display_name, room, app_version, device_model, "
                "audio_config, token_hash, thresholds, paired_at, last_seen_at, revoked_at) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL)",
                (
                    sensor_id,
                    display_name,
                    payload["room"],
                    payload.get("app_version"),
                    payload.get("device_model"),
                    json.dumps(audio_config) if audio_config is not None else None,
                    hash_token(token),
                    thresholds,
                    format_utc(now),
                ),
            )
            updated = conn.execute(
                "UPDATE pairing_codes SET used_at = ? WHERE code = ? AND used_at IS NULL",
                (format_utc(now), code),
            )
            if updated.rowcount != 1:
                raise ValueError("invalid pairing code")
            return {
                "version": 1,
                "sensor_id": sensor_id,
                "token": token,
                "thresholds": json.loads(thresholds),
                "server_time": format_utc(now),
            }

    @staticmethod
    def _generate_sensor_id(conn: sqlite3.Connection) -> str:
        for _ in range(50):
            candidate = f"sensor-{secrets.token_hex(4)}"
            if SENSOR_ID_RE.match(candidate) is None:
                continue
            exists = conn.execute(
                "SELECT 1 FROM sensors WHERE sensor_id = ?", (candidate,)
            ).fetchone()
            if exists is None:
                return candidate
        raise RuntimeError("failed to allocate a unique sensor id")

    def authenticate_sensor(self, token: str) -> sqlite3.Row | None:
        if not token:
            return None
        token_hash = hash_token(token)
        with self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM sensors WHERE token_hash = ?", (token_hash,)
            ).fetchone()
            if row is None:
                return None
            return dict(row)

    def revoke_sensor(self, sensor_id: str, now: datetime | None = None) -> str | None:
        now = now or utcnow()
        with self._connect() as conn:
            row = conn.execute(
                "SELECT revoked_at FROM sensors WHERE sensor_id = ?", (sensor_id,)
            ).fetchone()
            if row is None:
                return None
            if row["revoked_at"] is None:
                stamp = format_utc(now)
                conn.execute(
                    "UPDATE sensors SET revoked_at = ? WHERE sensor_id = ? AND revoked_at IS NULL",
                    (stamp, sensor_id),
                )
                return stamp
            return row["revoked_at"]

    def sensor_row_to_api(self, row: dict[str, Any] | sqlite3.Row, now: datetime) -> dict[str, Any]:
        revoked = row["revoked_at"] is not None
        thresholds = json.loads(row["thresholds"])
        validate_thresholds(thresholds)
        status = "offline"
        if not revoked and row["last_seen_at"] is not None:
            age = (now - parse_utc(row["last_seen_at"])).total_seconds()
            if age <= self.settings.offline_after_seconds:
                status = "online"
        return {
            "sensor_id": row["sensor_id"],
            "display_name": row["display_name"],
            "room": row["room"],
            "app_version": row["app_version"],
            "device_model": row["device_model"],
            "audio_config": json.loads(row["audio_config"]) if row["audio_config"] else None,
            "last_seen_at": row["last_seen_at"],
            "paired_at": row["paired_at"],
            "revoked_at": row["revoked_at"],
            "thresholds": thresholds,
            "status": status,
        }

    def list_sensors(self, now: datetime | None = None) -> list[dict[str, Any]]:
        now = now or utcnow()
        with self._connect() as conn:
            rows = conn.execute("SELECT * FROM sensors ORDER BY paired_at, sensor_id").fetchall()
        return [self.sensor_row_to_api(row, now) for row in rows]

    def update_sensor_thresholds(self, sensor_id: str, thresholds: dict[str, Any]) -> dict[str, Any] | None:
        validate_thresholds(thresholds)
        with self._connect() as conn:
            row = conn.execute(
                "SELECT sensor_id FROM sensors WHERE sensor_id = ?", (sensor_id,)
            ).fetchone()
            if row is None:
                return None
            conn.execute(
                "UPDATE sensors SET thresholds = ? WHERE sensor_id = ?",
                (json.dumps(thresholds), sensor_id),
            )
        return {"version": 1, "sensor_id": sensor_id, "thresholds": thresholds}

    def app_settings(self) -> dict[str, Any]:
        with self._connect() as conn:
            row = conn.execute(
                "SELECT timezone, retention_measurements_days, retention_events_days "
                "FROM settings WHERE id = 1"
            ).fetchone()
        return {
            "timezone": row["timezone"],
            "retention_measurements_days": row["retention_measurements_days"],
            "retention_events_days": row["retention_events_days"],
        }

    def update_app_settings(self, payload: dict[str, Any]) -> dict[str, Any]:
        allowed = {
            "timezone",
            "retention_measurements_days",
            "retention_events_days",
        }
        if not isinstance(payload, dict) or not payload:
            raise ValueError("settings payload must be a non-empty object")
        unknown = set(payload) - allowed
        if unknown:
            raise ValueError(f"unknown settings keys: {', '.join(sorted(unknown))}")
        with self._connect() as conn:
            current = conn.execute(
                "SELECT timezone, retention_measurements_days, retention_events_days "
                "FROM settings WHERE id = 1"
            ).fetchone()
            timezone = payload.get("timezone", current["timezone"])
            measurements = payload.get(
                "retention_measurements_days", current["retention_measurements_days"]
            )
            events = payload.get("retention_events_days", current["retention_events_days"])
            if "timezone" in payload:
                validate_timezone(timezone)
            if "retention_measurements_days" in payload:
                validate_retention_days(measurements, "retention_measurements_days")
            if "retention_events_days" in payload:
                validate_retention_days(events, "retention_events_days")
            conn.execute(
                "UPDATE settings SET timezone = ?, retention_measurements_days = ?, "
                "retention_events_days = ? WHERE id = 1",
                (timezone, measurements, events),
            )
        return {
            "timezone": timezone,
            "retention_measurements_days": measurements,
            "retention_events_days": events,
        }

    # --- ingest --------------------------------------------------------------

    def ingest(
        self,
        sensor_id: str,
        payload: dict[str, Any],
        now: datetime | None = None,
    ) -> dict[str, Any]:
        now = now or utcnow()
        received_at = format_utc(now)
        skew = self.settings.clock_skew_threshold_seconds

        def flagged(flags: list[str], timestamp: str) -> list[str]:
            result = list(dict.fromkeys(flags))
            if abs((parse_utc(timestamp) - now).total_seconds()) > skew:
                if "time_uncertain" not in result:
                    result.append("time_uncertain")
            return result

        accepted_measurements: list[dict[str, Any]] = []
        accepted_events: list[dict[str, Any]] = []
        accepted_heartbeats: list[dict[str, Any]] = []
        newest_heartbeat: str | None = None

        with self._connect() as conn:
            for item in payload.get("measurements", []):
                conn.execute(
                    "INSERT OR IGNORE INTO measurements (sensor_id, session_id, seq, captured_at, "
                    "received_at, duration_ms, rms_dbfs, peak_dbfs, quality_flags) "
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    (
                        sensor_id,
                        item["session_id"],
                        item["seq"],
                        format_utc(parse_utc(item["captured_at"])),
                        received_at,
                        item["duration_ms"],
                        item["rms_dbfs"],
                        item["peak_dbfs"],
                        json.dumps(flagged(item["quality_flags"], item["captured_at"])),
                    ),
                )
                accepted_measurements.append({"session_id": item["session_id"], "seq": item["seq"]})

            for item in payload.get("events", []):
                conn.execute(
                    "INSERT OR IGNORE INTO events (sensor_id, id, session_id, seq, started_at, ended_at, "
                    "peak_dbfs, threshold_dbfs, class_label, confidence, quality_flags, received_at) "
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    (
                        sensor_id,
                        item["id"],
                        item["session_id"],
                        item["seq"],
                        format_utc(parse_utc(item["started_at"])),
                        format_utc(parse_utc(item["ended_at"])) if item.get("ended_at") else None,
                        item["peak_dbfs"],
                        item["threshold_dbfs"],
                        item.get("class_label"),
                        item.get("confidence"),
                        json.dumps(flagged(item["quality_flags"], item["started_at"])),
                        received_at,
                    ),
                )
                accepted_events.append(
                    {"id": item["id"], "session_id": item["session_id"], "seq": item["seq"]}
                )

            for item in payload.get("heartbeats", []):
                cursor = conn.execute(
                    "INSERT OR IGNORE INTO heartbeats (sensor_id, session_id, seq, captured_at, "
                    "received_at, battery_pct, charging, sampling_state, queue_size, app_version) "
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    (
                        sensor_id,
                        item["session_id"],
                        item["seq"],
                        format_utc(parse_utc(item["captured_at"])),
                        received_at,
                        item.get("battery_pct"),
                        None if item.get("charging") is None else int(bool(item["charging"])),
                        item["sampling_state"],
                        item["queue_size"],
                        item["app_version"],
                    ),
                )
                if cursor.rowcount == 1:
                    newest_heartbeat = received_at
                accepted_heartbeats.append({"session_id": item["session_id"], "seq": item["seq"]})

            if newest_heartbeat is not None:
                conn.execute(
                    "UPDATE sensors SET last_seen_at = ? WHERE sensor_id = ?",
                    (newest_heartbeat, sensor_id),
                )
            row = conn.execute(
                "SELECT thresholds FROM sensors WHERE sensor_id = ?", (sensor_id,)
            ).fetchone()
            thresholds = json.loads(row["thresholds"]) if row else dict(DEFAULT_THRESHOLDS)

        return {
            "version": 1,
            "accepted": {
                "measurements": accepted_measurements,
                "events": accepted_events,
                "heartbeats": accepted_heartbeats,
            },
            "server_time": received_at,
            "thresholds": thresholds,
        }

    # --- queries -------------------------------------------------------------

    def _resolve_range(self, from_value: str | None, to_value: str | None) -> tuple[str | None, str | None]:
        start = format_utc(parse_utc(from_value)) if from_value else None
        end = format_utc(parse_utc(to_value)) if to_value else None
        if start and end and start > end:
            raise ValueError("from must not be after to")
        return start, end

    def query_measurements(
        self,
        *,
        sensor_id: str | None = None,
        from_value: str | None = None,
        to_value: str | None = None,
        cursor: str | None = None,
        limit: int = 100,
    ) -> tuple[list[dict[str, Any]], str | None]:
        start, end = self._resolve_range(from_value, to_value)
        where: list[str] = []
        params: list[Any] = []
        if sensor_id:
            where.append("sensor_id = ?")
            params.append(sensor_id)
        if start:
            where.append("captured_at >= ?")
            params.append(start)
        if end:
            where.append("captured_at < ?")
            params.append(end)
        if cursor:
            values = _decode_cursor(cursor)
            if len(values) != 4:
                raise ValueError("invalid cursor")
            where.append("(captured_at, sensor_id, session_id, seq) > (?, ?, ?, ?)")
            params.extend(values)
        sql = "SELECT * FROM measurements"
        if where:
            sql += " WHERE " + " AND ".join(where)
        sql += " ORDER BY captured_at, sensor_id, session_id, seq LIMIT ?"
        params.append(limit + 1)
        with self._connect() as conn:
            rows = conn.execute(sql, params).fetchall()
        has_more = len(rows) > limit
        rows = rows[:limit]
        items = [
            {
                "sensor_id": row["sensor_id"],
                "session_id": row["session_id"],
                "seq": row["seq"],
                "captured_at": row["captured_at"],
                "received_at": row["received_at"],
                "duration_ms": row["duration_ms"],
                "rms_dbfs": row["rms_dbfs"],
                "peak_dbfs": row["peak_dbfs"],
                "quality_flags": json.loads(row["quality_flags"]),
            }
            for row in rows
        ]
        next_cursor = None
        if has_more and rows:
            last = rows[-1]
            next_cursor = _encode_cursor(
                [last["captured_at"], last["sensor_id"], last["session_id"], last["seq"]]
            )
        return items, next_cursor

    def query_events(
        self,
        *,
        sensor_id: str | None = None,
        from_value: str | None = None,
        to_value: str | None = None,
        cursor: str | None = None,
        limit: int = 100,
    ) -> tuple[list[dict[str, Any]], str | None]:
        start, end = self._resolve_range(from_value, to_value)
        where: list[str] = []
        params: list[Any] = []
        if sensor_id:
            where.append("sensor_id = ?")
            params.append(sensor_id)
        if start:
            where.append("started_at >= ?")
            params.append(start)
        if end:
            where.append("started_at < ?")
            params.append(end)
        if cursor:
            values = _decode_cursor(cursor)
            if len(values) != 4:
                raise ValueError("invalid cursor")
            where.append("(started_at, sensor_id, session_id, seq) > (?, ?, ?, ?)")
            params.extend(values)
        sql = "SELECT * FROM events"
        if where:
            sql += " WHERE " + " AND ".join(where)
        sql += " ORDER BY started_at, sensor_id, session_id, seq LIMIT ?"
        params.append(limit + 1)
        with self._connect() as conn:
            rows = conn.execute(sql, params).fetchall()
        has_more = len(rows) > limit
        rows = rows[:limit]
        items = []
        for row in rows:
            item: dict[str, Any] = {
                "sensor_id": row["sensor_id"],
                "id": row["id"],
                "session_id": row["session_id"],
                "seq": row["seq"],
                "started_at": row["started_at"],
                "ended_at": row["ended_at"],
                "peak_dbfs": row["peak_dbfs"],
                "threshold_dbfs": row["threshold_dbfs"],
                "quality_flags": json.loads(row["quality_flags"]),
                "received_at": row["received_at"],
            }
            if row["class_label"] is not None:
                item["class_label"] = row["class_label"]
            if row["confidence"] is not None:
                item["confidence"] = row["confidence"]
            items.append(item)
        next_cursor = None
        if has_more and rows:
            last = rows[-1]
            next_cursor = _encode_cursor(
                [last["started_at"], last["sensor_id"], last["session_id"], last["seq"]]
            )
        return items, next_cursor

    # --- manual tags ---------------------------------------------------------

    def _tag_row_to_api(self, row: sqlite3.Row) -> dict[str, Any]:
        return {
            "id": row["id"],
            "sensor_id": row["sensor_id"],
            "label": row["label"],
            "note": row["note"],
            "started_at": row["started_at"],
            "ended_at": row["ended_at"],
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
        }

    def create_tag(self, payload: dict[str, Any], now: datetime | None = None) -> dict[str, Any]:
        now = now or utcnow()
        if not isinstance(payload, dict):
            raise ValueError("tag payload must be an object")
        label = _normalize_tag_label(payload.get("label"))
        note = _normalize_tag_note(payload.get("note"))
        if "started_at" not in payload:
            raise ValueError("started_at is required")
        started_at = format_utc(parse_utc(payload["started_at"]))
        ended_at = None
        if payload.get("ended_at"):
            ended_at = format_utc(parse_utc(payload["ended_at"]))
            if ended_at < started_at:
                raise ValueError("ended_at must not be before started_at")
        sensor_id = payload.get("sensor_id")
        if sensor_id is not None and (not isinstance(sensor_id, str) or not sensor_id):
            raise ValueError("sensor_id must not be empty")
        with self._connect() as conn:
            if sensor_id is not None and (
                conn.execute("SELECT 1 FROM sensors WHERE sensor_id = ?", (sensor_id,)).fetchone()
                is None
            ):
                raise ValueError("unknown sensor_id")
            tag_id = str(uuid.uuid4())
            created_at = format_utc(now)
            conn.execute(
                "INSERT INTO tags (id, sensor_id, label, note, started_at, ended_at, created_at, updated_at)"
                " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                (tag_id, sensor_id, label, note, started_at, ended_at, created_at, created_at),
            )
            row = conn.execute("SELECT * FROM tags WHERE id = ?", (tag_id,)).fetchone()
        return self._tag_row_to_api(row)

    def update_tag(
        self, tag_id: str, payload: dict[str, Any], now: datetime | None = None
    ) -> dict[str, Any] | None:
        now = now or utcnow()
        if not isinstance(payload, dict):
            raise ValueError("tag payload must be an object")
        with self._connect() as conn:
            row = conn.execute("SELECT * FROM tags WHERE id = ?", (tag_id,)).fetchone()
            if row is None:
                return None
            label = row["label"]
            note = row["note"]
            started_at = row["started_at"]
            ended_at = row["ended_at"]
            sensor_id = row["sensor_id"]
            if "label" in payload:
                label = _normalize_tag_label(payload["label"])
            if "note" in payload:
                note = _normalize_tag_note(payload["note"])
            if "started_at" in payload:
                started_at = format_utc(parse_utc(payload["started_at"]))
            if "ended_at" in payload:
                ended_at = (
                    format_utc(parse_utc(payload["ended_at"])) if payload["ended_at"] else None
                )
            if "sensor_id" in payload:
                sensor_id = payload["sensor_id"]
                if sensor_id is not None and (
                    not isinstance(sensor_id, str) or not sensor_id
                ):
                    raise ValueError("sensor_id must not be empty")
                if sensor_id is not None and (
                    conn.execute(
                        "SELECT 1 FROM sensors WHERE sensor_id = ?", (sensor_id,)
                    ).fetchone()
                    is None
                ):
                    raise ValueError("unknown sensor_id")
            if ended_at is not None and ended_at < started_at:
                raise ValueError("ended_at must not be before started_at")
            conn.execute(
                "UPDATE tags SET sensor_id = ?, label = ?, note = ?, started_at = ?,"
                " ended_at = ?, updated_at = ? WHERE id = ?",
                (sensor_id, label, note, started_at, ended_at, format_utc(now), tag_id),
            )
            row = conn.execute("SELECT * FROM tags WHERE id = ?", (tag_id,)).fetchone()
        return self._tag_row_to_api(row)

    def delete_tag(self, tag_id: str) -> bool:
        with self._connect() as conn:
            cursor = conn.execute("DELETE FROM tags WHERE id = ?", (tag_id,))
            return cursor.rowcount > 0

    def query_tags(
        self,
        *,
        sensor_id: str | None = None,
        from_value: str | None = None,
        to_value: str | None = None,
        cursor: str | None = None,
        limit: int = 100,
    ) -> tuple[list[dict[str, Any]], str | None]:
        start, end = self._resolve_range(from_value, to_value)
        where: list[str] = []
        params: list[Any] = []
        if sensor_id:
            where.append("sensor_id = ?")
            params.append(sensor_id)
        if start:
            where.append(
                "((ended_at IS NULL AND started_at >= ?) OR (ended_at IS NOT NULL AND ended_at >= ?))"
            )
            params.extend([start, start])
        if end:
            where.append("started_at < ?")
            params.append(end)
        if cursor:
            values = _decode_cursor(cursor)
            if len(values) != 2:
                raise ValueError("invalid cursor")
            where.append("(started_at, id) > (?, ?)")
            params.extend(values)
        sql = "SELECT * FROM tags"
        if where:
            sql += " WHERE " + " AND ".join(where)
        sql += " ORDER BY started_at, id LIMIT ?"
        params.append(limit + 1)
        with self._connect() as conn:
            rows = conn.execute(sql, params).fetchall()
        has_more = len(rows) > limit
        rows = rows[:limit]
        items = [self._tag_row_to_api(row) for row in rows]
        next_cursor = None
        if has_more and rows:
            last = rows[-1]
            next_cursor = _encode_cursor([last["started_at"], last["id"]])
        return items, next_cursor

    def summary(self, now: datetime | None = None) -> dict[str, Any]:
        now = now or utcnow()
        sensors = self.list_sensors(now)
        items: list[dict[str, Any]] = []
        with self._connect() as conn:
            for sensor in sensors:
                sid = sensor["sensor_id"]
                measurement_count = conn.execute(
                    "SELECT COUNT(*) AS c FROM measurements WHERE sensor_id = ?", (sid,)
                ).fetchone()["c"]
                event_count = conn.execute(
                    "SELECT COUNT(*) AS c FROM events WHERE sensor_id = ?", (sid,)
                ).fetchone()["c"]
                latest_measurement_row = conn.execute(
                    "SELECT * FROM measurements WHERE sensor_id = ? "
                    "ORDER BY captured_at DESC, session_id DESC, seq DESC LIMIT 1",
                    (sid,),
                ).fetchone()
                latest_event_row = conn.execute(
                    "SELECT * FROM events WHERE sensor_id = ? "
                    "ORDER BY started_at DESC, session_id DESC, seq DESC LIMIT 1",
                    (sid,),
                ).fetchone()
                latest_measurement = None
                if latest_measurement_row is not None:
                    latest_measurement = {
                        "sensor_id": latest_measurement_row["sensor_id"],
                        "session_id": latest_measurement_row["session_id"],
                        "seq": latest_measurement_row["seq"],
                        "captured_at": latest_measurement_row["captured_at"],
                        "duration_ms": latest_measurement_row["duration_ms"],
                        "rms_dbfs": latest_measurement_row["rms_dbfs"],
                        "peak_dbfs": latest_measurement_row["peak_dbfs"],
                        "quality_flags": json.loads(latest_measurement_row["quality_flags"]),
                    }
                latest_event = None
                if latest_event_row is not None:
                    latest_event = {
                        "sensor_id": latest_event_row["sensor_id"],
                        "id": latest_event_row["id"],
                        "session_id": latest_event_row["session_id"],
                        "seq": latest_event_row["seq"],
                        "started_at": latest_event_row["started_at"],
                        "ended_at": latest_event_row["ended_at"],
                        "peak_dbfs": latest_event_row["peak_dbfs"],
                        "threshold_dbfs": latest_event_row["threshold_dbfs"],
                        "quality_flags": json.loads(latest_event_row["quality_flags"]),
                    }
                items.append(
                    {
                        "sensor_id": sid,
                        "display_name": sensor["display_name"],
                        "room": sensor["room"],
                        "status": sensor["status"],
                        "last_seen_at": sensor["last_seen_at"],
                        "revoked_at": sensor["revoked_at"],
                        "measurement_count": measurement_count,
                        "event_count": event_count,
                        "latest_measurement": latest_measurement,
                        "latest_event": latest_event,
                    }
                )
        return {"version": 1, "server_time": format_utc(now), "sensors": items}

    # --- retention -----------------------------------------------------------

    def cleanup_expired(self, now: datetime | None = None) -> dict[str, int]:
        now = now or utcnow()
        app_settings = self.app_settings()
        measurement_cutoff = format_utc(
            now - timedelta(days=app_settings["retention_measurements_days"])
        )
        event_cutoff = format_utc(now - timedelta(days=app_settings["retention_events_days"]))
        with self._connect() as conn:
            deleted_measurements = conn.execute(
                "DELETE FROM measurements WHERE captured_at < ?", (measurement_cutoff,)
            ).rowcount
            deleted_events = conn.execute(
                "DELETE FROM events WHERE started_at < ?", (event_cutoff,)
            ).rowcount
        return {
            "version": 1,
            "deleted_measurements": int(deleted_measurements),
            "deleted_events": int(deleted_events),
        }
