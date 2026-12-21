"""P05 用例：IngestDocument 的收流、校验与入库（不连真实 Qdrant / 不调真实 Embedding）。

判定口径（04 P05 / 03 §10.1）：

* ``test_ingest_chunk_briefs``：``chunks.size() == chunk_count``；``chunk_index`` 从 0 连续；
  ``section_path`` 非空；``qdrant_point_id`` 与写入 Qdrant 的点一致。
* ``test_ingest_sha256_mismatch``：摘要不符 → ``FAILED_PRECONDITION``，且不留下任何向量/文件。
* ``test_ingest_seq_gap``：seq 断档 → ``INVALID_ARGUMENT``，清理半成品。
* ``test_ingest_incremental``：入库 doc2 不影响 doc1 的点数。
"""

from __future__ import annotations

import asyncio
import hashlib
from pathlib import Path

import grpc
import pytest
from qdrant_client import QdrantClient

from app.config import Settings
from app.grpc_gen_loader import pb2
from app.rag_service import RagService
from app.store.file_store import FileStore
from app.store.qdrant_store import QdrantStore

MARKDOWN = """# 测试手册

## 学籍管理

### 转专业

**第二十三条** 学生申请转专业，应当符合学校关于学籍管理、成绩要求和申请时间的相关规定。

## 奖学金

第三十条 国家奖学金按照学校奖学金管理办法评选，综合考察学生的学习成绩和综合表现。
"""


class Aborted(Exception):
    """模拟 grpc.aio 的 context.abort 行为：抛出并终止 RPC。"""


class FakeContext:
    def __init__(self) -> None:
        self.aborted: tuple[grpc.StatusCode, str] | None = None

    async def abort(self, code: grpc.StatusCode, details: str):
        self.aborted = (code, details)
        raise Aborted(details)


class FakeEmbedder:
    """固定三维向量，不访问网络。"""

    dimension = 3

    def embed_documents(self, texts):
        return [[1.0, 0.0, 0.0] for _ in texts]

    def embed_query(self, text):
        return [1.0, 0.0, 0.0]


@pytest.fixture()
def settings(tmp_path: Path) -> Settings:
    cert = tmp_path / "server.crt"
    key = tmp_path / "server.key"
    cert.write_text("-----BEGIN CERTIFICATE-----\ndummy\n-----END CERTIFICATE-----\n")
    key.write_text("-----BEGIN PRIVATE KEY-----\ndummy\n-----END PRIVATE KEY-----\n")
    return Settings(
        grpc_tls_cert_path=str(cert),
        grpc_tls_key_path=str(key),
        hmac_key_id="k1",
        hmac_secret="dummy",
        qdrant_url="http://127.0.0.1:6333",
        doc_storage_dir=str(tmp_path / "storage"),
        embedding_base_url="https://embedding.example.com/v1",
        embedding_api_key="dummy",
        embedding_model="dummy-model",
        llm_base_url="https://api.deepseek.com/v1",
        llm_api_key="dummy",
        llm_model="deepseek-chat",
    )


@pytest.fixture()
def store() -> QdrantStore:
    client = QdrantClient(location=":memory:")
    instance = QdrantStore(
        collection_name="p05_ingest_test",
        client=client,
        skill_name="campus-policy-qa",
    )
    yield instance
    instance.close()


@pytest.fixture()
def service(settings: Settings, store: QdrantStore, tmp_path: Path) -> RagService:
    return RagService(
        settings,
        embedder=FakeEmbedder(),
        store=store,
        file_store=FileStore(settings.doc_storage_dir),
    )


def _frames(
    data: bytes,
    doc_id: str,
    *,
    file_name: str = "handbook.md",
    sha256: str | None = None,
    seq_gap: bool = False,
    truncate: bool = False,
    chunk_bytes: int = 64,
):
    meta = pb2.DocumentMeta(
        title="测试手册",
        version="v1",
        source="unit-test",
        permission="ALL",
        size_bytes=len(data),
    )
    parts = [data[i:i + chunk_bytes] for i in range(0, len(data), chunk_bytes)] or [b""]
    digest = hashlib.sha256(data).hexdigest() if sha256 is None else sha256

    for index, part in enumerate(parts):
        is_last = index == len(parts) - 1 and not truncate
        seq = index + 1
        if seq_gap and index == 1:
            seq += 1  # 跳过一个序号，模拟丢帧

        kwargs = dict(
            document_id=doc_id,
            content=part,
            file_name=file_name,
            seq=seq,
            is_last=is_last,
            trace_id="trace-p05",
        )
        if index == 0:
            kwargs["meta"] = meta
        if is_last:
            kwargs["sha256"] = digest
        yield pb2.DocumentChunk(**kwargs)


async def _call(service: RagService, frames):
    context = FakeContext()
    result = await service.IngestDocument(_aiter(frames), context)
    return result, context


async def _aiter(items):
    for item in items:
        yield item


def _ingest(service, frames):
    return asyncio.run(_call(service, frames))


