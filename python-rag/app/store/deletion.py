"""单进程删除入口。工作线程持有文档的执行资格，RPC 取消不会提前释放它。"""

from __future__ import annotations

import asyncio
from contextlib import nullcontext
import logging
import threading
from concurrent.futures import ThreadPoolExecutor
from typing import Callable, TYPE_CHECKING

from app.grpc_gen_loader import pb2
from app.store.file_store import FileStore

if TYPE_CHECKING:
    from app.store.qdrant_store import QdrantStore

logger = logging.getLogger(__name__)


class DeleteBusy(Exception):
    """同一文档已在队列或正在清理。"""


class DeleteQueueFull(Exception):
    """两个工作位及 20 个等待位已满。"""


class DocumentDeletionPool:
    WORKERS = 2
    WAITING = 20

    def __init__(self, get_store: Callable[[], QdrantStore], files: FileStore, index=None):
        self._index = index
        self._store = get_store
        self._files = files
        self._executor = ThreadPoolExecutor(max_workers=self.WORKERS, thread_name_prefix="doc-delete")
        self._lock = threading.Lock()
        self._pending: set[str] = set()

    async def delete(self, doc_id: str, trace: str) -> pb2.OperationResult:
        # ThreadPoolExecutor 内部 FIFO 不限长，在提交前原子限制总在途数。
        with self._lock:
            if doc_id in self._pending:
                raise DeleteBusy
            if len(self._pending) >= self.WORKERS + self.WAITING:
                raise DeleteQueueFull
            self._pending.add(doc_id)
        cancelled = threading.Event()

        def run():
            if not cancelled.is_set():
                return self._clean(doc_id, trace)

        try:
            future = self._executor.submit(run)
        except RuntimeError:
            self._release(doc_id)
            raise
        future.add_done_callback(lambda _: self._release(doc_id))
        # 不提前释放排队名额，否则反复取消会让执行器积压大量空任务。
        # 尚未开始的任务出队时跳过，已开始的同步 IO 保持互斥直到线程实际完成。
        try:
            return await asyncio.shield(asyncio.wrap_future(future))
        except asyncio.CancelledError:
            cancelled.set()
            raise

    def _release(self, doc_id: str) -> None:
        with self._lock:
            self._pending.discard(doc_id)

    def _clean(self, doc_id: str, trace: str) -> pb2.OperationResult:
        code = "VECTOR_DELETE_FAILED"
        try:
            with self._index.changing(doc_id, deleting=True) if self._index else nullcontext():
                store = self._store()
                count = store.count_by_doc(doc_id)
                if count:
                    store.delete_by_doc(doc_id)
                    if store.count_by_doc(doc_id) != 0:
                        raise RuntimeError("清理后仍有向量残留")
                code = "FILE_DELETE_FAILED"
                self._files.remove_document(doc_id)
        except Exception:
            logger.exception("删除失败 doc_id=%s trace_id=%s code=%s", doc_id, trace, code)
            message = "向量清理未完成" if code == "VECTOR_DELETE_FAILED" else "原文件清理未完成"
            return pb2.OperationResult(
                success=False, message=message, trace_id=trace,
                error=pb2.ErrorInfo(code=code, message=message, retryable=False),
            )
        return pb2.OperationResult(success=True, message="删除完成", affected_chunks=count, trace_id=trace)

    def close(self) -> None:
        self._executor.shutdown(wait=True, cancel_futures=True)
