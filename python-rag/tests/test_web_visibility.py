"""官网发布 ID 为每次问答的快照。向量和 BM25 均须先过滤、后截断。"""
import asyncio
from unittest.mock import AsyncMock

import pytest
from qdrant_client import QdrantClient

from app.grpc_gen_loader import pb2
from app.models.llm_provider import MockLLMProvider
from app.rag.chunker import Chunk
from app.rag.hybrid_retriever import HybridRetriever
from app.rag.pipeline import run_chat
from app.rag.retriever import VectorRetriever
from app.rag.skill_loader import load_skill
from app.store.bm25_store import BM25Store
from app.store.qdrant_store import QdrantStore


class Embedder:
    def embed_query(self, text):
        return [1., 0.]


@pytest.fixture
def store():
    def chunk(doc_id, index=0):
        return Chunk(doc_id, doc_id, "奖助办法", "v1", "学生处", "ALL", "第一条",
                     index, f"{doc_id} 国家奖学金申请条件。", 15)

    # 故意让尚未提交的新版本占据向量前十名。覆盖没有 is_web 字段的既有普通文件。
    documents = [chunk("web-pending", i) for i in range(12)]
    documents.extend(chunk(doc) for doc in ("web-old", "web-new", "manual", "legacy"))
    vectors = [[1., 0.]] * 12 + [[1., .1], [1., .2], [1., .7], [1., .8]]
    store = QdrantStore(client=QdrantClient(location=":memory:"))
    try:
        store.upsert_chunks(documents, vectors)
        store.client.delete_payload(collection_name=store.collection_name, keys=["is_web"],
                                    points=store.point_ids_for([documents[-1]]))
        yield store
    finally:
        store.close()


@pytest.fixture
def engine(store, settings_factory, tmp_path):
    settings = settings_factory(doc_storage_dir=str(tmp_path))
    index = BM25Store(lambda: store, settings)
    index.start()
    try:
        assert index.wait_for(0, 10)
        yield HybridRetriever(VectorRetriever(Embedder(), store), index, settings)
    finally:
        index.close()


@pytest.mark.asyncio
async def test_vector_and_disabled_bm25_filter_before_top_k(store, settings_factory):
    vector = VectorRetriever(Embedder(), store)
    fallback = HybridRetriever(vector, None, settings_factory())
    for engine, mode in [(vector, 1), (fallback, 2)]:
        assert {c.doc_id for c in await engine.retrieve("国家奖学金", mode=mode)} == {"manual", "legacy"}
        hits = await engine.retrieve("国家奖学金", mode=mode, top_k=1, active_web_ids=("web-new",))
        assert [c.doc_id for c in hits] == ["web-new"]


@pytest.mark.asyncio
async def test_publication_switch_uses_same_index_and_is_request_scoped(engine, store):
    snapshot = engine.index.read()[0]
    assert {c.doc_id for c in snapshot.search("国家奖学金", 2, frozenset())} == {"manual", "legacy"}

    async def visible(active):
        hits = await engine.retrieve("国家奖学金", mode=2, top_k=5, active_web_ids=active)
        assert all(c.keyword_rank and c.vector_rank for c in hits)
        return {c.doc_id for c in hits}

    files = {"manual", "legacy"}
    for ids in [("web-old",), ("web-new",), (), ("web-old", "web-new")]:
        assert await visible(ids) == files.union(ids)
    # 一个请求已经进入检索，另一个请求拿到了发布后的新快照，互不干扰。
    assert await asyncio.gather(visible(("web-old",)), visible(("web-new",))) == [
        files | {"web-old"}, files | {"web-new"}]
    assert engine.index.read()[0] is snapshot
    with engine.index.changing("web-new", deleting=True):
        store.delete_by_doc("web-new")
        assert await visible(("web-new",)) == files
    assert engine.index.wait_for(engine.index.read()[2], 10)
    assert await visible(("web-new",)) == files


@pytest.mark.asyncio
async def test_only_active_web_sent_to_reranker_model_and_citations(engine, settings_factory):
    provider = AsyncMock()
    provider.score.return_value = [(0, .9), (1, .8), (2, .7)]
    settings = settings_factory(rerank_enabled=True)
    ranked = HybridRetriever(engine.vector, engine.index, settings, provider)
    model = MockLLMProvider(["请参考奖学金申请办法。[[C1]][[C2]][[C3]]"])
    request = pb2.ChatRequest(question="国家奖学金申请条件是什么？",
                              retrieval=pb2.RetrievalOptions(mode=2, active_web_ids=["web-new"]))
    try:
        frames = [frame async for frame in run_chat(
            request, None, settings=settings, skill=load_skill(settings.skill_name),
            retriever=ranked, llm=model, trace_id="web-visibility")]
        provider.score.assert_awaited_once()
        for context in ("\n".join(provider.score.await_args.args[1]), model.messages_seen[0][-1]["content"]):
            assert "web-new" in context and "web-old" not in context and "web-pending" not in context
        assert {c.doc_id for f in frames for c in f.citations} == {"web-new", "manual", "legacy"}
    finally:
        await ranked.aclose()
