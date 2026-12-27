"""UTC timestamp helpers shared by API and storage."""

from __future__ import annotations

import re
from datetime import datetime, timezone

TIMESTAMP_PATTERN = re.compile(
    r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,6})?Z$"
)


def parse_utc(value: str) -> datetime:
    if not isinstance(value, str) or not TIMESTAMP_PATTERN.match(value):
        raise ValueError("timestamp must be UTC ISO 8601 ending with Z")
    try:
        parsed = datetime.fromisoformat(value[:-1] + "+00:00")
    except ValueError as exc:
        raise ValueError(f"invalid timestamp: {value}") from exc
    if parsed.tzinfo is None:
        raise ValueError("timestamp must be timezone-aware UTC")
    return parsed.astimezone(timezone.utc)


def format_utc(value: datetime) -> str:
    """Canonical storage/API timestamp: always six fractional digits and trailing Z.

    Fixed width keeps lexical and chronological order identical in SQLite comparisons.
    """
    utc = value.astimezone(timezone.utc)
    return utc.strftime("%Y-%m-%dT%H:%M:%S.%fZ")
