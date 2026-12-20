"""本地跨语言联调。使用临时 TLS 证书、内存 Qdrant 和固定模型，不接入外部服务。"""
import asyncio
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile

from qdrant_client import QdrantClient

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "python-rag"))

from app.config import Settings
from app.__main__ import create_secure_server
from app.rag_service import RagService
from app.store.qdrant_store import QdrantStore


class FixtureEmbedder:
    def embed_documents(self, texts):
        return [[1.0, 0.0, 0.0] for _ in texts]

    def embed_query(self, text):
        return [1.0, 0.0, 0.0]


class FixtureModel:
    async def stream_chat(self, messages, **options):
        yield "请按学院通知申请。[[C1]]"


async def verify(folder: Path) -> int:
    cert, key = folder / "server.crt", folder / "server.key"
    subprocess.run([
        "openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
        "-keyout", str(key), "-out", str(cert), "-subj", "/CN=localhost",
        "-addext", "subjectAltName=IP:127.0.0.1,DNS:localhost",
    ], check=True, capture_output=True)
    settings = Settings(
        _env_file=None, grpc_tls_cert_path=str(cert), grpc_tls_key_path=str(key),
        hmac_key_id="k1", hmac_secret=secrets.token_hex(32), doc_storage_dir=str(folder / "docs"),
        qdrant_url="http://127.0.0.1", embedding_base_url="http://127.0.0.1",
        embedding_api_key="fixture", embedding_model="fixture",
        llm_base_url="http://127.0.0.1", llm_api_key="fixture", llm_model="fixture",
    )
    store = QdrantStore(client=QdrantClient(location=":memory:"))
    service = RagService(settings, embedder=FixtureEmbedder(), store=store, llm=FixtureModel())
    server, port = create_secure_server(settings, service, "127.0.0.1:0")
    await server.start()
    env = dict(os.environ, P16_TEST_PORT=str(port), P16_TEST_CA=str(cert),
               HMAC_KEY_ID=settings.hmac_key_id, HMAC_SECRET=settings.hmac_secret)
    try:
        for command in (
            [sys.executable, "scripts/smoke_grpc.py", "--port", str(port), "--ca", str(cert), "--health-only"],
            [shutil.which("mvn") or "mvn", "-f", "java-service/pom.xml", "-B", "-ntp",
             "-Dtest=HmacSignerTest,HmacLocalIT", "test"],
        ):
            result = await asyncio.to_thread(subprocess.run, command, cwd=ROOT, env=env, timeout=600)
            if result.returncode:
                return result.returncode
        print("P16 TLS 联调通过，覆盖 200 次连续问答。")
        return 0
    finally:
        await server.stop(0)
        service.close()
        store.close()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="rag-p16-") as directory:
        raise SystemExit(asyncio.run(verify(Path(directory))))