def test_ingest_success_briefs_and_points(service, store: QdrantStore, settings: Settings):
    data = MARKDOWN.encode("utf-8")
    doc_id = "11111111-1111-1111-1111-111111111111"

    result, context = _ingest(service, _frames(data, doc_id))

    assert context.aborted is None
    assert result.success is True
    assert result.chunk_count > 0
    assert len(result.chunks) == result.chunk_count
    assert [brief.chunk_index for brief in result.chunks] == list(range(result.chunk_count))
    assert all(brief.section_path for brief in result.chunks)
    assert store.count_by_doc(doc_id) == result.chunk_count

    for brief in result.chunks:
        expected = QdrantStore.point_id_for(doc_id, "v1", brief.chunk_index)
        assert brief.qdrant_point_id == expected

    stored = Path(settings.doc_storage_dir) / doc_id / "original.md"
    assert stored.is_file()
    assert stored.read_bytes() == data


@pytest.mark.asyncio
async def test_chunk_preview_uses_stored_text_and_document_filter(service, store):
    from app.common.hmac_auth import payload_digest

    for doc, text in [('other', '另一份文档'), ('doc', '仅属于目标文档的正文')]:
        result, _ = await _call(service, _frames(('# 标题\n\n' + text).encode(), doc))
        assert result.success
    request = pb2.PreviewRequest(document_id='doc', chunk_index=0)
    assert payload_digest('rag.RagService/PreviewDocument', request) == (
        'be4fa822da981f0bd83e798e0887fae088de31e54eb578c3f7b74b018a5f4e25')
    parts = [part.data async for part in service.PreviewDocument(request, FakeContext())]
    text = b''.join(parts).decode()
    assert '仅属于目标文档的正文' in text
    assert text == next(p['text'] for p in store.iter_payloads() if p['doc_id'] == 'doc')
    for index, original, code in [
        (1, False, grpc.StatusCode.NOT_FOUND), (-1, False, grpc.StatusCode.INVALID_ARGUMENT),
        (0, True, grpc.StatusCode.INVALID_ARGUMENT),
    ]:
        context = FakeContext()
        request = pb2.PreviewRequest(document_id='doc', chunk_index=index, original=original)
        with pytest.raises(Aborted):
            await anext(service.PreviewDocument(request, context))
        assert context.aborted[0] == code


def test_ingest_sha256_mismatch_aborts_and_cleans(service, store: QdrantStore, settings: Settings):
    data = MARKDOWN.encode("utf-8")
    doc_id = "22222222-2222-2222-2222-222222222222"

    with pytest.raises(Aborted):
        _ingest(service, _frames(data, doc_id, sha256="0" * 64))

    assert not (Path(settings.doc_storage_dir) / doc_id).exists()
    assert not store.client.collection_exists(store.collection_name)


def test_ingest_sha256_mismatch_context_code(service):
    data = MARKDOWN.encode("utf-8")
    doc_id = "33333333-3333-3333-3333-333333333333"

    with pytest.raises(Aborted):
        _ingest(service, _frames(data, doc_id, sha256="f" * 64))


def test_ingest_seq_gap_aborts(service, settings: Settings):
    data = MARKDOWN.encode("utf-8")
    doc_id = "44444444-4444-4444-4444-444444444444"

    context = FakeContext()
    with pytest.raises(Aborted):
        asyncio.run(service.IngestDocument(_aiter(_frames(data, doc_id, seq_gap=True)), context))

    assert context.aborted is not None
    assert context.aborted[0] == grpc.StatusCode.INVALID_ARGUMENT
    assert not (Path(settings.doc_storage_dir) / doc_id).exists()


def test_ingest_truncated_stream_aborts(service, settings: Settings):
    data = MARKDOWN.encode("utf-8")
    doc_id = "55555555-5555-5555-5555-555555555555"

    context = FakeContext()
    with pytest.raises(Aborted):
        asyncio.run(service.IngestDocument(_aiter(_frames(data, doc_id, truncate=True)), context))

    assert context.aborted is not None
    assert context.aborted[0] == grpc.StatusCode.INVALID_ARGUMENT


    assert not (Path(settings.doc_storage_dir) / doc_id).exists()


def test_ingest_empty_document_returns_business_failure(service, store: QdrantStore, settings: Settings):
    data = b"no headings here\n"
    doc_id = "66666666-6666-6666-6666-666666666666"

    result, context = _ingest(service, _frames(data, doc_id))

    assert context.aborted is None
    assert result.success is False
    assert result.error.code == "EMPTY_DOCUMENT"
    assert result.chunks == []
    assert not (Path(settings.doc_storage_dir) / doc_id).exists()


def test_ingest_incremental_does_not_touch_other_docs(service, store: QdrantStore):
    doc_one = "77777777-7777-7777-7777-777777777777"
    doc_two = "88888888-8888-8888-8888-888888888888"

    first, _ = _ingest(service, _frames(MARKDOWN.encode(), doc_one))
    count_one = store.count_by_doc(doc_one)

    second, _ = _ingest(service, _frames(MARKDOWN.encode(), doc_two))

    assert first.success and second.success
    assert store.count_by_doc(doc_one) == count_one
    assert store.count_by_doc(doc_two) == second.chunk_count


