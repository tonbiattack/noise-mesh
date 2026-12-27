"""Contract validation utilities for Noise Mesh v1 JSON Schema and fixtures."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any

from jsonschema import Draft202012Validator
from referencing import Registry, Resource

CONTRACTS_DIR = Path(__file__).resolve().parent
SCHEMA_DIR = CONTRACTS_DIR / "schema"
FIXTURE_DIR = CONTRACTS_DIR / "fixtures"


def load_schema(name: str) -> dict[str, Any]:
    """Load a top-level schema file (e.g. 'pair-request.schema.json')."""
    return json.loads((SCHEMA_DIR / name).read_text(encoding="utf-8"))


def build_registry() -> Registry:
    """Register every top-level schema by its $id so relative $ref resolves."""
    resources = []
    for path in sorted(SCHEMA_DIR.glob("*.schema.json")):
        schema = json.loads(path.read_text(encoding="utf-8"))
        resources.append((schema["$id"], Resource.from_contents(schema)))
    return Registry().with_resources(resources)


def validator_for(schema_file: str | None = None, ref: str | None = None) -> Draft202012Validator:
    """Return a validator for a whole schema file or a #/$defs ref in it."""
    registry = build_registry()
    schema = load_schema(schema_file or "common.schema.json")
    if ref:
        prefix = schema["$id"]
        target = {"$ref": f"{prefix}{ref}"}
    else:
        target = schema
    return Draft202012Validator(target, registry=registry)


def load_fixture(relative_path: str) -> Any:
    return json.loads((FIXTURE_DIR / relative_path).read_text(encoding="utf-8"))


def validate_fixture(relative_path: str, schema_file: str | None = None, ref: str | None = None) -> list[str]:
    """Validate a fixture and return a list of error messages (empty when valid)."""
    validator = validator_for(schema_file, ref)
    return [error.message for error in sorted(validator.iter_errors(load_fixture(relative_path)), key=lambda e: list(e.path))]
