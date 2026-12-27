"""模式调度及降级。任何一次请求至多使用一份完整的关键词快照。"""
import asyncio
import logging

from app.grpc_gen_loader import pb2
from app.rag.keyword_retriever import has_article
from app.rag.reranker import Reranker, RerankerProvider, RerankTrace, create_reranker
from app.rag.retriever import RetrievalError, VectorRetriever
from app.rag.rrf import fuse
from app.store.bm25_store import BM25Store

logger = logging.getLogger(__name__)


class HybridRetriever:
    def __init__(self, vector: VectorRetriever, index: BM25Store | None, settings,
                 provider: RerankerProvider | None = None):
        self.vector = vector
        self.index = index
        self.settings = settings
        self.reranker = None
        if settings.rerank_enabled and index is not None:
            provider = provider or create_reranker(settings)
            if provider is not None:
                self.reranker = Reranker(provider, settings)

    async def aclose(self):
        if self.reranker is not None:
            await self.reranker.provider.aclose()

    async def _keywords(self, snapshot, question, excluded, active_web_ids):
        try:
            return await asyncio.wait_for(
                asyncio.to_thread(snapshot.search, question, self.settings.bm25_top_k, excluded, active_web_ids),
                timeout=self.settings.bm25_timeout_ms / 1000,
            )
        except Exception as exc:
            logger.warning("HYBRID 回退 VECTOR type=%s", type(exc).__name__)
            return []

    async def retrieve(self, question, *, top_k=5, score_threshold=0.0, mode=0,
                       trace: RerankTrace | None = None, active_web_ids: tuple[str, ...] = ()):
        if mode not in (0, 1, 2):
            raise ValueError("非法检索模式")
        s = self.settings
        limit = min(max(1, top_k), s.retrieval_max_top_k)
        hybrid = mode == pb2.RETRIEVAL_MODE_HYBRID
        # 向量、关键词、重排后重试必须使用同一份发布清单。
        active_web_ids = tuple(active_web_ids)
        visibility = {"active_web_ids": active_web_ids} if active_web_ids else {}
        if self.index is None:
            if hybrid:
                logger.info("retrieval=HYBRID actual=VECTOR reason=disabled")
            return await self.vector.retrieve(question, top_k=limit, score_threshold=score_threshold, **visibility)
        if hybrid:
            self.index.start()
        for attempt in range(2):
            snapshot, excluded, generation = self.index.read()
            use_keywords = hybrid and snapshot is not None
            count = max(limit, s.hybrid_vector_top_k) if use_keywords else limit
            search = self.vector.retrieve(question, top_k=count, score_threshold=score_threshold, **visibility)
            if use_keywords:
                keyword_task = asyncio.create_task(self._keywords(snapshot, question, excluded, active_web_ids))
                try:
                    vectors = await search
                    keywords = await keyword_task
                finally:
                    if not keyword_task.done():
                        keyword_task.cancel()
                        await asyncio.gather(keyword_task, return_exceptions=True)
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
                if not self.reranker or attempt:
                    return fuse(vectors, keywords, s.rrf_k, limit, weight)
                pool = fuse(vectors, keywords, s.rrf_k, max(limit, s.rerank_candidate_k), weight)
                ranked = await self.reranker.rank(question, pool, trace)
                # 网络等待期间允许文档替换和快照发布。跨写入时重取一次，不重复调用模型。
                checked = self.index.validate(snapshot, generation, vectors, keywords)
                if checked is not None and checked == (vectors, keywords):
                    return ranked[:limit]
                if trace is not None:
                    trace.status = "index_changed"
                    trace.candidates = ()
        raise RetrievalError("检索期间文档连续变更，请重试")
