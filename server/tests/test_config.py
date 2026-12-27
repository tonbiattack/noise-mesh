from __future__ import annotations

import json
import sqlite3
from pathlib import Path

import pytest

from noise_mesh.config import Settings, is_loopback_host, validate_bind
from noise_mesh.timeutil import format_utc, parse_utc


def test_parse_utc_accepts_contract_format():
    parsed = parse_utc("2026-12-27T09:00:30Z")
    assert parsed.isoformat() == "2026-12-27T09:00:30+00:00"
    assert parse_utc("2026-12-27T09:00:30.123456Z").microsecond == 123456


@pytest.mark.parametrize(
    "value",
    [
        "2026-12-27T09:00:30+00:00",
        "2026-12-27T09:00:30",
        "2026-12-27 09:00:30Z",
        "2026-12-27T09:00:30.1234567Z",
        "not-a-time",
    ],
)
def test_parse_utc_rejects_non_utc_z_formats(value):
    with pytest.raises(ValueError):
        parse_utc(value)


def test_format_utc_is_fixed_width_and_orders_lexically():
    earlier = format_utc(parse_utc("2026-12-27T09:00:30Z"))
    later = format_utc(parse_utc("2026-12-27T09:00:30.5Z"))
    assert earlier == "2026-12-27T09:00:30.000000Z"
    assert earlier < later


def test_loopback_and_bind_rules(tmp_path):
    assert is_loopback_host("127.0.0.1")
    assert is_loopback_host("localhost")
    assert not is_loopback_host("0.0.0.0")
    assert not is_loopback_host("192.168.1.10")

    # HTTP loopback is allowed.
    validate_bind("127.0.0.1", None, None)

    # LAN bind without TLS is rejected.
    with pytest.raises(ValueError):
        validate_bind("0.0.0.0", None, None)
    with pytest.raises(ValueError):
        validate_bind("192.168.1.10", None, None)

    cert = tmp_path / "cert.pem"
    key = tmp_path / "key.pem"
    cert.write_text("x")
    key.write_text("y")
    validate_bind("0.0.0.0", cert, key)
    with pytest.raises(ValueError):
        validate_bind("0.0.0.0", cert, None)
    with pytest.raises(ValueError):
        validate_bind("127.0.0.1", tmp_path / "missing.pem", key)


def test_default_settings_do_not_embed_secrets_in_repo(tmp_path):
    settings = Settings(db_path=tmp_path / "noise_mesh.db")
    assert len(settings.admin_token) >= 16
    token_file = tmp_path / "admin-token.txt"
    assert token_file.exists()
    assert token_file.read_text(encoding="utf-8").strip() == settings.admin_token
    assert settings.retention_measurements_days == 30
    assert settings.retention_events_days == 90
    assert settings.offline_after_seconds == 180


def test_validate_thresholds_rejects_end_above_start():
    from noise_mesh.config import DEFAULT_THRESHOLDS, validate_thresholds

    validate_thresholds(DEFAULT_THRESHOLDS)
    bad = dict(DEFAULT_THRESHOLDS)
    bad["end_dbfs"] = -20.0
    with pytest.raises(ValueError):
        validate_thresholds(bad)
    with pytest.raises(ValueError):
        validate_thresholds({**DEFAULT_THRESHOLDS, "start_dbfs": 1.0})


def test_sqlite_uses_wal(tmp_path):
    settings = Settings(db_path=tmp_path / "noise_mesh.db", admin_token="admin-token-0123456789")
    from noise_mesh.store import Store

    Store(settings)
    conn = sqlite3.connect(settings.db_path)
    try:
        mode = conn.execute("PRAGMA journal_mode").fetchone()[0]
    finally:
        conn.close()
    assert mode.lower() == "wal"
