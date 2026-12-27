from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from noise_mesh.app import create_app
from noise_mesh.config import DEFAULT_THRESHOLDS, Settings

ADMIN = "admin-token-0123456789"


class Clock:
    def __init__(self, start: datetime) -> None:
        self.current = start

    def __call__(self) -> datetime:
        return self.current

    def advance(self, **kwargs) -> None:
        from datetime import timedelta

        self.current = self.current + timedelta(**kwargs)


def admin_headers() -> dict[str, str]:
    return {"Authorization": f"Bearer {ADMIN}"}


@pytest.fixture()
def clock() -> Clock:
    return Clock(datetime(2026, 12, 27, 9, 0, 31, tzinfo=timezone.utc))


@pytest.fixture()
def settings(tmp_path: Path, clock: Clock) -> Settings:
    return Settings(db_path=tmp_path / "noise_mesh.db", admin_token=ADMIN, now=clock)


@pytest.fixture()
def client(settings: Settings) -> TestClient:
    return TestClient(create_app(settings), base_url="https://testserver")


def pair_sensor(client: TestClient, room: str = "Bedroom") -> dict:
    code = client.post("/api/v1/admin/pairing-codes", json={}, headers=admin_headers()).json()["code"]
    response = client.post(
        "/api/v1/pair",
        json={
            "version": 1,
            "code": code,
            "room": room,
            "display_name": room,
            "app_version": "0.1.0",
            "audio_config": {
                "source": "UNPROCESSED",
                "sample_rate_hz": 16000,
                "channel_count": 1,
                "encoding": "pcm_16bit",
                "input_processing": "unprocessed",
            },
        },
    )
    assert response.status_code == 200, response.text
    return response.json()


def test_admin_settings_defaults_and_auth(client: TestClient):
    assert client.get("/api/v1/admin/settings").status_code == 401
    assert (
        client.patch("/api/v1/admin/settings", json={"timezone": "UTC"}).status_code == 401
    )
    response = client.get("/api/v1/admin/settings", headers=admin_headers())
    assert response.status_code == 200
    body = response.json()
    assert body["version"] == 1
    assert body["server_time"].endswith("Z")
    assert body["settings"] == {
        "timezone": "Asia/Tokyo",
        "retention_measurements_days": 30,
        "retention_events_days": 90,
    }


def test_admin_settings_patch_validates_and_persists(client: TestClient, settings: Settings):
    response = client.patch(
        "/api/v1/admin/settings",
        json={"timezone": "UTC", "retention_measurements_days": 7, "retention_events_days": 14},
        headers=admin_headers(),
    )
    assert response.status_code == 200, response.text
    assert response.json()["settings"]["timezone"] == "UTC"
    assert response.json()["settings"]["retention_measurements_days"] == 7

    # Invalid timezone, out-of-range retention, unknown key, empty object.
    for bad in (
        {"timezone": "Mars/Olympus"},
        {"timezone": ""},
        {"retention_measurements_days": 0},
        {"retention_events_days": 4000},
        {"retention_events_days": True},
        {"unknown": 1},
        {},
    ):
        r = client.patch("/api/v1/admin/settings", json=bad, headers=admin_headers())
        assert r.status_code == 400, (bad, r.text)

    # Values are unchanged after rejected requests.
    current = client.get("/api/v1/admin/settings", headers=admin_headers()).json()["settings"]
    assert current == {
        "timezone": "UTC",
        "retention_measurements_days": 7,
        "retention_events_days": 14,
    }

    # Persisted across app restart.
    second = TestClient(create_app(settings), base_url="https://testserver")
    assert (
        second.get("/api/v1/admin/settings", headers=admin_headers()).json()["settings"]
        == current
    )


