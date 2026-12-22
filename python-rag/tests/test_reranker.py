"""P21 使用本机 HTTP 桩及确定性并发测试，不读取真实凭据。"""
import asyncio
from dataclasses import replace
from unittest.mock import AsyncMock, Mock

import httpx
import pytest

from app.grpc_gen_loader import pb2
from app.models.llm_provider import MockLLMProvider
from app.rag.context import QueryContext, timing_evidence
from app.rag.generator import select_chunks_within_budget
from app.rag.hybrid_retriever import HybridRetriever
from app.rag.pipeline import run_chat
from app.rag.reranker import QwenReranker, Reranker, RerankTrace, create_reranker
from app.rag.retriever import VectorRetriever
from app.rag.skill_loader import load_skill


def chunks(n=3):
    return [VectorRetriever.from_payload(
        dict(doc_id="handbook", version="v1", section_path="学籍规定", clause=f"第{i+1}条",
             chunk_index=i, text=f"第{i+1}段原文"), 1 - i / 10) for i in range(n)]


def engine(s, provider, n=3):
    rows = chunks(n)
    index = Mock()
    snapshot = Mock()
    snapshot.search.return_value = [replace(c, score=10-i) for i, c in enumerate(rows)]
    index.read.return_value = (snapshot, frozenset(), 1)
    index.validate.side_effect = lambda snap, gen, v, b: (v, b)
    return HybridRetriever(Mock(retrieve=AsyncMock(return_value=rows)), index, s, provider)


@pytest.mark.asyncio
async def test_qwen_request_and_key_isolation(settings_factory):
    settings = settings_factory(rerank_api_key="dedicated", embedding_workspace_id="embedding",
                                rerank_workspace_id="ranking", rerank_enabled=True)
    provider = create_reranker(settings)
    assert isinstance(provider, QwenReranker)
    assert "dedicated" not in settings.masked_summary()
    assert "dedicated" not in repr(settings)
    response = httpx.Response(200, request=httpx.Request("POST", provider.url),
                              json={"results": [{"index": 1, "relevance_score": .9},
                                                {"index": 0, "relevance_score": .4}]})
    provider.client.post = AsyncMock(return_value=response)
    assert await provider.score("问题", ["甲", "乙"]) == [(1, .9), (0, .4)]
    assert provider.client.headers["Authorization"] == "Bearer dedicated"
    provider.client.post.assert_awaited_once_with(
        "https://ranking.cn-beijing.maas.aliyuncs.com/compatible-api/v1/reranks",
        json={"model": "qwen3.7-text-rerank", "query": "问题", "documents": ["甲", "乙"],
              "return_documents": False, "top_n": 2})
    await provider.aclose()
    assert provider.client.is_closed
    assert create_reranker(settings.model_copy(update={"rerank_api_key": ""})) is None
    assert create_reranker(settings.model_copy(update={"rerank_base_url": "http://invalid"})) is None


@pytest.mark.asyncio
async def test_reranker_reorders_candidates(settings_factory):
    # 第十名进入前五；分数相同时保留原始顺序，与 API 返回顺序无关。
    results = [(i, .99 if i == 9 else .12) for i in reversed(range(10))]
    provider = AsyncMock()
    provider.score.return_value = results
    r = engine(settings_factory(rerank_enabled=True), provider, 10)
    trace = RerankTrace()
    hits = await r.retrieve("怎么申请", top_k=5, mode=2, trace=trace)
    assert [c.chunk_index for c in hits] == [9, 0, 1, 2, 3]
    assert [c.final_rank for c in hits] == [1, 2, 3, 4, 5]
    assert hits[0].rrf_rank == 10
    assert hits[0].rrf_score == pytest.approx(1.4 / 11)
    assert hits[0].vector_score == pytest.approx(.1)
    assert hits[0].bm25_score == 1
    assert hits[0].score == hits[0].rerank_score == .99
    assert trace.status == "ok" and len(trace.candidates) == 10
    provider.score.assert_awaited_once()
    assert provider.score.await_args.args[1][0] == "学籍规定\n第1条\n第1段原文"
    assert select_chunks_within_budget([replace(hits[0], score=0), *hits[1:]],
                                       budget_tokens=1, fixed_text="")[0].chunk_index == 9
    await r.aclose()
    provider.aclose.assert_awaited_once()


@pytest.mark.asyncio
async def test_reranker_disabled_fallback(settings_factory):
    p = AsyncMock()
    off = engine(settings_factory(rerank_enabled=False), p)
    assert (await off.retrieve("问", mode=2))[0].rrf_rank == 1
    on = engine(settings_factory(rerank_enabled=True), p)
    assert await on.retrieve("问", mode=1) == chunks()
    on.index.read.return_value[0].search.return_value = []
    assert await on.retrieve("问", mode=2) == chunks()
    single = engine(settings_factory(rerank_enabled=True), p, 1)
    assert len(await single.retrieve("问", mode=2)) == 1
    p.score.assert_not_awaited()


@pytest.mark.asyncio
@pytest.mark.parametrize("results", [
    [(0, .9)], [(0, .2), (0, .9)], [(0, .2), (2, .9)], [(-1, .9), (0, .2)],
    [(True, .3), (0, .9)], [(1, True), (0, .8)], [(0, float("nan")), (1, .7)],
    [(0, float("inf")), (1, .8)], [(0, -1), (1, .8)], [(0, 1.01), (1, .8)],
])
async def test_bad_batch_falls_back_to_exact_rrf(settings_factory, results):
    p = AsyncMock()
    p.score.return_value = results
    r = engine(settings_factory(rerank_enabled=True), p, 2)
    baseline = engine(settings_factory(rerank_enabled=False), None, 2)
    assert await r.retrieve("问", mode=2) == await baseline.retrieve("问", mode=2)


