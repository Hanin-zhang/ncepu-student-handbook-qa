"""P20 算法、重建并发与 VECTOR 回退。所有竞态通过 Event 排序。"""
import asyncio
from contextlib import contextmanager
from dataclasses import replace
import threading
from unittest.mock import AsyncMock, Mock

import pytest

from app.rag.hybrid_retriever import HybridRetriever
from app.rag.ingest import CleanupFailed
from app.rag.keyword_retriever import KeywordRetriever
from app.rag.retriever import RetrievalError, VectorRetriever
from app.rag.rrf import fuse
from app.store.bm25_store import BM25Store


def payload(doc="a", text="国家励志奖学金申请条件", idx=0):
    return dict(doc_id=doc, version="v1", chunk_index=idx, text=text,
                title="手册", section_path="制度", permission="ALL")


def test_bm25_keyword_hit(settings_factory):
    index = KeywordRetriever([payload(), payload("b", "国家奖学金"),
                              payload("c", "第十二条 资助标准每年3700元")], settings_factory())
    search = lambda text: index.search(text, 5, frozenset())
    assert search("国家励志奖学金")[0].doc_id == "a"
    assert search("第 12 条")[0].doc_id == "c"
    assert search("3700")[0].doc_id == "c"
    assert not search("不存在xyz987")
    assert not index.search("3700", 5, frozenset({"c"}))
    with pytest.raises(ValueError):
        KeywordRetriever([payload(), payload()], settings_factory())


def test_rrf_fusion_order():
    a = VectorRetriever.from_payload(payload(), 0.91)
    b = replace(a, doc_id="b", score=0.75)
    c = replace(a, chunk_index=1, score=100)
    d = replace(a, version="v2", score=20)
    merged = fuse([a, a, b], [replace(b, score=999), c, d], 60, 10)
    assert [x.key for x in merged] == [b.key, a.key, c.key, d.key]
    assert merged[0].score == pytest.approx(1 / 62 + 1 / 61)
    assert (merged[0].vector_score, merged[0].bm25_score) == (0.75, 999)
    assert fuse([a], [c], 1, 1)[0].key == a.key
    assert fuse([a], [a], 1, 1, 0.4)[0].score == pytest.approx(0.7)


class Source:
    def __init__(self):
        self.rows = [payload(), payload("b", "勤工助学")]
        self.entered = threading.Event()
        self.release = threading.Event()
        self.release.set()
        self.fail = False

    def iter_payloads(self):
        rows = self.rows[:]
        self.entered.set()
        assert self.release.wait(10)
        if self.fail:
            raise OSError("offline")
        return iter(rows)

    def pause(self):
        self.entered.clear()
        self.release.clear()


@contextmanager
def running(settings):
    src = Source()
    index = BM25Store(lambda: src, settings)
    index.start()
    try:
        assert index.wait_for(0, 10)
        yield src, index
    finally:
        src.release.set()
        index.close()


def test_old_snapshot_serves_during_rebuild_and_stale_build_cannot_publish(settings_factory):
    settings = settings_factory()
    with running(settings) as (src, index):
        old = index.read()[0]
        src.pause()
        index.refresh()
        assert src.entered.wait(5)
        vector = Mock(retrieve=AsyncMock(return_value=[]))
        hybrid = HybridRetriever(vector, index, settings)
        query = lambda q: asyncio.run(hybrid.retrieve(q, mode=2))
        assert query("励志奖学金")[0].doc_id == "a"
        with index.changing("a", deleting=True):
            src.rows.pop(0)
            assert not query("励志奖学金")
        with index.changing("c"):
            src.rows.append(payload("c", "退役士兵"))
        assert query("勤工助学")[0].doc_id == "b"
        assert not query("退役士兵")
        assert index.read()[0] is old
        src.release.set()
        assert index.wait_for(index.read()[2], 10)
        assert index.read()[0] is not old
        assert query("退役士兵")[0].doc_id == "c"
        assert not query("励志奖学金")
        # 已被替换的对象仍完整，证明没有就地清空。
        assert old.search("励志奖学金", 1, frozenset())[0].doc_id == "a"


