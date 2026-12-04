"""P06 测试共用 fixture。"""

from __future__ import annotations

from pathlib import Path

import pytest

from app.config import Settings


@pytest.fixture()
def settings_factory(tmp_path: Path):
    """构造一份不依赖真实外部服务的 Settings（证书/私钥用真实临时文件）。"""

    cert = tmp_path / "server.crt"
    key = tmp_path / "server.key"
    cert.write_text("-----BEGIN CERTIFICATE-----\ndummy\n-----END CERTIFICATE-----\n")
    key.write_text("-----BEGIN PRIVATE KEY-----\ndummy\n-----END PRIVATE KEY-----\n")

    def _make(**overrides) -> Settings:
        values = {
            "grpc_tls_cert_path": str(cert),
            "grpc_tls_key_path": str(key),
            "hmac_key_id": "k1",
            "hmac_secret": "dummy",
            "qdrant_url": "http://127.0.0.1:6333",
            "embedding_base_url": "https://embedding.example.com/v1",
            "embedding_api_key": "dummy",
            "embedding_model": "dummy-model",
            "llm_base_url": "https://llm.example.com/v1",
            "llm_api_key": "dummy-llm-key",
            "llm_model": "glm-test",
            "models_config_path": str(tmp_path / "missing-models.yaml"),
        }
        values.update(overrides)
        return Settings(**values)

    return _make
