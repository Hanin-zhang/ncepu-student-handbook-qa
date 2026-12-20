"""删除失败须显式上报；异步请求取消不等于后台清理已经结束。"""

import asyncio
import threading
from unittest.mock import Mock

import pytest

from app.store.deletion import DeleteBusy, DeleteQueueFull, DocumentDeletionPool
from app.store.file_store import FileStore


@pytest.fixture
def storage(tmp_path):
    files = FileStore(tmp_path)
    folder = files.document_dir("policy")
    folder.mkdir()
    (folder / "original.md").write_text("fixture", encoding="utf-8")
    store = Mock()
    pool = DocumentDeletionPool(lambda: store, files)
    try:
        yield pool, store, files, folder
    finally:
        pool.close()


@pytest.mark.asyncio
async def test_delete_idempotent(storage):
    pool, store, files, folder = storage
    other = files.document_dir("other")
    other.mkdir()
    store.count_by_doc.side_effect = [3, 0, 0]
    first = await pool.delete("policy", "trace1")
    second = await pool.delete("policy", "trace2")
    assert first.success and first.affected_chunks == 3 and first.trace_id == "trace1"
    assert second.success and second.affected_chunks == 0 and second.trace_id == "trace2"
    assert not folder.exists() and other.exists()
    store.delete_by_doc.assert_called_once_with("policy")


@pytest.mark.asyncio
@pytest.mark.parametrize("remaining", [1, OSError("offline")])
async def test_vector_failure_preserves_original(storage, remaining):
    pool, store, _, folder = storage
    store.count_by_doc.side_effect = [2, remaining]
    result = await pool.delete("policy", "t")
    assert not result.success and result.error.code == "VECTOR_DELETE_FAILED"
    assert (folder / "original.md").is_file()
    store.delete_by_doc.assert_called_once_with("policy")


@pytest.mark.asyncio
async def test_file_failure_requires_manual_retry(storage, monkeypatch):
    pool, store, _, folder = storage
    store.count_by_doc.side_effect = [2, 0, 0]
    with monkeypatch.context() as patch:
        remove = Mock(side_effect=PermissionError("private file path"))
        patch.setattr("app.store.file_store.shutil.rmtree", remove)
        result = await pool.delete("policy", "t1")
        assert not result.success and result.error.code == "FILE_DELETE_FAILED"
        assert "private" not in result.message
        assert remove.call_count == 1 and folder.exists()
    retry = await pool.delete("policy", "t2")
    assert retry.success and retry.affected_chunks == 0 and not folder.exists()
    store.delete_by_doc.assert_called_once_with("policy")


@pytest.mark.asyncio
async def test_two_workers_bounded_queue_and_cancellation(storage):
    pool, store, _, _ = storage
    release = threading.Event()
    started = threading.Barrier(3, timeout=5)

    def block(doc_id):
        if doc_id in ("a", "b"):
            started.wait()
            assert release.wait(10)
        return 0

    store.count_by_doc.side_effect = block
    running = [asyncio.create_task(pool.delete(doc, doc)) for doc in ("a", "b")]
    waiting = []
    try:
        await asyncio.to_thread(started.wait)
        waiting = [asyncio.create_task(pool.delete(str(i), str(i))) for i in range(20)]
        await asyncio.sleep(0)
        assert store.count_by_doc.call_count == 2
        with pytest.raises(DeleteQueueFull):
            await pool.delete("extra", "t")
        running[0].cancel()
        with pytest.raises(asyncio.CancelledError):
            await running[0]
        with pytest.raises(DeleteBusy):
            await pool.delete("a", "retry")
        waiting[0].cancel()
        with pytest.raises(asyncio.CancelledError):
            await waiting[0]
        with pytest.raises(DeleteQueueFull):
            await pool.delete("extra", "t2")
    finally:
        release.set()
        await asyncio.gather(*running, *waiting, return_exceptions=True)
    assert running[1].result().success and all(job.result().success for job in waiting[1:])
    assert store.count_by_doc.call_count == 21
    assert not store.delete_by_doc.called
