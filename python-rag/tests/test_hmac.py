"""P16：固定跨语言样例、真实 gRPC 拦截链与单实例 nonce 生命周期。"""
import asyncio
from contextlib import asynccontextmanager
import hashlib
import json
import logging
from pathlib import Path
import time
from unittest.mock import Mock

import grpc
import pytest

from app.common.hmac_auth import canonical, payload_digest, sign, signed_metadata
from app.common.nonce_cache import NonceCache
from app.grpc_gen_loader import pb2, pb2_grpc
from app.interceptors import HmacInterceptor, TraceLogInterceptor
from app.rag_service import RagService

SECRET = "only-used-in-auth-tests"
TRACE = "p16.trace-A"
HEALTH = "rag.RagService/HealthCheck"
UPLOAD = "rag.RagService/IngestDocument"


def test_hmac_canonical_golden():
    fixture = Path(__file__).resolve().parents[2] / "testdata/hmac_golden.json"
    data = json.loads(fixture.read_text(encoding="utf-8"))
    types = {"HealthCheck": pb2.HealthRequest, "Chat": pb2.ChatRequest,
             "IngestDocument": pb2.DocumentChunk, "DeleteDocument": pb2.DeleteDocumentRequest}
    assert len(data["cases"]) == 5
    for case in data["cases"]:
        method = "rag.RagService/" + case["method"]
        request = types[case["method"]].FromString(bytes.fromhex(case["proto_hex"]))
        assert request.trace_id == data["trace"]
        digest = payload_digest(method, request, case["file_sha256"])
        assert digest == case["digest"]
        text = canonical(method, data["timestamp"], data["nonce"], request.trace_id, digest)
        assert text == case["canonical"]
        assert sign(data["secret"], text) == case["signature"]


def test_nonce_cache_ttl_evict():
    async def run():
        clock = Mock(return_value=0)
        cache = NonceCache(121, 1, clock)
        assert sum(await asyncio.gather(*(cache.consume("N") for _ in range(30)))) == 1
        clock.return_value = 120
        with pytest.raises(OverflowError):
            await cache.consume("new")
        assert not await cache.consume("N")
        clock.return_value = 121
        assert await cache.consume("new")
    asyncio.run(run())


@asynccontextmanager
async def server_for(settings_factory, tmp_path, **options):
    settings = settings_factory(hmac_secret=SECRET, doc_storage_dir=str(tmp_path / "files"), **options)
    service = RagService(settings)
    service._process_document = Mock(side_effect=AssertionError("must not reach indexing"))
    server = grpc.aio.server(interceptors=[TraceLogInterceptor(), HmacInterceptor(settings)])
    pb2_grpc.add_RagServiceServicer_to_server(service, server)
    port = server.add_insecure_port("127.0.0.1:0")
    await server.start()
    try:
        async with grpc.aio.insecure_channel(f"127.0.0.1:{port}") as channel:
            yield pb2_grpc.RagServiceStub(channel), service
    finally:
        await server.stop(0)


def test_auth_failure_replay_and_redaction(settings_factory, tmp_path, caplog):
    caplog.set_level(logging.INFO)
    req = pb2.HealthRequest(trace_id=TRACE)
    metadata = signed_metadata(HEALTH, req, "k1", SECRET)
    signature = dict(metadata)["x-signature"]

    async def run():
        async with server_for(settings_factory, tmp_path, nonce_cache_max=1) as (stub, _):
            async def reject(headers, message, request=req, code=grpc.StatusCode.UNAUTHENTICATED):
                with pytest.raises(grpc.aio.AioRpcError) as exc:
                    await stub.HealthCheck(request, metadata=headers, timeout=5)
                assert exc.value.code() == code
                assert message in exc.value.details()

            await reject(metadata[:-1], "missing")
            await reject(metadata + metadata[:1], "duplicate")
            for field, value, reason in [
                ("x-signature", "0" * 64, "signature"),
                ("x-key-id", "unknown", "invalid"),
                ("x-nonce", "wrong", "invalid"),
                ("x-request-id", "other", "trace mismatch"),
                ("x-timestamp", str(int(time.time()) - 300), "clock skew"),
                ("x-timestamp", str(int(time.time()) + 300), "clock skew"),
            ]:
                await reject(tuple((dict(metadata) | {field: value}).items()), reason)
            await reject(metadata, "signature", pb2.HealthRequest(trace_id=TRACE, deep=True))
            # 上述失败均不能提前占用 nonce。
            assert (await stub.HealthCheck(req, metadata=metadata, timeout=5)).healthy
            await reject(metadata, "replay")
            await reject(signed_metadata(HEALTH, req, "k1", SECRET), "full",
                         code=grpc.StatusCode.RESOURCE_EXHAUSTED)
            await reject(metadata, "replay")

    asyncio.run(run())
    assert SECRET not in caplog.text and signature not in caplog.text
    assert "UNAUTHENTICATED" in caplog.text


