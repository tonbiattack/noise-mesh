"""Minimal FastAPI skeleton: /health only. Feature routers are added in later issues."""

from __future__ import annotations

from fastapi import FastAPI

app = FastAPI(title="Noise Mesh", version="0.1.0")


@app.get("/health")
def health() -> dict[str, str]:
    """Liveness check. Must not include any personal or measured data."""
    return {"status": "ok", "version": "1"}
