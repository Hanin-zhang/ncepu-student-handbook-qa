"""模式调度及降级。任何一次请求至多使用一份完整的关键词快照。"""
import asyncio
import logging

from app.grpc_gen_loader import pb2
from app.rag.keyword_retriever import has_article
from app.rag.retriever import RetrievalError, VectorRetriever
from app.rag.rrf import fuse
from app.store.bm25_store import BM25Store

logger = logging.getLogger(__name__)


class HybridRetriever:
    def __init__(self, vector: VectorRetriever, index: BM25Store | None, settings):
        self.vector = vector
        self.index = index
        self.settings = settings

    async def _keywords(self, snapshot, question, excluded):
        try:
            return await asyncio.wait_for(
                asyncio.to_thread(snapshot.search, question, self.settings.bm25_top_k, excluded),
                timeout=self.settings.bm25_timeout_ms / 1000,
            )
        except Exception as exc:
            logger.warning("HYBRID 回退 VECTOR type=%s", type(exc).__name__)
            return []

    async def retrieve(self, question, *, top_k=5, score_threshold=0.0, mode=0):
        if mode not in (0, 1, 2):
            raise ValueError("非法检索模式")
        s = self.settings
        limit = min(max(1, top_k), s.retrieval_max_top_k)
        hybrid = mode == pb2.RETRIEVAL_MODE_HYBRID
        if self.index is None:
            if hybrid:
                logger.info("retrieval=HYBRID actual=VECTOR reason=disabled")
            return await self.vector.retrieve(question, top_k=limit, score_threshold=score_threshold)
        if hybrid:
            self.index.start()
        for _ in range(2):
            snapshot, excluded, generation = self.index.read()
            use_keywords = hybrid and snapshot is not None
            count = max(limit, s.hybrid_vector_top_k) if use_keywords else limit
            search = self.vector.retrieve(question, top_k=count, score_threshold=score_threshold)
            if use_keywords:
                vectors, keywords = await asyncio.gather(search, self._keywords(snapshot, question, excluded))
            else:
                vectors, keywords = await search, []
            valid = self.index.validate(snapshot, generation, vectors, keywords)
            if valid is not None:
                vectors, keywords = valid
                if hybrid:
                    logger.info("retrieval=HYBRID actual=%s vectors=%d keywords=%d",
                                "HYBRID" if keywords else "VECTOR", len(vectors), len(keywords))
                if not keywords:
                    return vectors[:limit]
                weight = s.rrf_article_weight if has_article(question) else s.rrf_keyword_weight
                return fuse(vectors, keywords, s.rrf_k, limit, weight)
        raise RetrievalError("检索期间文档连续变更，请重试")
