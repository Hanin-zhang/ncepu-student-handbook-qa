"""VectorRetriever：payload 映射、过滤为空、top_k 夹紧、错误包装。"""

from __future__ import annotations

import asyncio
from types import SimpleNamespace

import pytest

from app.rag.ingest import retrieve_chunks
from app.rag.retriever import RetrievalError, VectorRetriever


class FakeEmbedder:
    def embed_query(self, text: str) -> list[float]:
        return [1.0, 0.0]


class FakeStore:
    def __init__(self, hits):
        self.hits = hits
        self.calls = []

    def search(self, query_vector, limit, score_threshold=None, query_filter=None):
        self.calls.append(
            {
                "vector": query_vector,
                "limit": limit,
                "score_threshold": score_threshold,
                "query_filter": query_filter,
            }
        )
        return self.hits


def _hit(payload: dict, score: float = 0.9):
    return SimpleNamespace(payload=payload, score=score)


def test_payload_to_chunk() -> None:
    hit = _hit(
        {
            "doc_id": "d1",
            "title": "学生手册",
            "section_path": "第三部分 > 转专业",
            "clause": "第五条",
            "source": "教务处",
            "version": "v1",
            "chunk_index": 3,
            "text": "正文",
        },
        score=0.88,
    )
    retriever = VectorRetriever(FakeEmbedder(), FakeStore([hit]))
    chunks = asyncio.run(retriever.retrieve("转专业", top_k=5))

    assert len(chunks) == 1
    c = chunks[0]
    assert (c.doc_id, c.title, c.section_path, c.clause, c.source, c.version) == (
        "d1",
        "学生手册",
        "第三部分 > 转专业",
        "第五条",
        "教务处",
        "v1",
    )
    assert c.chunk_index == 3 and c.score == 0.88


def test_unpublished_web_hidden_and_threshold_off() -> None:
    store = FakeStore([])
    retriever = VectorRetriever(FakeEmbedder(), store, retrieve_fn=retrieve_chunks)

    asyncio.run(retriever.retrieve("问题", top_k=3, score_threshold=0.0))

    assert store.calls[0]["query_filter"].must_not[0].key == "is_web"
    assert store.calls[0]["score_threshold"] is None


def test_top_k_is_clamped() -> None:
    seen: list[int] = []

    def fake_retrieve(question, embedder, store, top_k, threshold):
        seen.append(top_k)
        return []

    retriever = VectorRetriever(FakeEmbedder(), FakeStore([]), retrieve_fn=fake_retrieve, max_top_k=10)
    asyncio.run(retriever.retrieve("问题", top_k=1000))
    assert seen == [10]


def test_retrieval_error_is_wrapped() -> None:
    def boom(*args, **kwargs):
        raise RuntimeError("qdrant down")

    retriever = VectorRetriever(FakeEmbedder(), FakeStore([]), retrieve_fn=boom)
    with pytest.raises(RetrievalError):
        asyncio.run(retriever.retrieve("问题"))


def test_rejects_unknown_mode_and_empty_question() -> None:
    retriever = VectorRetriever(FakeEmbedder(), FakeStore([]))
    with pytest.raises(ValueError):
        asyncio.run(retriever.retrieve("问题", mode=999))
    with pytest.raises(ValueError):
        asyncio.run(retriever.retrieve("   "))
