from __future__ import annotations

from noise_mesh.__main__ import main
from noise_mesh.config import validate_bind


def test_cli_rejects_non_loopback_without_tls():
    assert main(["--host", "0.0.0.0"]) == 2


def test_cli_rejects_partial_tls(tmp_path):
    cert = tmp_path / "cert.pem"
    cert.write_text("x")
    assert main(["--host", "0.0.0.0", "--ssl-certfile", str(cert)]) == 2
