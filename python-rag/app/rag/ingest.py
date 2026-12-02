
"""文档 Chunk 向量化与 Qdrant 入库流程。"""

from typing import Protocol, Sequence

from app.rag.chunker import Chunk
from app.store.qdrant_store import QdrantStore


class Embedder(Protocol):
    def embed_documents(
        self, texts: Sequence[str]
    ) -> list[list[float]]:
        ...

    def embed_query(self, text: str) -> list[float]:
        ...


def ingest_chunks(
    chunks: Sequence[Chunk],
    embedder: Embedder,
    store: QdrantStore,
    batch_size: int = 64,
) -> int:
    """将 P03 生成的 Chunk 向量化并写入 Qdrant。"""

    if not chunks:
        return 0

    texts = [chunk.text for chunk in chunks]

    vectors = embedder.embed_documents(texts)

    if len(vectors) != len(chunks):
        raise ValueError("Embedding 返回数量与 Chunk 数量不一致")

    return store.upsert_chunks(
        chunks=chunks,
        vectors=vectors,
        batch_size=batch_size,
    )


def retrieve_chunks(
    query: str,
    embedder: Embedder,
    store: QdrantStore,
    top_k: int = 5,
    score_threshold: float | None = None,
):
    """将用户问题向量化，并从 Qdrant 检索相关文本块。"""

    if not query.strip():
        raise ValueError("查询内容不能为空")

    if top_k <= 0:
        raise ValueError("top_k 必须大于 0")

    query_vector = embedder.embed_query(query)

    return store.search(
        query_vector=query_vector,
        limit=top_k,
        score_threshold=score_threshold,
    )