@pytest.mark.asyncio
async def test_reranker_timeout_fallback(settings_factory):
    p = AsyncMock()

    async def slow(*_):
        await asyncio.Event().wait()

    p.score.side_effect = slow
    r = engine(settings_factory(rerank_enabled=True, rerank_timeout_ms=10), p)
    trace = RerankTrace()
    hits = await r.retrieve("问", mode=2, top_k=2, trace=trace)
    assert [c.chunk_index for c in hits] == [0, 1]
    assert trace.status == "TimeoutError"
    assert all(c.rerank_score is None for c in hits)


@pytest.mark.asyncio
async def test_breaker_and_recovery(settings_factory, caplog):
    p = AsyncMock()
    p.score.side_effect = RuntimeError("sensitive-value")
    ranker = Reranker(p, settings_factory())
    rows = chunks()
    for _ in range(4):
        assert await ranker.rank("问", rows) == rows
    assert p.score.await_count == 3
    assert "sensitive-value" not in caplog.text
    ranker.open_until = 0
    p.score.side_effect = None
    p.score.return_value = [(0, .3), (1, .5), (2, .9)]
    assert (await ranker.rank("问", rows))[0].chunk_index == 2


@pytest.mark.asyncio
@pytest.mark.parametrize("status", [403, 429, 500])
async def test_http_failure_keeps_order_and_hides_response(settings_factory, caplog, status):
    s = settings_factory(rerank_enabled=True, rerank_api_key="test-credential",
                         rerank_base_url="https://test.invalid/compatible-api/v1/")
    p = QwenReranker(s)
    p.client.post = AsyncMock(return_value=httpx.Response(
        status, request=httpx.Request("POST", p.url), text="hidden-upstream-message"))
    trace = RerankTrace()
    try:
        ranked = await engine(s, p).retrieve("问", mode=2, trace=trace)
        assert [c.chunk_index for c in ranked] == [0, 1, 2]
        assert all(c.rerank_score is None for c in ranked)
        assert trace.status == f"http_{status}"
        assert "test-credential" not in caplog.text and "hidden-upstream-message" not in caplog.text
        p.client.post.assert_awaited_once()
    finally:
        await p.aclose()


@pytest.mark.asyncio
async def test_capacity_and_cancellation(settings_factory):
    entered = asyncio.Event()

    async def slow(*_):
        entered.set()
        await asyncio.Event().wait()

    p = AsyncMock()
    p.score.side_effect = slow
    ranker = Reranker(p, settings_factory(rerank_max_concurrency=1))
    task = asyncio.create_task(ranker.rank("问", chunks()))
    await asyncio.wait_for(entered.wait(), 1)
    assert await ranker.rank("问", chunks()) == chunks()
    p.score.assert_awaited_once()
    task.cancel()
    with pytest.raises(asyncio.CancelledError):
        await task
    assert ranker.failures == 0 and not ranker.slots.locked()


@pytest.mark.asyncio
async def test_change_during_reranking_retries_without_stale_chunks(settings_factory):
    p = AsyncMock()
    r = engine(settings_factory(rerank_enabled=True), p)

    async def change(*_):
        r.vector.retrieve.return_value = []
        r.index.read.return_value[0].search.return_value = []
        return [(i, .3) for i in range(3)]

    p.score.side_effect = change
    r.index.validate.side_effect = [(chunks(), chunks()), None, ([], [])]
    assert await r.retrieve("问", mode=2) == []
    p.score.assert_awaited_once()
    assert r.vector.retrieve.await_count == 2


@pytest.mark.asyncio
async def test_pipeline_with_reranker(settings_factory):
    p = AsyncMock()
    p.score.return_value = [(2, .90002), (1, .90001), (0, .2)]
    s = settings_factory(rerank_enabled=True)
    r = engine(s, p)
    request = pb2.ChatRequest(question="那需要什么条件？", history=[
        pb2.HistoryTurn(role="user", content="怎么转专业"),
        pb2.HistoryTurn(role="assistant", content="请查看学籍规定。")],
        retrieval=pb2.RetrievalOptions(mode=2, top_k=2))
    frames = [frame async for frame in run_chat(
        request, None, settings=s, skill=load_skill(s.skill_name), retriever=r,
        llm=MockLLMProvider(["见两项条件。[[C2]][[C1]][[C2]]"]), trace_id="p21")]
    assert "转专业" in p.score.await_args.args[0]
    cites = [c for frame in frames for c in frame.citations]
    assert [(c.rank, c.chunk_index) for c in cites] == [(1, 1), (2, 2)]
    assert cites[0].score < cites[1].score
    assert round(cites[0].score, 4) == round(cites[1].score, 4)


def test_timing_does_not_discard_top_reranked_source():
    query = QueryContext("转专业什么时候申请", "转专业")
    a, b = chunks(2)
    a = replace(a, final_rank=1, rerank_score=.9, text="第五条 转专业工作一般在一年级结束后进行。")
    b = replace(b, final_rank=2, rerank_score=.2, text="第六条 转专业手续在第三学期办理。")
    assert not timing_evidence(query, [a, b])
    assert timing_evidence(query, [replace(a, rerank_score=None), replace(b, rerank_score=None)])
