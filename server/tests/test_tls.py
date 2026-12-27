from __future__ import annotations

import ipaddress
import socket
import ssl
import threading
import time
import urllib.error
import urllib.request
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest
import uvicorn
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import NameOID

from noise_mesh.app import create_app
from noise_mesh.config import Settings, validate_bind


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def _write_self_signed_cert(directory: Path) -> tuple[Path, Path]:
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    subject = issuer = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "localhost")])
    now = datetime.now(timezone.utc)
    cert = (
        x509.CertificateBuilder()
        .subject_name(subject)
        .issuer_name(issuer)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - timedelta(days=1))
        .not_valid_after(now + timedelta(days=1))
        .add_extension(
            x509.SubjectAlternativeName(
                [x509.DNSName("localhost"), x509.IPAddress(ipaddress.ip_address("127.0.0.1"))]
            ),
            critical=False,
        )
        .sign(key, hashes.SHA256())
    )
    cert_path = directory / "cert.pem"
    key_path = directory / "key.pem"
    cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    key_path.write_bytes(
        key.private_bytes(
            serialization.Encoding.PEM,
            serialization.PrivateFormat.TraditionalOpenSSL,
            serialization.NoEncryption(),
        )
    )
    return cert_path, key_path


def test_validate_bind_requires_both_files(tmp_path):
    cert, key = _write_self_signed_cert(tmp_path)
    validate_bind("0.0.0.0", cert, key)
    with pytest.raises(ValueError):
        validate_bind("0.0.0.0", cert, None)


def test_https_server_accepts_trusted_cert_and_rejects_untrusted(tmp_path):
    cert, key = _write_self_signed_cert(tmp_path)
    settings = Settings(db_path=tmp_path / "noise_mesh.db", admin_token="admin-token-0123456789")
    app = create_app(settings)
    port = _free_port()
    config = uvicorn.Config(
        app, host="127.0.0.1", port=port, ssl_certfile=str(cert), ssl_keyfile=str(key), log_level="error"
    )
    server = uvicorn.Server(config)
    thread = threading.Thread(target=server.run, daemon=True)
    thread.start()
    try:
        trust = ssl.create_default_context(cafile=str(cert))
        url = f"https://127.0.0.1:{port}/health"
        deadline = time.time() + 10
        last_error: Exception | None = None
        while time.time() < deadline:
            try:
                with urllib.request.urlopen(url, context=trust, timeout=1) as response:
                    assert response.status == 200
                    break
            except (urllib.error.URLError, ssl.SSLError, OSError) as exc:
                last_error = exc
                time.sleep(0.1)
        else:  # pragma: no cover
            pytest.fail(f"server did not start: {last_error}")

        # Without the local CA the certificate must be rejected.
        with pytest.raises((urllib.error.URLError, ssl.SSLError)):
            urllib.request.urlopen(url, context=ssl.create_default_context(), timeout=2)
    finally:
        server.should_exit = True
        thread.join(timeout=5)
