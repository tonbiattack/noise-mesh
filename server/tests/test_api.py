from __future__ import annotations

import json
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from noise_mesh.app import create_app
from noise_mesh.config import Settings

FIXTURE_DIR = Path(__file__).resolve().parents[2] / "contracts" / "fixtures"


def load_fixture(relative_path: str):
    return json.loads((FIXTURE_DIR / relative_path).read_text(encoding="utf-8"))

ADMIN = "admin-token-0123456789"


class Clock:
    def __init__(self, start: datetime) -> None:
        self.current = start

    def __call__(self) -> datetime:
        return self.current

    def advance(self, **kwargs) -> None:
        self.current = self.current + timedelta(**kwargs)


@pytest.fixture()
def clock() -> Clock:
    return Clock(datetime(2026, 12, 27, 9, 0, 31, tzinfo=timezone.utc))


@pytest.fixture()
def settings(tmp_path: Path, clock: Clock) -> Settings:
    return Settings(db_path=tmp_path / "noise_mesh.db", admin_token=ADMIN, now=clock)


@pytest.fixture()
def client(settings: Settings) -> TestClient:
    return TestClient(create_app(settings), base_url="https://testserver")


def admin_headers() -> dict[str, str]:
    return {"Authorization": f"Bearer {ADMIN}"}


def make_code(client: TestClient, ttl_seconds: int | None = None) -> dict:
    body = {} if ttl_seconds is None else {"ttl_seconds": ttl_seconds}
    response = client.post("/api/v1/admin/pairing-codes", json=body, headers=admin_headers())
    assert response.status_code == 200, response.text
    return response.json()


def pair_sensor(client: TestClient, room: str = "Bedroom", code: str | None = None) -> dict:
    if code is None:
        code = make_code(client)["code"]
    payload = load_fixture("valid/pair-request.json")
    payload["code"] = code
    payload["room"] = room
    response = client.post("/api/v1/pair", json=payload)
    assert response.status_code == 200, response.text
    return response.json()


def ingest_payload(sensor_id: str, fixture: str = "valid/ingest-request.json") -> dict:
    payload = load_fixture(fixture)
    payload["sensor_id"] = sensor_id
    for key in ("measurements", "events", "heartbeats"):
        for item in payload.get(key, []):
            item["sensor_id"] = sensor_id
    return payload


