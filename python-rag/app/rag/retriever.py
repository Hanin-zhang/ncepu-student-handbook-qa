"""向量检索（03 §4.2.4 / FR-19）。

P05 已经提供 ``ingest.retrieve_chunks()``（问题向量化 + Qdrant search），本模块只做：

* 参数收敛：``top_k`` 上限、``score_threshold <= 0`` 关闭阈值，官网只召回已发布版本；
* payload → :class:`RetrievedChunk` 的类型化映射；
* 同步 SDK（DashScope + qdrant-client）放到线程里，避免阻塞事件循环。

官网版本只按 Java 传入的已发布文档 ID 过滤，``permission`` 仍只落库。
"""

from __future__ import annotations

import asyncio
import math
from collections.abc import Callable, Sequence
from dataclasses import dataclass
from typing import Any

from app.rag.ingest import retrieve_chunks


class RetrievalError(RuntimeError):
    """检索链路不可用（Embedding 或 Qdrant）。"""


@dataclass(frozen=True)
class RetrievedChunk:
    doc_id: str
    title: str
    section_path: str
    clause: str
    source: str
    version: str
    chunk_index: int
    text: str
    score: float
    vector_rank: int | None = None
    keyword_rank: int | None = None
    vector_score: float | None = None
    bm25_score: float | None = None
    rrf_score: float | None = None
    rrf_rank: int | None = None
    rerank_score: float | None = None
    final_rank: int | None = None

    @property
    def key(self) -> tuple[str, str, int]:
        return self.doc_id, self.version, self.chunk_index


class VectorRetriever:
    def __init__(
        self,
        embedder,
        store,
        *,
        retrieve_fn: Callable[..., Sequence[Any]] | None = None,
        max_top_k: int = 10,
    ) -> None:
        if max_top_k <= 0:
            raise ValueError("max_top_k 必须大于 0")
        self._embedder = embedder
        self._store = store
        self._retrieve_fn = retrieve_fn or retrieve_chunks
        self._max_top_k = max_top_k

    async def retrieve(
        self,
        question: str,
        *,
        top_k: int = 5,
        score_threshold: float = 0.0,
        mode: int = 0,
        active_web_ids: Sequence[str] = (),
    ) -> list[RetrievedChunk]:
        if not isinstance(question, str) or not question.strip():
            raise ValueError("查询内容不能为空")
        if mode not in (0, 1):  # 0=UNSPECIFIED（按 VECTOR 处理），1=VECTOR
            raise ValueError(f"VectorRetriever 只接受向量模式，mode={mode}")
        if not math.isfinite(score_threshold):
            score_threshold = 0.0

        effective_top_k = min(max(int(top_k), 1), self._max_top_k)
        effective_threshold = score_threshold if score_threshold > 0 else None

        try:
            hits = await asyncio.to_thread(
                self._retrieve_fn,
                question,
                self._embedder,
                self._store,
                effective_top_k,
                effective_threshold,
                **({"active_web_ids": active_web_ids} if active_web_ids else {}),
            )
        except Exception as exc:  # noqa: BLE001 - 统一转成检索不可用
            raise RetrievalError(f"检索失败: {type(exc).__name__}: {exc}") from exc

        return [self._to_chunk(hit) for hit in hits]

    @staticmethod
    def _to_chunk(hit: Any) -> RetrievedChunk:
        payload = getattr(hit, "payload", None) or {}
        return VectorRetriever.from_payload(payload, float(getattr(hit, "score", 0.0) or 0.0))

    @staticmethod
    def from_payload(payload: dict, score: float = 0.0) -> RetrievedChunk:
        return RetrievedChunk(
            doc_id=str(payload.get("doc_id") or ""),
            title=str(payload.get("title") or ""),
            section_path=str(payload.get("section_path") or ""),
            clause=str(payload.get("clause") or ""),
            source=str(payload.get("source") or ""),
            version=str(payload.get("version") or "v1"),
            chunk_index=int(payload.get("chunk_index") or 0),
            text=str(payload.get("text") or ""),
            score=score,
        )
