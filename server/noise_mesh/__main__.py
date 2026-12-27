"""Command-line entry point: python -m noise_mesh [--host HOST --port PORT --ssl-certfile CERT --ssl-keyfile KEY]."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

import uvicorn

from .app import create_app
from .config import Settings, validate_bind


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="noise-mesh-server", description="Noise Mesh PC server")
    parser.add_argument("--host", default="127.0.0.1", help="Bind address. Non-loopback requires TLS.")
    parser.add_argument("--port", type=int, default=8080, help="Bind port.")
    parser.add_argument("--db", type=Path, default=None, help="SQLite database path.")
    parser.add_argument(
        "--web-dir",
        type=Path,
        default=None,
        help="Directory containing the built web dashboard (web/dist).",
    )
    parser.add_argument("--ssl-certfile", default=None, help="TLS certificate file.")
    parser.add_argument("--ssl-keyfile", default=None, help="TLS private key file.")
    parser.add_argument(
        "--admin-token",
        default=None,
        help="Admin bearer token. Prefer NOISE_MESH_ADMIN_TOKEN or the generated admin-token.txt.",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    try:
        validate_bind(args.host, args.ssl_certfile, args.ssl_keyfile)
    except ValueError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 2
    settings_kwargs: dict = {}
    if args.db is not None:
        settings_kwargs["db_path"] = args.db
    if args.admin_token:
        settings_kwargs["admin_token"] = args.admin_token
    if args.web_dir is not None:
        settings_kwargs["web_dir"] = args.web_dir
    settings = Settings(**settings_kwargs)
    app = create_app(settings)
    uvicorn.run(
        app,
        host=args.host,
        port=args.port,
        ssl_certfile=args.ssl_certfile,
        ssl_keyfile=args.ssl_keyfile,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
