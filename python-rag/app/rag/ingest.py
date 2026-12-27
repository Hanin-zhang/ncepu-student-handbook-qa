
"""文档 Chunk 向量化与 Qdrant 入库流程。"""

from dataclasses import dataclass
from typing import Protocol, Sequence

from app.rag.chunker import Chunk
from app.store.qdrant_store import QdrantStore


class CleanupFailed(RuntimeError):
    """按文档补偿失败，交由管理端人工确认。"""


def rollback_vectors(store, doc_id):
    try:
        store.delete_by_doc(doc_id)
        if store.count_by_doc(doc_id):
            raise RuntimeError("仍有向量残留")
    except Exception as exc:
        raise CleanupFailed("向量清理未确认，请手动清理") from exc


class Embedder(Protocol):
    dimension: int

    def embed_documents(
        self, texts: Sequence[str]
    ) -> list[list[float]]:
        ...

    def embed_query(self, text: str) -> list[float]:
        ...


@dataclass(frozen=True)
class IngestOutcome:
    """一次文档入库的结果：点数 + 与 ``chunks`` 顺序一致的点 ID。"""

    chunk_count: int
    point_ids: tuple[str, ...]


def ingest_chunks(
    chunks: Sequence[Chunk],
    embedder: Embedder,
    store: QdrantStore,
    batch_size: int = 64,
) -> int:
    """将 P03 生成的 Chunk 向量化并写入 Qdrant（P04 的增量接口，保留不动）。"""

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


def replace_document_chunks(
    chunks: Sequence[Chunk],
    embedder: Embedder,
    store: QdrantStore,
    batch_size: int = 64,
) -> IngestOutcome:
    """按 ``doc_id`` 整篇替换：先向量化 → 确保 collection → 删旧点 → 写新点。

    **为什么不是「先删后向量化」**：向量化是最可能失败的一步（网络/配额）。
    先算完再删，失败时旧文档的检索结果仍然完整；反过来则会出现「文档状态 FAILED，
    但旧向量已经被清空」的不一致。P03 §8.7 要求的是「该文档的向量集合被整体替换」，
    并没有要求删除必须发生在向量化之前。

    调用方保证 ``chunks`` 全部属于同一个 ``doc_id``（一次上传只处理一份文档）。
    """

    if not chunks:
        return IngestOutcome(chunk_count=0, point_ids=())

    doc_ids = {chunk.doc_id for chunk in chunks}
    if len(doc_ids) != 1:
        raise ValueError(f"一次入库只允许一个 doc_id，实际 {sorted(doc_ids)}")

    texts = [chunk.text for chunk in chunks]
    vectors = embedder.embed_documents(texts)

    if len(vectors) != len(chunks):
        raise ValueError("Embedding 返回数量与 Chunk 数量不一致")
    if not vectors or not vectors[0]:
        raise ValueError("Embedding 返回空向量")

    # 首次入库时 collection 还不存在，直接 delete 会 404；先按向量维度建好。
    store.ensure_collection(len(vectors[0]))

    # 重传/重切后旧点必须整体清掉，否则多出来的旧块会成为孤儿点（P03 §8.7）。
    store.delete_by_doc(chunks[0].doc_id)

    try:
        count = store.upsert_chunks(chunks=chunks, vectors=vectors, batch_size=batch_size)
        point_ids = tuple(store.point_ids_for(chunks))
        if count != len(chunks) or len(point_ids) != count:
            raise ValueError("分块写入数量不符")
        return IngestOutcome(chunk_count=count, point_ids=point_ids)
    except Exception:
        rollback_vectors(store, chunks[0].doc_id)
        raise


def retrieve_chunks(
    query: str,
    embedder: Embedder,
    store: QdrantStore,
    top_k: int = 5,
    score_threshold: float | None = None,
    active_web_ids: Sequence[str] = (),
):
    """将用户问题向量化，并从 Qdrant 检索相关文本块。"""

    if not query.strip():
        raise ValueError("查询内容不能为空")

    if top_k <= 0:
        raise ValueError("top_k 必须大于 0")

    import logging
    import time
    start = time.perf_counter()
    query_vector = embedder.embed_query(query)
    embedded = time.perf_counter()
    hits = store.search(
        query_vector=query_vector,
        limit=top_k,
        score_threshold=score_threshold,
        query_filter=QdrantStore.published_filter(active_web_ids),
    )
    logging.getLogger(__name__).debug("embedding_ms=%.2f vector_search_ms=%.2f",
                                     (embedded - start) * 1000, (time.perf_counter() - embedded) * 1000)
    return hits
