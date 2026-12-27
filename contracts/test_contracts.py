"""Tests for Noise Mesh contract schemas and fixtures (run with pytest)."""

from __future__ import annotations

import pytest

from contracts import FIXTURE_DIR, load_fixture, validate_fixture

VALID_CASES = [
    ("valid/pair-request.json", "pair-request.schema.json", None),
    ("valid/pair-response.json", "pair-response.schema.json", None),
    ("valid/ingest-request.json", "ingest-request.schema.json", None),
    ("valid/ingest-response.json", "ingest-response.schema.json", None),
    ("valid/measurement.json", None, "#/$defs/measurement"),
    ("valid/event.json", None, "#/$defs/event"),
    ("valid/heartbeat.json", None, "#/$defs/heartbeat"),
]

INVALID_CASES = [
    ("invalid/pair-request-bad-code.json", "pair-request.schema.json", None),
    ("invalid/pair-response-extra-field.json", "pair-response.schema.json", None),
    ("invalid/measurement-non-utc-timestamp.json", None, "#/$defs/measurement"),
    ("invalid/measurement-dbfs-positive.json", None, "#/$defs/measurement"),
    ("invalid/measurement-bad-quality-flag.json", None, "#/$defs/measurement"),
    ("invalid/measurement-extra-field.json", None, "#/$defs/measurement"),
    ("invalid/event-bad-uuid.json", None, "#/$defs/event"),
    ("invalid/heartbeat-bad-sampling-state.json", None, "#/$defs/heartbeat"),
    ("invalid/ingest-request-empty-batch.json", "ingest-request.schema.json", None),
]

# Rules JSON Schema cannot express (enforced by server/ and checked here as a contract rule).
RULE_INVALID_FILES = ["invalid/ingest-request-sensor-mismatch.json"]


def test_every_fixture_is_mapped():
    valid_files = {f"valid/{p.name}" for p in (FIXTURE_DIR / "valid").glob("*.json")}
    invalid_files = {f"invalid/{p.name}" for p in (FIXTURE_DIR / "invalid").glob("*.json")}
    assert valid_files == {case[0] for case in VALID_CASES}
    assert invalid_files == {case[0] for case in INVALID_CASES} | set(RULE_INVALID_FILES)


@pytest.mark.parametrize("relative_path,schema_file,ref", VALID_CASES)
def test_valid_fixture_passes(relative_path, schema_file, ref):
    errors = validate_fixture(relative_path, schema_file, ref)
    assert errors == [], f"{relative_path}: {errors}"


@pytest.mark.parametrize("relative_path,schema_file,ref", INVALID_CASES)
def test_invalid_fixture_fails(relative_path, schema_file, ref):
    errors = validate_fixture(relative_path, schema_file, ref)
    assert errors != [], f"{relative_path} unexpectedly validated"


@pytest.mark.parametrize("relative_path", RULE_INVALID_FILES)
def test_rule_invalid_fixture_is_schema_valid_but_rule_invalid(relative_path):
    """The JSON is schema-valid; the batch-level sensor_id mismatch is rejected by the server."""
    assert validate_fixture(relative_path, "ingest-request.schema.json") == []
    body = load_fixture(relative_path)
    mismatched = [
        item["sensor_id"]
        for item in body.get("measurements", []) + body.get("events", []) + body.get("heartbeats", [])
        if item["sensor_id"] != body["sensor_id"]
    ]
    assert mismatched, f"{relative_path} does not actually mismatch sensor_id"