def sensor_headers(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


def test_pairing_code_is_one_time_and_expires(client: TestClient, clock: Clock):
    code = make_code(client, ttl_seconds=60)["code"]

    first = pair_sensor(client, code=code)
    assert first["sensor_id"].startswith("sensor-")
    assert first["token"].startswith("nm_")
    assert len(first["token"]) >= 32
    assert first["thresholds"]["start_dbfs"] == -30.0
    assert first["server_time"].endswith("Z")

    # Reuse fails.
    payload = load_fixture("valid/pair-request.json")
    payload["code"] = code
    assert client.post("/api/v1/pair", json=payload).status_code == 400

    # Expiry fails.
    expiring = make_code(client, ttl_seconds=60)["code"]
    clock.advance(seconds=61)
    payload["code"] = expiring
    assert client.post("/api/v1/pair", json=payload).status_code == 400


def test_revoked_pairing_code_is_rejected(client: TestClient):
    code = make_code(client)["code"]
    revoke = client.delete(f"/api/v1/admin/pairing-codes/{code}", headers=admin_headers())
    assert revoke.status_code == 200
    payload = load_fixture("valid/pair-request.json")
    payload["code"] = code
    assert client.post("/api/v1/pair", json=payload).status_code == 400
    listed = client.get("/api/v1/admin/pairing-codes", headers=admin_headers()).json()
    assert all(item["code"] != code for item in listed["codes"])


def test_pairing_admin_token_is_required(client: TestClient):
    assert client.post("/api/v1/admin/pairing-codes", json={}).status_code == 401
    assert client.post("/api/v1/admin/pairing-codes", json={}, headers={"Authorization": "Bearer wrong"}).status_code == 401
    assert client.get("/api/v1/sensors").status_code == 401
    assert client.get("/api/v1/sensors", headers={"Authorization": f"Bearer {ADMIN}"}).status_code == 200


def test_pair_token_is_never_stored_in_plaintext(client: TestClient, settings: Settings):
    paired = pair_sensor(client)
    import sqlite3

    conn = sqlite3.connect(settings.db_path)
    try:
        rows = conn.execute("SELECT token_hash FROM sensors").fetchall()
    finally:
        conn.close()
    assert rows and all(paired["token"] != row[0] for row in rows)
    assert all(len(row[0]) == 64 for row in rows)


def test_normal_ingest_query_filter_pagination(client: TestClient, clock: Clock):
    sensor = pair_sensor(client)
    second = pair_sensor(client, room="Living")
    payload = ingest_payload(sensor["sensor_id"])

    response = client.post("/api/v1/ingest", json=payload, headers=sensor_headers(sensor["token"]))
    assert response.status_code == 200, response.text
    result = response.json()
    assert result["version"] == 1
    assert len(result["accepted"]["measurements"]) == 3
    assert len(result["accepted"]["events"]) == 2
    assert len(result["accepted"]["heartbeats"]) == 1
    assert result["server_time"].endswith("Z")

    measurements = client.get("/api/v1/measurements?limit=2", headers=admin_headers()).json()
    assert len(measurements["measurements"]) == 2
    assert measurements["next_cursor"]
    page2 = client.get(
        f"/api/v1/measurements?limit=2&cursor={measurements['next_cursor']}",
        headers=admin_headers(),
    ).json()
    assert len(page2["measurements"]) == 1
    assert page2["next_cursor"] is None

    # Filter by sensor and half-open window.
    filtered = client.get(
        f"/api/v1/measurements?sensor_id={sensor['sensor_id']}&"
        "from=2026-12-27T09:00:01Z&to=2026-12-27T09:00:02Z",
        headers=admin_headers(),
    ).json()
    assert [item["seq"] for item in filtered["measurements"]] == [1]

    # Sensor with no data still listed, no cross-sensor leakage.
    other = client.get(
        f"/api/v1/measurements?sensor_id={second['sensor_id']}", headers=admin_headers()
    ).json()
    assert other["measurements"] == []
    events = client.get("/api/v1/events", headers=admin_headers()).json()
    assert len(events["events"]) == 2
    assert events["events"][0]["started_at"].endswith("Z")

    # Invalid query parameters.
    assert client.get("/api/v1/measurements?from=bogus", headers=admin_headers()).status_code == 400
    assert client.get("/api/v1/measurements?limit=0", headers=admin_headers()).status_code == 400
    assert (
        client.get(
            "/api/v1/measurements?from=2026-12-27T09:00:05Z&to=2026-12-27T09:00:00Z",
            headers=admin_headers(),
        ).status_code
        == 400
    )
    assert client.get("/api/v1/measurements?cursor=bogus", headers=admin_headers()).status_code == 400


def test_retry_is_idempotent(client: TestClient, settings: Settings):
    sensor = pair_sensor(client)
    payload = ingest_payload(sensor["sensor_id"])
    headers = sensor_headers(sensor["token"])

    first = client.post("/api/v1/ingest", json=payload, headers=headers)
    retry = client.post("/api/v1/ingest", json=payload, headers=headers)
    assert first.status_code == 200
    assert retry.status_code == 200
    assert first.json()["accepted"]["measurements"] == retry.json()["accepted"]["measurements"]
    assert first.json()["accepted"]["events"] == retry.json()["accepted"]["events"]

    measurements = client.get("/api/v1/measurements", headers=admin_headers()).json()
    assert len(measurements["measurements"]) == 3
    events = client.get("/api/v1/events", headers=admin_headers()).json()
    assert len(events["events"]) == 2


def test_sensor_id_spoofing_is_rejected(client: TestClient):
    sensor = pair_sensor(client)
    other = pair_sensor(client, room="Kitchen")
    headers = sensor_headers(sensor["token"])

    # Top-level mismatch.
    payload = ingest_payload(other["sensor_id"])
    assert client.post("/api/v1/ingest", json=payload, headers=headers).status_code == 403

    # Item-level mismatch with matching top-level.
    payload = ingest_payload(sensor["sensor_id"])
    payload["measurements"][0]["sensor_id"] = other["sensor_id"]
    assert client.post("/api/v1/ingest", json=payload, headers=headers).status_code == 403

    # Nothing was stored.
    assert client.get("/api/v1/measurements", headers=admin_headers()).json()["measurements"] == []


def test_invalid_and_revoked_credentials(client: TestClient):
    sensor = pair_sensor(client)
    headers = sensor_headers(sensor["token"])

    assert client.post("/api/v1/ingest", json=ingest_payload(sensor["sensor_id"])).status_code == 401
    assert (
        client.post(
            "/api/v1/ingest",
            json=ingest_payload(sensor["sensor_id"]),
            headers=sensor_headers("nm_wrong_token_0000000000000000000000000000"),
        ).status_code
        == 401
    )

    # Admin token is not a sensor token, and the sensor token is not an admin token.
    assert client.get("/api/v1/sensors", headers=headers).status_code == 401
    assert (
        client.post(
            "/api/v1/admin/pairing-codes",
            json={},
            headers=headers,
        ).status_code
        == 401
    )

    revoke = client.post(
        f"/api/v1/admin/sensors/{sensor['sensor_id']}/revoke", headers=admin_headers()
    )
    assert revoke.status_code == 200
    assert (
        client.post(
            "/api/v1/ingest", json=ingest_payload(sensor["sensor_id"]), headers=headers
        ).status_code
        == 403
    )
    sensors = client.get("/api/v1/sensors", headers=admin_headers()).json()["sensors"]
    assert sensors[0]["revoked_at"] is not None
    assert sensors[0]["status"] == "offline"
    # Revoking again is idempotent.
    again = client.post(
        f"/api/v1/admin/sensors/{sensor['sensor_id']}/revoke", headers=admin_headers()
    )
    assert again.status_code == 200
    assert client.post("/api/v1/admin/sensors/nope/revoke", headers=admin_headers()).status_code == 404


@pytest.mark.parametrize("fixture_name", [
    "invalid/measurement-extra-field.json",
])
def test_schema_errors_are_rejected(client: TestClient, fixture_name: str):
    sensor = pair_sensor(client)
    payload = ingest_payload(sensor["sensor_id"])
    bad_item = load_fixture(fixture_name)
    bad_item["sensor_id"] = sensor["sensor_id"]
    payload["measurements"].append(bad_item)
    response = client.post(
        "/api/v1/ingest", json=payload, headers=sensor_headers(sensor["token"])
    )
    assert response.status_code == 400
    assert "schema_errors" in response.json()["detail"]


def test_batch_limits(client: TestClient):
    sensor = pair_sensor(client)
    headers = sensor_headers(sensor["token"])

    # Combined measurements + events + heartbeats > 300.
    payload = ingest_payload(sensor["sensor_id"])
    item = payload["measurements"][0]
    payload["measurements"] = [
        {**item, "seq": index, "captured_at": "2026-12-27T09:00:00Z"} for index in range(301)
    ]
    payload.pop("events")
    payload.pop("heartbeats")
    assert client.post("/api/v1/ingest", json=payload, headers=headers).status_code == 400

    # Body > 1 MiB.
    big = ingest_payload(sensor["sensor_id"])
    big["measurements"][0]["quality_flags"] = []
    big["sent_at"] = "2026-12-27T09:00:30Z"
    huge = json.dumps(big).encode("utf-8") + b" " * (1024 * 1024 + 10)
    response = client.post(
        "/api/v1/ingest",
        content=huge,
        headers={**headers, "Content-Type": "application/json"},
    )
    assert response.status_code == 413


def test_rate_limit(client: TestClient):
    sensor = pair_sensor(client)
    headers = sensor_headers(sensor["token"])
    payload = ingest_payload(sensor["sensor_id"])
    statuses = [
        client.post("/api/v1/ingest", json=payload, headers=headers).status_code for _ in range(121)
    ]
    assert statuses[:5] == [200] * 5
    assert statuses[-1] == 429


def test_clock_anomaly_is_flagged(client: TestClient, clock: Clock):
    sensor = pair_sensor(client)
    payload = ingest_payload(sensor["sensor_id"])
    # Fixture time is 09:00:00Z; clock is 09:00:31Z (within skew). Advance 1 hour.
    clock.advance(hours=1)
    response = client.post(
        "/api/v1/ingest", json=payload, headers=sensor_headers(sensor["token"])
    )
    assert response.status_code == 200
    items = client.get("/api/v1/measurements", headers=admin_headers()).json()["measurements"]
    assert all("time_uncertain" in item["quality_flags"] for item in items)
    events = client.get("/api/v1/events", headers=admin_headers()).json()["events"]
    assert all("time_uncertain" in item["quality_flags"] for item in events)
    # The original flags are preserved as well.
    assert "silent" in items[1]["quality_flags"]


def test_heartbeat_and_online_status(client: TestClient, clock: Clock):
    sensor = pair_sensor(client)
    payload = ingest_payload(sensor["sensor_id"])
    payload.pop("measurements")
    payload.pop("events")
    payload["sent_at"] = "2026-12-27T09:00:30Z"
    response = client.post(
        "/api/v1/ingest", json=payload, headers=sensor_headers(sensor["token"])
    )
    assert response.status_code == 200

    sensors = client.get("/api/v1/sensors", headers=admin_headers()).json()["sensors"]
    assert sensors[0]["status"] == "online"
    assert sensors[0]["last_seen_at"] == "2026-12-27T09:00:31.000000Z"

    # After 180 s of no heartbeat the sensor is offline.
    clock.advance(seconds=181)
    sensors = client.get("/api/v1/sensors", headers=admin_headers()).json()["sensors"]
    assert sensors[0]["status"] == "offline"
    # last_seen_at is the server receive time, not device captured_at.
    assert sensors[0]["last_seen_at"] != "2026-12-27T09:00:25.000000Z"


def test_summary(client: TestClient):
    sensor = pair_sensor(client)
    client.post(
        "/api/v1/ingest",
        json=ingest_payload(sensor["sensor_id"]),
        headers=sensor_headers(sensor["token"]),
    )
    summary = client.get("/api/v1/summary", headers=admin_headers()).json()
    assert summary["version"] == 1
    item = summary["sensors"][0]
    assert item["measurement_count"] == 3
    assert item["event_count"] == 2
    assert item["latest_measurement"]["seq"] == 2
    assert item["latest_event"]["seq"] == 1
    assert item["status"] == "online"
    # /health never contains personal or measured data.
    health = client.get("/health").json()
    assert set(health) == {"status", "version"}


def test_retention_cleanup(client: TestClient, clock: Clock):
    sensor = pair_sensor(client)
    headers = sensor_headers(sensor["token"])

    old = ingest_payload(sensor["sensor_id"])
    old["sent_at"] = "2026-11-01T00:00:00Z"
    for item in old["measurements"]:
        item["captured_at"] = "2026-11-01T09:00:00Z"
    for item in old["events"]:
        item["started_at"] = "2026-11-01T09:00:10Z"
        item["ended_at"] = "2026-11-01T09:00:12Z"
    old["heartbeats"] = []
    assert client.post("/api/v1/ingest", json=old, headers=headers).status_code == 200

    fresh = ingest_payload(sensor["sensor_id"])
    # 2026-12-27 measurement fixture (within 30 days of clock 2026-12-27).
    assert client.post("/api/v1/ingest", json=fresh, headers=headers).status_code == 200

    # Clock at 2026-12-27 09:00:31: 2026-11-01 measurements are older than 30 days.
    cleanup = client.post("/api/v1/admin/cleanup", headers=admin_headers()).json()
    assert cleanup["deleted_measurements"] >= 1
    measurements = client.get("/api/v1/measurements", headers=admin_headers()).json()["measurements"]
    assert all(item["captured_at"].startswith("2026-12-27") for item in measurements)
    events = client.get("/api/v1/events", headers=admin_headers()).json()["events"]
    # 2026-11-01 events are still within the 90-day event retention.
    assert any(item["started_at"].startswith("2026-11-01") for item in events)

    # Advance 60 more days: old events are removed (older than 90 days).
    clock.advance(days=60)
    cleanup = client.post("/api/v1/admin/cleanup", headers=admin_headers()).json()
    assert cleanup["deleted_events"] >= 1
    events = client.get("/api/v1/events", headers=admin_headers()).json()["events"]
    assert all(item["started_at"].startswith("2026-12-27") for item in events)


def test_restart_persistence(tmp_path: Path, clock: Clock):
    settings = Settings(db_path=tmp_path / "noise_mesh.db", admin_token=ADMIN, now=clock)
    first = TestClient(create_app(settings), base_url="https://testserver")
    sensor = pair_sensor(first)
    first.post(
        "/api/v1/ingest",
        json=ingest_payload(sensor["sensor_id"]),
        headers=sensor_headers(sensor["token"]),
    )

    # New app instance (simulated restart) on the same database.
    second = TestClient(create_app(settings), base_url="https://testserver")
    measurements = second.get("/api/v1/measurements", headers=admin_headers()).json()["measurements"]
    assert len(measurements) == 3
    sensors = second.get("/api/v1/sensors", headers=admin_headers()).json()["sensors"]
    assert sensors[0]["sensor_id"] == sensor["sensor_id"]


def test_export_csv_units_and_formula_injection(client: TestClient):
    sensor = pair_sensor(client)
    payload = ingest_payload(sensor["sensor_id"])
    payload["measurements"][0]["quality_flags"] = []
    # Inject a formula-looking value into a string field via a crafted sensor room is not in CSV;
    # use an event class_label that is filtered by schema, so check CSV output quoting instead.
    client.post(
        "/api/v1/ingest", json=payload, headers=sensor_headers(sensor["token"])
    )
    response = client.get("/api/v1/export.csv", headers=admin_headers())
    assert response.status_code == 200
    assert response.headers["content-type"].startswith("text/csv")
    text = response.text
    assert "record_type,sensor_id" in text
    assert "dBFS" in text
    assert "measurement" in text
    assert "event" in text

    # Directly test the sanitizer for formula prefixes.
    from noise_mesh.app import _csv_safe

    assert _csv_safe("=cmd|' /C calc'!A0") == "'=cmd|' /C calc'!A0"
    assert _csv_safe("+1") == "'+1"
    assert _csv_safe("@SUM(A1:A2)") == "'@SUM(A1:A2)"
    assert _csv_safe("\t=1") == "'\t=1"
    assert _csv_safe("-42.5") == "-42.5"
    assert _csv_safe("") == ""


def test_export_csv_filters(client: TestClient):
    sensor = pair_sensor(client)
    client.post(
        "/api/v1/ingest",
        json=ingest_payload(sensor["sensor_id"]),
        headers=sensor_headers(sensor["token"]),
    )
    response = client.get(
        f"/api/v1/export.csv?sensor_id={sensor['sensor_id']}&"
        "from=2026-12-27T09:00:01Z&to=2026-12-27T09:00:02Z",
        headers=admin_headers(),
    )
    assert response.status_code == 200
    lines = response.text.strip().splitlines()
    assert len(lines) == 2  # header + one measurement
    assert "measurement" in lines[1]


def test_json_body_validation(client: TestClient):
    sensor = pair_sensor(client)
    headers = sensor_headers(sensor["token"])
    assert (
        client.post(
            "/api/v1/ingest", content=b"{not json", headers={**headers, "Content-Type": "application/json"}
        ).status_code
        == 400
    )
    assert (
        client.post(
            "/api/v1/ingest", json={"version": 1}, headers=headers
        ).status_code
        == 400
    )
    response = client.post("/api/v1/pair", json={"version": 1, "code": "bad"})
    assert response.status_code == 400