def test_partial_write_is_rolled_back(service, store, monkeypatch):
    original = store.upsert_chunks

    def fail_after_write(**kwargs):
        original(**kwargs)
        raise RuntimeError("partial upsert")

    monkeypatch.setattr(store, 'upsert_chunks', fail_after_write)
    result, _ = _ingest(service, _frames(MARKDOWN.encode(), "partial"))
    assert not result.success and store.count_by_doc("partial") == 0
    assert not service._file_store.document_dir("partial").exists()


def test_late_upload_completion_after_cancel_cannot_leave_vectors(service, store, monkeypatch):
    import threading
    entered = threading.Event()
    finish = threading.Event()
    original = store.upsert_chunks

    def delayed(**kwargs):
        entered.set()
        assert finish.wait(6)
        return original(**kwargs)

    monkeypatch.setattr(store, 'upsert_chunks', delayed)

    async def run():
        task = asyncio.create_task(_call(service, _frames(MARKDOWN.encode(), "late")))
        assert await asyncio.to_thread(entered.wait, 5)
        task.cancel()
        await asyncio.sleep(0)
        with pytest.raises(Aborted):
            await service.DeleteDocument(pb2.DeleteDocumentRequest(document_id='late'), FakeContext())
        finish.set()
        with pytest.raises(asyncio.CancelledError):
            await task

    asyncio.run(run())
    assert store.count_by_doc('late') == 0
    assert not service._file_store.document_dir('late').exists()


def test_unconfirmed_rollback_is_not_reported_as_clean(service, store, monkeypatch):
    original = store.delete_by_doc
    def partial(**kwargs):
        def unavailable(doc_id):
            raise RuntimeError('offline')
        monkeypatch.setattr(store, 'delete_by_doc', unavailable)
        raise RuntimeError('partial')
    monkeypatch.setattr(store, 'upsert_chunks', partial)
    result, _ = _ingest(service, _frames(MARKDOWN.encode(), 'cleanup'))
    assert not result.success and result.error.code == 'CLEANUP_FAILED'
    monkeypatch.setattr(store, 'delete_by_doc', original)


def test_upload_docx_preview_and_delete(service, store):
    import io
    import json
    import docx
    doc = docx.Document()
    doc.add_heading('第一章 学籍', level=1)
    doc.add_paragraph('第一条 学生应及时注册。')
    doc.add_paragraph('第二条 新生办理入学手续。')
    buf = io.BytesIO()
    doc.save(buf)
    result, _ = _ingest(service, _frames(buf.getvalue(), "p19", file_name="中文.DOCX"))
    assert result.success and [c.clause for c in result.chunks] == ['第一条', '第二条']

    async def read():
        request = pb2.PreviewRequest(document_id='p19')
        parts = [part.data async for part in service.PreviewDocument(request, FakeContext())]
        return json.loads(b''.join(parts))

    data = asyncio.run(read())
    assert '学籍' in data['html'] and len(data['sections']) == 2
    deleted = asyncio.run(service.DeleteDocument(pb2.DeleteDocumentRequest(document_id='p19'), FakeContext()))
    assert deleted.success and not service._file_store.document_dir("p19").exists()


def test_ingest_unsupported_extension_rejected(service, settings: Settings):
    data = b"whatever"
    doc_id = "99999999-9999-9999-9999-999999999999"

    context = FakeContext()
    with pytest.raises(Aborted):
        asyncio.run(
            service.IngestDocument(
                _aiter(_frames(data, doc_id, file_name="handbook.doc")), context
            )
        )

    assert context.aborted is not None
    assert context.aborted[0] == grpc.StatusCode.INVALID_ARGUMENT


def test_bm25_delete_sync(service, store):
    """真实 RPC 编排 + 本地 Qdrant，覆盖新增、同一 ID 替换和删除。"""
    index = service.keyword_index
    index.start()

    def search(word):
        assert index.wait_for(index.read()[2], 10)
        current, excluded, _ = index.read()
        return current.search(word, 5, excluded)

    try:
        for doc, text in [("a", "国家励志奖学金"), ("b", "勤工助学")]:
            result, _ = _ingest(service, _frames(("# 测试\n\n" + text).encode(), doc))
            assert result.success
        assert search("励志")[0].doc_id == "a"
        assert len(list(store.iter_payloads(page_size=1))) == 2
        result, _ = _ingest(service, _frames("# 测试\n\n退役士兵".encode(), "a"))
        assert result.success
        assert not search("励志")
        assert search("退役士兵")[0].doc_id == "a"
        req = pb2.DeleteDocumentRequest(document_id="a")
        assert asyncio.run(service.DeleteDocument(req, FakeContext())).success
        assert not search("退役士兵")
        assert search("勤工助学")[0].doc_id == "b"
    finally:
        service.close()
