from __future__ import annotations

from fastapi.testclient import TestClient

from noise_mesh.app import create_app
from noise_mesh.config import Settings


def test_health(tmp_path):
    settings = Settings(db_path=tmp_path / "test.db", admin_token="admin-token-0123456789")
    client = TestClient(create_app(settings), base_url="https://testserver")
    response = client.get("/health")
    assert response.status_code == 200
    body = response.json()
    assert body["status"] == "ok"
    assert set(body) == {"status", "version"}