def test_clock_window_and_config(settings_factory, tmp_path, monkeypatch):
    from pydantic import ValidationError
    for options in ({"hmac_secret": " "}, {"hmac_clock_skew_seconds": 0},
                    {"hmac_key_id": "bad id"}, {"nonce_cache_max": 0}):
        with pytest.raises(ValidationError):
            settings_factory(**options)

    async def run():
        async with server_for(settings_factory, tmp_path, hmac_clock_skew_seconds=60) as (stub, _):
            req = pb2.HealthRequest(trace_id=TRACE)
            now = 1764172800
            clock = Mock(wraps=time)
            clock.time.return_value = now
            monkeypatch.setattr("app.interceptors.time", clock)
            for offset in (-61, -60, 60, 61):
                timestamp = str(now + offset)
                nonce = f"{100 + offset:032x}"
                message = canonical(HEALTH, timestamp, nonce, TRACE, payload_digest(HEALTH, req))
                metadata = (("x-key-id", "k1"), ("x-request-id", TRACE), ("x-timestamp", timestamp),
                            ("x-nonce", nonce), ("x-signature", sign(SECRET, message)))
                call = stub.HealthCheck(req, metadata=metadata, timeout=5)
                if abs(offset) <= 60:
                    assert (await call).healthy
                else:
                    with pytest.raises(grpc.aio.AioRpcError) as exc:
                        await call
                    assert exc.value.details() == "clock skew"
    asyncio.run(run())


def test_chat_fields_and_delete_rejected_before_business(settings_factory, tmp_path):
    async def run():
        async with server_for(settings_factory, tmp_path) as (stub, service):
            service._get_registry = Mock(side_effect=AssertionError("must not invoke model"))
            unsigned = pb2.ChatRequest(trace_id=TRACE, question="转专业？")
            headers = signed_metadata("rag.RagService/Chat", unsigned, "k1", SECRET)
            for changes in [dict(memory_enabled=True), dict(model_id="other"), dict(user_roles=["ADMIN"]),
                            dict(history=[pb2.HistoryTurn(role="user", content="补充")]),
                            dict(retrieval=pb2.RetrievalOptions(top_k=9)),
                            dict(banned_words=[pb2.BannedWord(word="x")])]:
                req = pb2.ChatRequest(trace_id=TRACE, question=unsigned.question, **changes)
                with pytest.raises(grpc.aio.AioRpcError) as exc:
                    await stub.Chat(req, metadata=headers, timeout=5).read()
                assert exc.value.code() == grpc.StatusCode.UNAUTHENTICATED
            service._get_registry.assert_not_called()
            req = pb2.DeleteDocumentRequest(document_id="doc", operator_id="one", trace_id=TRACE)
            headers = signed_metadata("rag.RagService/DeleteDocument", req, "k1", SECRET)
            req.operator_id = "two"
            with pytest.raises(grpc.aio.AioRpcError) as exc:
                await stub.DeleteDocument(req, metadata=headers, timeout=5)
            assert exc.value.code() == grpc.StatusCode.UNAUTHENTICATED
    asyncio.run(run())


def test_upload_auth_before_write_and_digest_before_indexing(settings_factory, tmp_path):
    async def run():
        async with server_for(settings_factory, tmp_path) as (stub, service):
            sha = hashlib.sha256(b"abc").hexdigest()
            original = tmp_path / "files" / "doc" / "original.md"
            for failure in ("missing", "meta", "last", "bytes", "trace"):
                first = pb2.DocumentChunk(document_id="doc", file_name="f.md", trace_id=TRACE,
                                          seq=1, content=b"a", meta=pb2.DocumentMeta(size_bytes=3))
                last = pb2.DocumentChunk(document_id="doc", trace_id=TRACE, seq=2, content=b"bc",
                                         is_last=True, sha256=sha)
                headers = signed_metadata(UPLOAD, first, "k1", SECRET, sha)
                code = grpc.StatusCode.UNAUTHENTICATED
                if failure == "missing":
                    headers = headers[:-1]
                elif failure == "meta":
                    first.meta.permission = "changed"
                else:
                    original.parent.mkdir(parents=True, exist_ok=True)
                    original.write_bytes(b"before")
                    code = grpc.StatusCode.FAILED_PRECONDITION
                    if failure == "last":
                        last.sha256 = "0" * 64
                    elif failure == "bytes":
                        last.content = b"zz"
                    elif failure == "trace":
                        last.trace_id = "other"
                        code = grpc.StatusCode.INVALID_ARGUMENT
                with pytest.raises(grpc.aio.AioRpcError) as exc:
                    await stub.IngestDocument(iter([first, last]), metadata=headers, timeout=5)
                assert exc.value.code() == code, (failure, exc.value.details())
                if failure in ("missing", "meta"):
                    assert not original.parent.exists()
                else:
                    assert original.read_bytes() == b"before"
                assert not list(tmp_path.rglob("*.part"))
            service._process_document.assert_not_called()
    asyncio.run(run())
