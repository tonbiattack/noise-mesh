from __future__ import annotations

import csv
import io
from datetime import datetime, timezone
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from noise_mesh.app import create_app
from noise_mesh.config import Settings

from test_api import ADMIN, Clock, admin_headers, pair_sensor


@pytest.fixture()
def clock() -> Clock:
    return Clock(datetime(2026, 12, 27, 9, 0, 31, tzinfo=timezone.utc))


@pytest.fixture()
def settings(tmp_path: Path, clock: Clock) -> Settings:
    return Settings(db_path=tmp_path / "noise_mesh.db", admin_token=ADMIN, now=clock)


@pytest.fixture()
def client(settings: Settings) -> TestClient:
    return TestClient(create_app(settings), base_url="https://testserver")


def create_tag(client: TestClient, **overrides):
    payload = {
        "version": 1,
        "label": "騒音を感じた",
        "note": "テレビの音",
        "started_at": "2026-12-27T09:00:00.000000Z",
    }
    payload.update(overrides)
    return client.post("/api/v1/admin/tags", json=payload, headers=admin_headers())


def test_tags_require_admin(client: TestClient):
    assert client.get("/api/v1/tags").status_code == 401
    assert client.post("/api/v1/admin/tags", json={}).status_code == 401
    assert client.patch("/api/v1/admin/tags/x", json={}).status_code == 401
    assert client.delete("/api/v1/admin/tags/x").status_code == 401


def test_create_list_update_delete_tag(client: TestClient):
    sensor = pair_sensor(client)
    response = create_tag(
        client,
        sensor_id=sensor["sensor_id"],
        ended_at="2026-12-27T09:05:00.000000Z",
    )
    assert response.status_code == 201, response.text
    tag = response.json()["tag"]
    assert tag["label"] == "騒音を感じた"
    assert tag["note"] == "テレビの音"
    assert tag["started_at"] == "2026-12-27T09:00:00.000000Z"
    assert tag["ended_at"] == "2026-12-27T09:05:00.000000Z"
    assert tag["sensor_id"] == sensor["sensor_id"]
    assert tag["created_at"] == "2026-12-27T09:00:31.000000Z"
    assert tag["updated_at"] == "2026-12-27T09:00:31.000000Z"

    listed = client.get("/api/v1/tags", headers=admin_headers())
    assert listed.status_code == 200
    assert [item["id"] for item in listed.json()["tags"]] == [tag["id"]]

    updated = client.patch(
        f"/api/v1/admin/tags/{tag['id']}",
        json={"label": "夜の騒音", "note": "", "ended_at": None},
        headers=admin_headers(),
    )
    assert updated.status_code == 200, updated.text
    assert updated.json()["tag"]["label"] == "夜の騒音"
    assert updated.json()["tag"]["note"] == ""
    assert updated.json()["tag"]["ended_at"] is None

    deleted = client.delete(f"/api/v1/admin/tags/{tag['id']}", headers=admin_headers())
    assert deleted.status_code == 200
    assert deleted.json()["deleted"] is True
    assert client.get("/api/v1/tags", headers=admin_headers()).json()["tags"] == []
    assert (
        client.delete(f"/api/v1/admin/tags/{tag['id']}", headers=admin_headers()).status_code
        == 404
    )
    assert (
        client.patch(
            f"/api/v1/admin/tags/{tag['id']}", json={"label": "x"}, headers=admin_headers()
        ).status_code
        == 404
    )


def test_tag_validation(client: TestClient):
    assert create_tag(client, label="").status_code == 400
    assert create_tag(client, label="x" * 101).status_code == 400
    assert create_tag(client, note="x" * 1001).status_code == 400
    assert create_tag(client, started_at="not-a-time").status_code == 400
    assert create_tag(client, ended_at="2026-12-27T08:59:59Z").status_code == 400
    assert create_tag(client, sensor_id="sensor-missing").status_code == 400
    assert create_tag(client, sensor_id="").status_code == 400
    assert create_tag(client, label=123).status_code == 400
    assert create_tag(client, note=123).status_code == 400
    assert create_tag(client, started_at=None).status_code == 400
    assert (
        client.get(
            "/api/v1/tags?from=2026-12-27T10:00:00Z&to=2026-12-27T09:00:00.000000Z",
            headers=admin_headers(),
        ).status_code
        == 400
    )
    assert (
        client.get("/api/v1/tags?cursor=not-a-cursor", headers=admin_headers()).status_code
        == 400
    )


