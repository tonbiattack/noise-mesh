"""Server configuration and bind/TLS checks."""

from __future__ import annotations

import ipaddress
import os
import secrets
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Callable
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

DEFAULT_THRESHOLDS = {
    "start_dbfs": -30.0,
    "end_dbfs": -36.0,
    "start_hold_ms": 200,
    "end_hold_ms": 1000,
    "merge_gap_ms": 500,
    "cooldown_ms": 2000,
}

def utcnow() -> datetime:
    return datetime.now(timezone.utc)


def default_data_dir() -> Path:
    override = os.environ.get("NOISE_MESH_DATA_DIR")
    if override:
        return Path(override)
    if os.name == "nt":
        base = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        return Path(base) / "NoiseMesh"
    base = os.environ.get("XDG_DATA_HOME") or str(Path.home() / ".local" / "share")
    return Path(base) / "noise-mesh"


def _resolve_admin_token(data_dir: Path) -> str:
    env_token = os.environ.get("NOISE_MESH_ADMIN_TOKEN")
    if env_token:
        if len(env_token) < 16:
            raise ValueError("NOISE_MESH_ADMIN_TOKEN must be at least 16 characters")
        return env_token
    token_file = data_dir / "admin-token.txt"
    if token_file.exists():
        token = token_file.read_text(encoding="utf-8").strip()
        if len(token) >= 16:
            return token
    data_dir.mkdir(parents=True, exist_ok=True)
    token = secrets.token_urlsafe(32)
    token_file.write_text(token + "\n", encoding="utf-8")
    try:
        os.chmod(token_file, 0o600)
    except OSError:
        pass
    return token


@dataclass
class Settings:
    db_path: Path = field(default_factory=lambda: default_data_dir() / "noise_mesh.db")
    admin_token: str = ""
    contracts_dir: Path | None = None
    retention_measurements_days: int = 30
    retention_events_days: int = 90
    timezone: str = "Asia/Tokyo"
    web_dir: Path | None = None
    offline_after_seconds: int = 180
    clock_skew_threshold_seconds: int = 300
    rate_limit_per_minute: int = 120
    rate_limit_window_seconds: int = 60
    max_body_bytes: int = 1024 * 1024
    max_batch_items: int = 300
    pairing_code_ttl_seconds: int = 600
    now: Callable[[], datetime] = utcnow

    def __post_init__(self) -> None:
        self.db_path = Path(self.db_path)
        if not self.admin_token:
            self.admin_token = _resolve_admin_token(self.db_path.parent)
        if self.contracts_dir is not None:
            self.contracts_dir = Path(self.contracts_dir)
        if self.web_dir is not None:
            self.web_dir = Path(self.web_dir)
        validate_timezone(self.timezone)
        validate_retention_days(self.retention_measurements_days, "retention_measurements_days")
        validate_retention_days(self.retention_events_days, "retention_events_days")


def is_loopback_host(host: str) -> bool:
    value = host.strip().lower()
    if value == "localhost":
        return True
    try:
        return ipaddress.ip_address(value.strip("[]")).is_loopback
    except ValueError:
        return False


def validate_bind(host: str, ssl_certfile: str | Path | None, ssl_keyfile: str | Path | None) -> None:
    """HTTP is only allowed for loopback. Non-loopback binds require both TLS files."""
    has_cert = bool(ssl_certfile)
    has_key = bool(ssl_keyfile)
    if has_cert != has_key:
        raise ValueError("both ssl_certfile and ssl_keyfile are required for TLS")
    if not is_loopback_host(host) and not (has_cert and has_key):
        raise ValueError("non-loopback bind requires TLS certificate and key")
    for source in (ssl_certfile, ssl_keyfile):
        if source and not Path(source).is_file():
            raise ValueError(f"TLS file not found: {source}")


THRESHOLD_KEYS = (
    "start_dbfs",
    "end_dbfs",
    "start_hold_ms",
    "end_hold_ms",
    "merge_gap_ms",
    "cooldown_ms",
)


def validate_timezone(value: str) -> str:
    """Accept only IANA timezone names (used for display settings, never for storage)."""
    if not isinstance(value, str) or not value.strip():
        raise ValueError("timezone must be a non-empty IANA name")
    try:
        ZoneInfo(value)
    except (ZoneInfoNotFoundError, ValueError, KeyError) as exc:
        raise ValueError(f"unknown timezone: {value}") from exc
    return value


def validate_retention_days(value: Any, name: str) -> int:
    if not isinstance(value, int) or isinstance(value, bool) or value < 1 or value > 3650:
        raise ValueError(f"{name} must be an integer between 1 and 3650")
    return value


def validate_thresholds(thresholds: dict) -> None:
    """Enforce server-side threshold rules that JSON Schema cannot express."""
    if not isinstance(thresholds, dict) or set(thresholds) != set(THRESHOLD_KEYS):
        raise ValueError("thresholds must contain exactly the expected keys")
    for key in ("start_dbfs", "end_dbfs"):
        value = thresholds[key]
        if not isinstance(value, (int, float)) or isinstance(value, bool):
            raise ValueError(f"{key} must be a number")
        if not (-160 <= value <= 0):
            raise ValueError("threshold dBFS values must be between -160 and 0")
    for key, maximum in (
        ("start_hold_ms", 60000),
        ("end_hold_ms", 600000),
        ("merge_gap_ms", 600000),
        ("cooldown_ms", 600000),
    ):
        value = thresholds[key]
        if not isinstance(value, int) or isinstance(value, bool):
            raise ValueError(f"{key} must be an integer")
        if not (0 <= value <= maximum):
            raise ValueError(f"{key} must be between 0 and {maximum}")
    if thresholds["end_dbfs"] > thresholds["start_dbfs"]:
        raise ValueError("end_dbfs must be <= start_dbfs")
