"""FastAPI application for Noise Mesh server (API v1)."""

from __future__ import annotations

import asyncio
import contextlib
import csv
import hmac
import io
import json
import threading
import time
from collections import deque
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Any

from fastapi import Depends, FastAPI, Header, HTTPException, Query, Request
from fastapi.responses import Response
from fastapi.staticfiles import StaticFiles

from .config import Settings
from .contracts_validation import validate_document
from .store import Store
from .timeutil import format_utc

WEB_DIST_DIR = Path(__file__).resolve().parents[2] / "web" / "dist"

CSV_COLUMNS = [
    "record_type",
    "sensor_id",
    "session_id",
    "seq",
    "id",
    "captured_at",
    "started_at",
    "ended_at",
    "duration_ms",
    "rms_dbfs",
    "peak_dbfs",
    "threshold_dbfs",
    "quality_flags",
    "label",
    "note",
    "created_at",
    "unit",
]
CSV_UNIT = "dBFS (uncalibrated relative digital level; not dB SPL / dBA)"
CSV_TAG_UNIT = "manual tag (subjective; not dB SPL / dBA)"


class RateLimiter:
    def __init__(self, limit: int, window_seconds: int) -> None:
        self.limit = limit
        self.window_seconds = window_seconds
        self._events: dict[str, deque[float]] = {}
        self._lock = threading.Lock()

    def check(self, key: str) -> bool:
        now = time.monotonic()
        cutoff = now - self.window_seconds
        with self._lock:
            bucket = self._events.setdefault(key, deque())
            while bucket and bucket[0] <= cutoff:
                bucket.popleft()
            if len(bucket) >= self.limit:
                return False
            bucket.append(now)
            if len(self._events) > 2048:
                self._prune(cutoff)
            return True

    def _prune(self, cutoff: float) -> None:
        stale = [k for k, v in self._events.items() if not v or v[-1] <= cutoff]
        for key in stale:
            del self._events[key]


