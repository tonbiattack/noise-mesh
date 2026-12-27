"""JSON Schema validation against the repository contracts."""

from __future__ import annotations

import json
from functools import lru_cache
from pathlib import Path
from typing import Any

from jsonschema import Draft202012Validator
from referencing import Registry, Resource


def resolve_schema_dir(contracts_dir: Path | None = None) -> Path:
    if contracts_dir is not None:
        candidate = Path(contracts_dir) / "schema"
        if candidate.is_dir():
            return candidate
        raise RuntimeError(f"schema directory not found: {candidate}")
    candidate = Path(__file__).resolve().parents[2] / "contracts" / "schema"
    if candidate.is_dir():
        return candidate
    raise RuntimeError(f"schema directory not found: {candidate}")


@lru_cache(maxsize=4)
def _validators(schema_dir_str: str) -> dict[str, Draft202012Validator]:
    schema_dir = Path(schema_dir_str)
    schemas = []
    resources = []
    for path in sorted(schema_dir.glob("*.schema.json")):
        schema = json.loads(path.read_text(encoding="utf-8"))
        schemas.append((path.name, schema))
        resources.append((schema["$id"], Resource.from_contents(schema)))
    registry = Registry().with_resources(resources)
    return {name: Draft202012Validator(schema, registry=registry) for name, schema in schemas}


def validate_document(schema_name: str, document: Any, contracts_dir: Path | None = None) -> list[str]:
    validator = _validators(str(resolve_schema_dir(contracts_dir)))[schema_name]
    errors = sorted(validator.iter_errors(document), key=lambda e: list(e.path))
    return [f"{'/'.join(str(p) for p in error.path) or '$'}: {error.message}" for error in errors]