def test_bm25_reindex_consistent_and_recover(settings_factory, caplog):
    settings = settings_factory()
    with running(settings) as (src, index):
        old = index.read()[0]
        expected = old.search("勤工助学", 10, frozenset())
        src.rows.reverse()
        assert index.wait_for(index.refresh(), 10)
        assert index.read()[0].search("勤工助学", 10, frozenset()) == expected
        good = index.read()[0]
        failed = threading.Event()
        def broken():
            failed.set()
            raise OSError("read failed")
        read = src.iter_payloads
        src.iter_payloads = broken
        index.refresh()
        assert failed.wait(5)
        assert index.read()[0] is good
        src.iter_payloads = read
        with index.changing("a"):
            src.rows[1] = payload("a", "休学复学")
        assert index.wait_for(index.read()[2], 10)
        fresh = index.read()[0]
        assert not fresh.search("励志", 5, frozenset())
        assert fresh.search("休学", 5, frozenset())
        assert "重建失败" in caplog.text


def test_inflight_result_and_failed_cleanup_are_quarantined(settings_factory, tmp_path):
    settings = settings_factory(doc_storage_dir=str(tmp_path))
    with running(settings) as (src, index):
        old, _, gen = index.read()
        hits = old.search("励志", 5, frozenset())
        with pytest.raises(CleanupFailed), index.changing("a"):
            raise CleanupFailed()
        assert index.validate(old, gen, hits, hits) in (None, ([], []))
        assert index.wait_for(index.read()[2], 10)
        assert not index.read()[0].search("励志", 5, frozenset())
    # 即使进程重启，未确认清理的向量也不会被重新编入索引。
    with running(settings) as (src, index):
        assert not index.read()[0].search("励志", 5, frozenset())
        with index.changing("a", deleting=True):
            src.rows.pop(0)
        assert index.wait_for(index.read()[2], 10)
        assert not index.read()[1]
        assert not (tmp_path / '@bm25-blocked' / 'a').exists()


@pytest.mark.asyncio
async def test_vector_mode_regression_and_fallback(settings_factory):
    hits = [VectorRetriever.from_payload(payload(str(i)), 0.9) for i in range(10)]
    vector = Mock(retrieve=AsyncMock(return_value=hits))
    index = Mock()
    index.validate.side_effect = lambda snap, gen, v, b: (v, b)
    snap = Mock()
    index.read.return_value = (snap, frozenset(), 0)
    engine = HybridRetriever(vector, index, settings_factory(bm25_timeout_ms=10))
    for mode in (0, 1):
        assert await engine.retrieve("问", top_k=3, mode=mode) == hits[:3]
    snap.search.assert_not_called()
    for failure in (RuntimeError(), lambda *_: threading.Event().wait(0.05)):
        snap.search.side_effect = failure
        assert await engine.retrieve("问", top_k=3, mode=2, score_threshold=.5) == hits[:3]
        vector.retrieve.assert_awaited_with("问", top_k=10, score_threshold=.5)
    vector.retrieve.side_effect = RetrievalError()
    with pytest.raises(RetrievalError):
        await engine.retrieve("问", mode=2)
    with pytest.raises(ValueError):
        await engine.retrieve("问", mode=88)


@pytest.mark.asyncio
async def test_explicit_article_uses_equal_weights_and_disabled_keeps_vector(settings_factory):
    s = settings_factory()
    first = VectorRetriever.from_payload(payload("first"), .8)
    target = replace(first, doc_id="target", score=.6)
    vector = Mock(retrieve=AsyncMock(return_value=[first, target]))
    index = Mock()
    index.validate.side_effect = lambda snap, gen, v, b: (v, b)
    snap = Mock()
    snap.search.return_value = [replace(target, score=13)]
    index.read.return_value = (snap, frozenset(), 0)
    engine = HybridRetriever(vector, index, s)
    hits = await engine.retrieve("第 35 条", top_k=1, mode=2)
    assert hits[0].score == pytest.approx(1 / 3 + 1 / 2)
    assert hits[0].key == target.key
    ordinary = await engine.retrieve("退役", mode=2)
    assert ordinary[0].score == pytest.approx(1 / 3 + .4 / 2)
    index.read.return_value = (None, frozenset(), 0)
    assert await engine.retrieve("退役", mode=2) == [first, target]
    assert await HybridRetriever(vector, None, s).retrieve("退役", mode=2) == [first, target]