def _csv_safe(value: Any) -> str:
    if value is None:
        return ""
    text = str(value)
    if text and text[0] in ("=", "+", "-", "@", "\t", "\r"):
        # Numeric negative values (e.g. -42.5) are not formulas; keep them usable in spreadsheets.
        if text[0] == "-":
            try:
                float(text)
                return text
            except ValueError:
                pass
        return "'" + text
    return text


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or Settings()
    store = Store(settings)
    limiter = RateLimiter(settings.rate_limit_per_minute, settings.rate_limit_window_seconds)

    @asynccontextmanager
    async def lifespan(_: FastAPI):
        async def periodic_cleanup() -> None:
            while True:
                await asyncio.sleep(3600)
                try:
                    store.cleanup_expired(settings.now())
                except Exception:  # pragma: no cover - cleanup must not block serving
                    pass

        try:
            store.cleanup_expired(settings.now())
        except Exception:  # pragma: no cover - cleanup must not block startup
            pass
        task = asyncio.create_task(periodic_cleanup())
        try:
            yield
        finally:
            task.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await task

    app = FastAPI(title="Noise Mesh", version="0.1.0", lifespan=lifespan)
    app.state.settings = settings
    app.state.store = store

    def require_admin(authorization: str | None = Header(default=None)) -> None:
        if not authorization or not authorization.startswith("Bearer "):
            raise HTTPException(status_code=401, detail="missing bearer token")
        token = authorization[len("Bearer "):].strip()
        if not token or not hmac.compare_digest(token, settings.admin_token):
            raise HTTPException(status_code=401, detail="invalid admin token")

    def require_sensor(authorization: str | None = Header(default=None)) -> dict[str, Any]:
        if not authorization or not authorization.startswith("Bearer "):
            raise HTTPException(status_code=401, detail="missing bearer token")
        token = authorization[len("Bearer "):].strip()
        sensor = store.authenticate_sensor(token)
        if sensor is None:
            raise HTTPException(status_code=401, detail="invalid sensor token")
        if sensor["revoked_at"] is not None:
            raise HTTPException(status_code=403, detail="sensor token revoked")
        return sensor

    async def read_json_body(request: Request) -> Any:
        declared = request.headers.get("content-length")
        if declared is not None:
            try:
                if int(declared) > settings.max_body_bytes:
                    raise HTTPException(status_code=413, detail="request body too large")
            except ValueError as exc:
                raise HTTPException(status_code=400, detail="invalid content-length") from exc
        chunks: list[bytes] = []
        total = 0
        async for chunk in request.stream():
            total += len(chunk)
            if total > settings.max_body_bytes:
                raise HTTPException(status_code=413, detail="request body too large")
            chunks.append(chunk)
        body = b"".join(chunks)
        try:
            return json.loads(body.decode("utf-8"))
        except (ValueError, UnicodeDecodeError) as exc:
            raise HTTPException(status_code=400, detail="invalid JSON body") from exc

    def validate(schema: str, document: Any) -> None:
        errors = validate_document(schema, document, settings.contracts_dir)
        if errors:
            raise HTTPException(status_code=400, detail={"schema_errors": errors})

    @app.get("/health")
    def health() -> dict[str, str]:
        """Liveness check. Must not include any personal or measured data."""
        return {"status": "ok", "version": "1"}

    # --- admin: configuration, pairing, revocation, cleanup, export ----------

    @app.post("/api/v1/admin/pairing-codes")
    async def create_pairing_code(request: Request, _: None = Depends(require_admin)) -> dict[str, Any]:
        ttl = settings.pairing_code_ttl_seconds
        chunks: list[bytes] = []
        total = 0
        async for chunk in request.stream():
            total += len(chunk)
            if total > settings.max_body_bytes:
                raise HTTPException(status_code=413, detail="request body too large")
            chunks.append(chunk)
        raw = b"".join(chunks)
        if raw:
            try:
                payload = json.loads(raw.decode("utf-8"))
            except (ValueError, UnicodeDecodeError) as exc:
                raise HTTPException(status_code=400, detail="invalid JSON body") from exc
            if isinstance(payload, dict) and "ttl_seconds" in payload:
                value = payload["ttl_seconds"]
                if not isinstance(value, int) or isinstance(value, bool) or value <= 0:
                    raise HTTPException(status_code=400, detail="ttl_seconds must be a positive integer")
                if value > 86400:
                    raise HTTPException(status_code=400, detail="ttl_seconds too large")
                ttl = value
        return store.create_pairing_code(ttl_seconds=ttl, now=settings.now())

    @app.get("/api/v1/admin/pairing-codes")
    def list_pairing_codes(_: None = Depends(require_admin)) -> dict[str, Any]:
        return {
            "version": 1,
            "server_time": format_utc(settings.now()),
            "codes": store.list_pairing_codes(settings.now()),
        }

    @app.delete("/api/v1/admin/pairing-codes/{code}")
    def revoke_pairing_code(code: str, _: None = Depends(require_admin)) -> dict[str, Any]:
        revoked_at = store.revoke_pairing_code(code, settings.now())
        if revoked_at is None:
            raise HTTPException(status_code=404, detail="pairing code not found")
        return {"version": 1, "code": code, "revoked_at": revoked_at}

    @app.post("/api/v1/admin/sensors/{sensor_id}/revoke")
    def revoke_sensor(sensor_id: str, _: None = Depends(require_admin)) -> dict[str, Any]:
        revoked_at = store.revoke_sensor(sensor_id, settings.now())
        if revoked_at is None:
            raise HTTPException(status_code=404, detail="sensor not found")
        return {"version": 1, "sensor_id": sensor_id, "revoked_at": revoked_at}

    @app.post("/api/v1/admin/cleanup")
    def cleanup(_: None = Depends(require_admin)) -> dict[str, Any]:
        return store.cleanup_expired(settings.now())

    @app.post("/api/v1/admin/tags", status_code=201)
    async def create_tag(request: Request, _: None = Depends(require_admin)) -> dict[str, Any]:
        document = await read_json_body(request)
        try:
            tag = store.create_tag(document, settings.now())
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        return {"version": 1, "tag": tag}

    @app.patch("/api/v1/admin/tags/{tag_id}")
    async def update_tag(
        tag_id: str, request: Request, _: None = Depends(require_admin)
    ) -> dict[str, Any]:
        document = await read_json_body(request)
        try:
            tag = store.update_tag(tag_id, document, settings.now())
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        if tag is None:
            raise HTTPException(status_code=404, detail="tag not found")
        return {"version": 1, "tag": tag}

    @app.delete("/api/v1/admin/tags/{tag_id}")
    def delete_tag(tag_id: str, _: None = Depends(require_admin)) -> dict[str, Any]:
        if not store.delete_tag(tag_id):
            raise HTTPException(status_code=404, detail="tag not found")
        return {"version": 1, "deleted": True, "id": tag_id}

    @app.get("/api/v1/admin/settings")
    def get_app_settings(_: None = Depends(require_admin)) -> dict[str, Any]:
        return {
            "version": 1,
            "server_time": format_utc(settings.now()),
            "settings": store.app_settings(),
        }

    @app.patch("/api/v1/admin/settings")
    async def patch_app_settings(
        request: Request, _: None = Depends(require_admin)
    ) -> dict[str, Any]:
        document = await read_json_body(request)
        try:
            updated = store.update_app_settings(document)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        return {
            "version": 1,
            "server_time": format_utc(settings.now()),
            "settings": updated,
        }

    @app.patch("/api/v1/admin/sensors/{sensor_id}/thresholds")
    async def patch_sensor_thresholds(
        sensor_id: str, request: Request, _: None = Depends(require_admin)
    ) -> dict[str, Any]:
        document = await read_json_body(request)
        thresholds = (
            document.get("thresholds")
            if isinstance(document, dict) and "thresholds" in document
            else document
        )
        try:
            updated = store.update_sensor_thresholds(sensor_id, thresholds)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        if updated is None:
            raise HTTPException(status_code=404, detail="sensor not found")
        return {"version": 1, "server_time": format_utc(settings.now()), **updated}

    # --- pairing -------------------------------------------------------------

    @app.post("/api/v1/pair")
    async def pair(request: Request) -> dict[str, Any]:
        document = await read_json_body(request)
        validate("pair-request.schema.json", document)
        try:
            return store.pair(document["code"], document, settings.now())
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc

    # --- sensor ingest -------------------------------------------------------

    @app.post("/api/v1/ingest")
    async def ingest(
        request: Request,
        sensor: dict[str, Any] = Depends(require_sensor),
    ) -> dict[str, Any]:
        document = await read_json_body(request)
        validate("ingest-request.schema.json", document)
        sensor_id = sensor["sensor_id"]
        if document.get("sensor_id") != sensor_id:
            raise HTTPException(status_code=403, detail="sensor_id does not match authenticated sensor")
        items = (
            document.get("measurements", [])
            + document.get("events", [])
            + document.get("heartbeats", [])
        )
        if len(items) > settings.max_batch_items:
            raise HTTPException(status_code=400, detail="batch too large")
        for item in items:
            if item.get("sensor_id") != sensor_id:
                raise HTTPException(status_code=403, detail="sensor_id mismatch in batch item")
        if not limiter.check(sensor_id):
            raise HTTPException(status_code=429, detail="rate limit exceeded")
        return store.ingest(sensor_id, document, settings.now())

    # --- admin queries -------------------------------------------------------

    @app.get("/api/v1/sensors")
    def get_sensors(_: None = Depends(require_admin)) -> dict[str, Any]:
        now = settings.now()
        return {
            "version": 1,
            "server_time": format_utc(now),
            "sensors": store.list_sensors(now),
        }

    def query_params(
        sensor_id: str | None = Query(default=None),
        from_value: str | None = Query(default=None, alias="from"),
        to_value: str | None = Query(default=None, alias="to"),
        cursor: str | None = Query(default=None),
        limit: int = Query(default=100),
    ) -> dict[str, Any]:
        if sensor_id is not None and not sensor_id:
            raise HTTPException(status_code=400, detail="sensor_id must not be empty")
        if limit < 1 or limit > 500:
            raise HTTPException(status_code=400, detail="limit must be between 1 and 500")
        return {
            "sensor_id": sensor_id,
            "from_value": from_value,
            "to_value": to_value,
            "cursor": cursor,
            "limit": limit,
        }

    @app.get("/api/v1/measurements")
    def get_measurements(
        params: dict[str, Any] = Depends(query_params),
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        try:
            items, next_cursor = store.query_measurements(**params)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        return {
            "version": 1,
            "server_time": format_utc(settings.now()),
            "measurements": items,
            "next_cursor": next_cursor,
            "unit": "dBFS",
        }

    @app.get("/api/v1/events")
    def get_events(
        params: dict[str, Any] = Depends(query_params),
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        try:
            items, next_cursor = store.query_events(**params)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        return {
            "version": 1,
            "server_time": format_utc(settings.now()),
            "events": items,
            "next_cursor": next_cursor,
            "unit": "dBFS",
        }

    @app.get("/api/v1/tags")
    def get_tags(
        params: dict[str, Any] = Depends(query_params),
        _: None = Depends(require_admin),
    ) -> dict[str, Any]:
        try:
            items, next_cursor = store.query_tags(**params)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc
        return {
            "version": 1,
            "server_time": format_utc(settings.now()),
            "tags": items,
            "next_cursor": next_cursor,
        }

    @app.get("/api/v1/summary")
    def get_summary(_: None = Depends(require_admin)) -> dict[str, Any]:
        return store.summary(settings.now())

    @app.get("/api/v1/export.csv")
    def export_csv(
        params: dict[str, Any] = Depends(query_params),
        _: None = Depends(require_admin),
    ) -> Response:
        # Export ignores pagination and returns every row matching the filters.
        filters = dict(params)
        filters["cursor"] = None
        filters["limit"] = 1_000_000
        try:
            measurements, _ = store.query_measurements(**filters)
            events, _ = store.query_events(**filters)
            tags, _ = store.query_tags(**filters)
        except ValueError as exc:
            raise HTTPException(status_code=400, detail=str(exc)) from exc

        rows: list[dict[str, Any]] = []
        for item in measurements:
            rows.append(
                {
                    "record_type": "measurement",
                    "sensor_id": item["sensor_id"],
                    "session_id": item["session_id"],
                    "seq": item["seq"],
                    "captured_at": item["captured_at"],
                    "duration_ms": item["duration_ms"],
                    "rms_dbfs": item["rms_dbfs"],
                    "peak_dbfs": item["peak_dbfs"],
                    "quality_flags": ";".join(item["quality_flags"]),
                    "unit": CSV_UNIT,
                }
            )
        for item in events:
            rows.append(
                {
                    "record_type": "event",
                    "sensor_id": item["sensor_id"],
                    "session_id": item["session_id"],
                    "seq": item["seq"],
                    "id": item["id"],
                    "started_at": item["started_at"],
                    "ended_at": item["ended_at"] or "",
                    "peak_dbfs": item["peak_dbfs"],
                    "threshold_dbfs": item["threshold_dbfs"],
                    "quality_flags": ";".join(item["quality_flags"]),
                    "unit": CSV_UNIT,
                }
            )
        for item in tags:
            rows.append(
                {
                    "record_type": "tag",
                    "sensor_id": item["sensor_id"] or "",
                    "id": item["id"],
                    "started_at": item["started_at"],
                    "ended_at": item["ended_at"] or "",
                    "label": item["label"],
                    "note": item["note"],
                    "created_at": item["created_at"],
                    "unit": CSV_TAG_UNIT,
                }
            )
        rows.sort(key=lambda r: (r.get("captured_at") or r.get("started_at") or "", r["sensor_id"]))

        buffer = io.StringIO()
        writer = csv.DictWriter(buffer, fieldnames=CSV_COLUMNS, extrasaction="ignore")
        writer.writeheader()
        for row in rows:
            writer.writerow({key: _csv_safe(row.get(key)) for key in CSV_COLUMNS})
        return Response(
            content=buffer.getvalue(),
            media_type="text/csv; charset=utf-8",
            headers={"Content-Disposition": 'attachment; filename="noise-mesh-export.csv"'},
        )

    static_dir = settings.web_dir or WEB_DIST_DIR
    if settings.web_dir is not None and not static_dir.is_dir():
        raise ValueError(f"web_dir does not exist: {static_dir}")
    if static_dir.is_dir():
        app.mount("/", StaticFiles(directory=static_dir, html=True), name="web")

    return app
