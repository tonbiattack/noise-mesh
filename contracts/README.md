# Noise Mesh contracts (API / data contract v1)

JSON Schema (draft 2020-12) and test fixtures shared by `server/`, `web/` and `android/`.
The specification is [docs/SPEC.md](../docs/SPEC.md).

- Schema: `schema/*.schema.json`
- Fixtures: `fixtures/valid/*.json` (must validate), `fixtures/invalid/*.json` (must not validate against their paired schema; mapping below)
- All timestamps are UTC ISO 8601 with a trailing `Z`.
- All values labelled `*_dbfs` are uncalibrated digital relative levels (dBFS). They are not dB SPL / dBA.
- No raw audio is part of any contract.

## Endpoints covered

| Endpoint | Request schema | Response schema |
|---|---|---|
| POST /api/v1/pair | `pair-request.schema.json` | `pair-response.schema.json` |
| POST /api/v1/ingest | `ingest-request.schema.json` | `ingest-response.schema.json` |

Common definitions are in `common.schema.json#/$defs/*`.

## Invalid fixture mapping

| Fixture | Target schema |
|---|---|
| `pair-request-bad-code.json` | `pair-request.schema.json` |
| `pair-response-extra-field.json` | `pair-response.schema.json` |
| `measurement-*.json` | `common.schema.json#/$defs/measurement` |
| `event-bad-uuid.json` | `common.schema.json#/$defs/event` |
| `heartbeat-bad-sampling-state.json` | `common.schema.json#/$defs/heartbeat` |
| `ingest-request-*.json` | `ingest-request.schema.json` |

Server-side rules that JSON Schema cannot express are enforced and tested in `server/`:
total items per ingest batch ≤ 300, request body ≤ 1 MiB, `end_dbfs <= start_dbfs`, rate limiting,
permission checks, idempotency and clock-anomaly flags.