def test_tag_filters_and_pagination(client: TestClient):
    sensor = pair_sensor(client)
    other = pair_sensor(client, room="Kitchen")
    first = create_tag(
        client,
        label="first",
        started_at="2026-12-27T09:00:00.000000Z",
        ended_at="2026-12-27T09:10:00Z",
        sensor_id=sensor["sensor_id"],
    ).json()["tag"]
    second = create_tag(
        client,
        label="second",
        started_at="2026-12-27T09:20:00Z",
        sensor_id=other["sensor_id"],
    ).json()["tag"]
    third = create_tag(
        client,
        label="third",
        started_at="2026-12-27T09:30:00Z",
        sensor_id=sensor["sensor_id"],
    ).json()["tag"]

    by_sensor = client.get(
        f"/api/v1/tags?sensor_id={sensor['sensor_id']}", headers=admin_headers()
    ).json()
    assert [item["id"] for item in by_sensor["tags"]] == [first["id"], third["id"]]

    # A tag that overlaps the window is included even when it started before it.
    overlap = client.get(
        "/api/v1/tags?from=2026-12-27T09:05:00Z&to=2026-12-27T09:06:00Z",
        headers=admin_headers(),
    ).json()
    assert [item["id"] for item in overlap["tags"]] == [first["id"]]

    # A point tag (no ended_at) is included only when its start is inside the window.
    point = client.get(
        "/api/v1/tags?from=2026-12-27T09:15:00Z&to=2026-12-27T09:25:00Z",
        headers=admin_headers(),
    ).json()
    assert [item["id"] for item in point["tags"]] == [second["id"]]

    page1 = client.get("/api/v1/tags?limit=2", headers=admin_headers()).json()
    assert [item["id"] for item in page1["tags"]] == [first["id"], second["id"]]
    assert page1["next_cursor"]
    page2 = client.get(
        f"/api/v1/tags?limit=2&cursor={page1['next_cursor']}", headers=admin_headers()
    ).json()
    assert [item["id"] for item in page2["tags"]] == [third["id"]]
    assert page2["next_cursor"] is None


def test_tag_csv_export(client: TestClient):
    sensor = pair_sensor(client)
    tag = create_tag(
        client,
        label="=cmd|' /C calc'!A0",
        note="+1",
        started_at="2026-12-27T09:00:00.000000Z",
        ended_at="2026-12-27T09:05:00.000000Z",
        sensor_id=sensor["sensor_id"],
    ).json()["tag"]
    response = client.get(
        f"/api/v1/export.csv?sensor_id={sensor['sensor_id']}", headers=admin_headers()
    )
    assert response.status_code == 200
    rows = list(csv.DictReader(io.StringIO(response.text)))
    tag_rows = [row for row in rows if row["record_type"] == "tag"]
    assert len(tag_rows) == 1
    row = tag_rows[0]
    assert row["id"] == tag["id"]
    assert row["label"] == "'=cmd|' /C calc'!A0"
    assert row["note"] == "'+1"
    assert row["started_at"] == "2026-12-27T09:00:00.000000Z"
    assert row["ended_at"] == "2026-12-27T09:05:00.000000Z"
    assert row["unit"] == "manual tag (subjective; not dB SPL / dBA)"
    assert "dB SPL" not in row["label"]

    # A tag without a sensor is exported only when no sensor filter is applied.
    create_tag(client, label="all sensors", started_at="2026-12-27T09:10:00Z")
    filtered = client.get(
        f"/api/v1/export.csv?sensor_id={sensor['sensor_id']}", headers=admin_headers()
    ).text
    assert "all sensors" not in filtered
    unfiltered = client.get("/api/v1/export.csv", headers=admin_headers()).text
    assert "all sensors" in unfiltered


def test_tag_persists_across_restart(settings: Settings):
    first = TestClient(create_app(settings), base_url="https://testserver")
    tag = create_tag(first, label="persisted").json()["tag"]
    second = TestClient(create_app(settings), base_url="https://testserver")
    listed = second.get("/api/v1/tags", headers=admin_headers()).json()
    assert [item["id"] for item in listed["tags"]] == [tag["id"]]