def test_retention_update_controls_cleanup(client: TestClient, clock: Clock):
    sensor = pair_sensor(client)
    headers = {"Authorization": f"Bearer {sensor['token']}"}
    payload = {
        "version": 1,
        "sensor_id": sensor["sensor_id"],
        "sent_at": "2026-12-01T00:00:00Z",
        "measurements": [
            {
                "sensor_id": sensor["sensor_id"],
                "session_id": "11111111-2222-4333-8444-555555555555",
                "seq": 1,
                "captured_at": "2026-12-25T09:00:00Z",
                "duration_ms": 1000,
                "rms_dbfs": -40.0,
                "peak_dbfs": -20.0,
                "quality_flags": [],
            }
        ],
    }
    assert client.post("/api/v1/ingest", json=payload, headers=headers).status_code == 200
    assert len(client.get("/api/v1/measurements", headers=admin_headers()).json()["measurements"]) == 1

    # Reduce measurement retention to 1 day: 2026-12-25 is older than 1 day at 2026-12-27.
    assert (
        client.patch(
            "/api/v1/admin/settings",
            json={"retention_measurements_days": 1},
            headers=admin_headers(),
        ).status_code
        == 200
    )
    cleanup = client.post("/api/v1/admin/cleanup", headers=admin_headers()).json()
    assert cleanup["deleted_measurements"] == 1
    assert client.get("/api/v1/measurements", headers=admin_headers()).json()["measurements"] == []


def test_sensor_thresholds_patch(client: TestClient):
    sensor = pair_sensor(client)
    sensor_id = sensor["sensor_id"]
    updated = {**DEFAULT_THRESHOLDS, "start_dbfs": -28.0, "end_dbfs": -34.0}
    response = client.patch(
        f"/api/v1/admin/sensors/{sensor_id}/thresholds",
        json={"thresholds": updated},
        headers=admin_headers(),
    )
    assert response.status_code == 200, response.text
    body = response.json()
    assert body["sensor_id"] == sensor_id
    assert body["thresholds"] == updated

    sensors = client.get("/api/v1/sensors", headers=admin_headers()).json()["sensors"]
    assert sensors[0]["thresholds"] == updated

    # Also accepts the thresholds object directly.
    direct = {**updated, "start_dbfs": -26.0, "end_dbfs": -32.0}
    response = client.patch(
        f"/api/v1/admin/sensors/{sensor_id}/thresholds",
        json=direct,
        headers=admin_headers(),
    )
    assert response.status_code == 200, response.text
    assert response.json()["thresholds"] == direct

    # Invalid thresholds are rejected and prior values stay.
    for bad in (
        {**updated, "end_dbfs": -10.0},
        {**updated, "start_dbfs": 5.0},
        {**updated, "start_hold_ms": -1},
        {**updated, "cooldown_ms": True},
        {k: v for k, v in updated.items() if k != "cooldown_ms"},
    ):
        r = client.patch(
            f"/api/v1/admin/sensors/{sensor_id}/thresholds",
            json={"thresholds": bad},
            headers=admin_headers(),
        )
        assert r.status_code == 400, (bad, r.text)

    # Missing sensor, missing auth.
    assert (
        client.patch(
            "/api/v1/admin/sensors/sensor-missing/thresholds",
            json={"thresholds": updated},
            headers=admin_headers(),
        ).status_code
        == 404
    )
    assert (
        client.patch(
            f"/api/v1/admin/sensors/{sensor_id}/thresholds",
            json={"thresholds": updated},
        ).status_code
        == 401
    )


def test_web_dir_serving(tmp_path: Path, clock: Clock):
    web_dir = tmp_path / "dist"
    web_dir.mkdir()
    (web_dir / "index.html").write_text("<html><body>Noise Mesh</body></html>", encoding="utf-8")
    settings = Settings(
        db_path=tmp_path / "noise_mesh.db",
        admin_token=ADMIN,
        now=clock,
        web_dir=web_dir,
    )
    client = TestClient(create_app(settings), base_url="https://testserver")
    response = client.get("/")
    assert response.status_code == 200
    assert "Noise Mesh" in response.text
    # API routes still take precedence over the static mount.
    assert client.get("/health").json()["status"] == "ok"
    # Missing configured directory is rejected rather than silently skipped.
    with pytest.raises(ValueError):
        create_app(
            Settings(
                db_path=tmp_path / "other.db",
                admin_token=ADMIN,
                now=clock,
                web_dir=tmp_path / "missing",
            )
        )
