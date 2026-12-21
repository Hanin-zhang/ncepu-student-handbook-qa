"""单进程低频更新。构建线程从不修改已发布的分词器、分块或统计量。"""
from contextlib import contextmanager
import logging
from pathlib import Path
import threading
import time

from app.rag.ingest import CleanupFailed
from app.rag.keyword_retriever import KeywordRetriever
from app.store.file_store import _safe_doc_id

logger = logging.getLogger(__name__)


class BM25Store:
    def __init__(self, get_store, settings):
        self._get_store = get_store
        self._settings = settings
        self._cv = threading.Condition()
        self._generation = 0
        self._published = -1
        self._snapshot = None
        self._dirty = set()
        self._writing = set()
        # 清理失败时 Qdrant 可能仍留有点，重启后也不能将其重新发布。
        self._blocked_dir = Path(settings.doc_storage_dir) / "@bm25-blocked"
        self._failed = {f.name for f in self._blocked_dir.glob("*") if f.is_file()}
        self._closed = False
        self._worker = None
        self._trigger = Path(settings.doc_storage_dir) / ".bm25-reindex"

    def start(self):
        with self._cv:
            if self._worker is None and not self._closed:
                self._worker = threading.Thread(target=self._run, name="bm25-rebuild", daemon=True)
                self._worker.start()

    def refresh(self):
        with self._cv:
            self._generation += 1
            self._cv.notify_all()
            return self._generation

    def wait_for(self, generation, timeout):
        with self._cv:
            return self._cv.wait_for(lambda: self._published >= generation, timeout)

    @contextmanager
    def changing(self, doc_id, *, deleting=False):
        """写入前屏蔽旧关键词，整个写入/补偿结束后再允许发布。"""
        marker = self._blocked_dir / _safe_doc_id(doc_id)
        with self._cv:
            if doc_id in self._writing:
                raise RuntimeError("同一文档正在变更")
            self._writing.add(doc_id)
            self._dirty.add(doc_id)
            self._generation += 1
        try:
            yield
        except BaseException as exc:
            # 解析或向量化在删旧点之前失败时，仍应保留原文档。
            if deleting or isinstance(exc, CleanupFailed):
                with self._cv:
                    self._failed.add(doc_id)
                try:
                    self._blocked_dir.mkdir(parents=True, exist_ok=True)
                    marker.touch()
                except OSError:
                    logger.error("清理失败标记未持久化，重启前需核对残留点 doc_id=%s", doc_id)
            raise
        else:
            if doc_id in self._failed:
                marker.unlink(missing_ok=True)
                with self._cv:
                    self._failed.discard(doc_id)
        finally:
            with self._cv:
                self._writing.remove(doc_id)
                self._generation += 1
                self._cv.notify_all()

    def read(self):
        with self._cv:
            return self._snapshot, frozenset(self._dirty | self._failed), self._generation

    def validate(self, snapshot, generation, vectors, keywords):
        """检索跨越写入时再次过滤。只持锁做版本检查和小候选集过滤。"""
        with self._cv:
            blocked = self._writing | self._failed
            if generation != self._generation:
                # 若同时跨过发布边界，旧候选已无法用新快照的 dirty 集校验。
                if snapshot is not self._snapshot:
                    return None
                blocked |= self._dirty
            return ([c for c in vectors if c.doc_id not in blocked],
                    [c for c in keywords if c.doc_id not in blocked and c.doc_id not in self._dirty])

    def _marker(self):
        try:
            return self._trigger.stat().st_mtime_ns
        except OSError:
            return None

    def _run(self):
        marker = self._marker()
        while True:
            with self._cv:
                while not self._closed and (self._writing or self._published == self._generation):
                    self._cv.wait(timeout=2)
                    current = self._marker()
                    if current != marker:
                        marker = current
                        self._generation += 1
                if self._closed:
                    return
                generation = self._generation
                failed = frozenset(self._failed)
            start = time.monotonic()
            try:
                payloads = self._get_store().iter_payloads()
                new = KeywordRetriever((p for p in payloads if p["doc_id"] not in failed), self._settings)
            except Exception as exc:
                logger.warning("BM25 重建失败 generation=%d type=%s，保留旧快照",
                               generation, type(exc).__name__)
                with self._cv:
                    self._cv.wait_for(lambda: self._closed or generation != self._generation, timeout=10)
                continue
            with self._cv:
                if self._closed:
                    return
                if generation != self._generation or self._writing:
                    continue
                old, self._snapshot = self._snapshot, new
                self._published = generation
                self._dirty.clear()
                self._cv.notify_all()
            # 大对象的释放也放在读锁之外。
            del old
            logger.info("BM25 已切换 generation=%d chunks=%d elapsed_ms=%d", generation,
                        len(new.chunks), (time.monotonic() - start) * 1000)

    def close(self):
        with self._cv:
            self._closed = True
            self._cv.notify_all()
        if self._worker:
            self._worker.join()
