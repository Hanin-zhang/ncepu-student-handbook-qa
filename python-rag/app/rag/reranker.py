"""P21 重排。所有分数仅在同一批次内比较，批次不可部分应用。"""
from __future__ import annotations

import asyncio
from dataclasses import dataclass, replace
import logging
import math
import re
import time
from typing import Protocol
from urllib.parse import urlsplit

import httpx

from app.config import Settings
from app.rag.retriever import RetrievedChunk

logger = logging.getLogger(__name__)


class RerankerProvider(Protocol):
    async def score(self, question: str, documents: list[str]) -> list[tuple[int, float]]:
        """返回原始下标与归一化相关性分数，允许乱序。"""
        ...

    async def aclose(self) -> None: ...


class QwenReranker:
    """百炼 OpenAI 兼容接口。自定义域名绝不自动继承 Embedding 密钥。"""

    def __init__(self, settings: Settings):
        base = settings.rerank_base_url.strip().rstrip("/")
        key = settings.rerank_api_key.strip()
        if not base:
            workspace = settings.rerank_workspace_id.strip() or settings.embedding_workspace_id.strip()
            if not re.fullmatch(r"[a-zA-Z0-9-]+", workspace):
                raise ValueError("缺少合法 RERANK_WORKSPACE_ID")
            base = f"https://{workspace}.cn-beijing.maas.aliyuncs.com/compatible-api/v1"
        url = urlsplit(base)
        if url.scheme != "https" or not url.hostname or url.username or url.query or url.fragment:
            raise ValueError("RERANK_BASE_URL 应为 HTTPS 基址")
        if not key:
            raise ValueError("缺少 RERANK_API_KEY")
        self.url = base + "/reranks"
        self.model = settings.rerank_model
        self.client = httpx.AsyncClient(headers={"Authorization": f"Bearer {key}"},
                                        timeout=settings.rerank_timeout_ms / 1000)

    async def score(self, question: str, documents: list[str]) -> list[tuple[int, float]]:
        response = await self.client.post(self.url, json={
            "model": self.model, "query": question, "documents": documents,
            "top_n": len(documents), "return_documents": False,
        })
        response.raise_for_status()
        return [(item["index"], item["relevance_score"]) for item in response.json()["results"]]

    async def aclose(self):
        await self.client.aclose()


def create_reranker(settings: Settings) -> RerankerProvider | None:
    if not settings.rerank_enabled:
        return None
    if settings.rerank_provider == "qwen":
        try:
            return QwenReranker(settings)
        except (ValueError, httpx.InvalidURL):
            pass
    logger.warning("重排配置不可用，保留 RRF 排序，请核对 RERANK_* 和百炼工作空间")
    return None


def _document(chunk: RetrievedChunk) -> str:
    # 入库时部分分块已带章节和条号，避免重复添加。
    return "\n".join([part for part in (chunk.section_path, chunk.clause)
                      if part and part not in chunk.text] + [chunk.text])


def _order(chunks: list[RetrievedChunk], results: list[tuple[int, float]]) -> list[RetrievedChunk]:
    scores = {}
    for index, score in results:
        if type(index) is not int or not 0 <= index < len(chunks) or index in scores:
            raise ValueError("响应下标不合法")
        if type(score) not in (int, float) or not math.isfinite(score) or not 0 <= score <= 1:
            raise ValueError("响应分数不合法")
        scores[index] = float(score)
    if len(scores) != len(chunks):
        raise ValueError("响应不完整")
    # Python 稳定排序，同分沿用原始 RRF 顺序。
    order = sorted(range(len(chunks)), key=lambda i: -scores[i])
    return [replace(chunks[i], score=scores[i], rerank_score=scores[i], final_rank=rank)
            for rank, i in enumerate(order, 1)]


@dataclass
class RerankTrace:
    """仅评测时按请求创建，不在共享实例暂存用户数据。"""
    status: str = "skipped"
    elapsed_ms: float = 0
    candidates: tuple[RetrievedChunk, ...] = ()


class Reranker:
    """每个 Python 服务进程共享并发上限和短时熔断状态。"""

    def __init__(self, provider: RerankerProvider, settings: Settings):
        self.provider = provider
        self.timeout = settings.rerank_timeout_ms / 1000
        self.slots = asyncio.Semaphore(settings.rerank_max_concurrency)
        self.failures = 0
        self.open_until = 0.0

    async def rank(self, question: str, chunks: list[RetrievedChunk],
                   trace: RerankTrace | None = None) -> list[RetrievedChunk]:
        start = time.monotonic()
        ranked = chunks
        if len(chunks) < 2:
            status = "too_few"
        elif start < self.open_until:
            status = "circuit_open"
        elif self.slots.locked():
            status = "busy"
        else:
            async with self.slots:
                try:
                    async with asyncio.timeout(self.timeout):
                        results = await self.provider.score(question, [_document(c) for c in chunks])
                    ranked = _order(chunks, results)
                    status = "ok"
                    self.failures = 0
                except Exception as exc:
                    # 取消由 asyncio.CancelledError 传播。禁止记录请求内容、密钥和上游响应。
                    status = type(exc).__name__
                    if isinstance(exc, httpx.HTTPStatusError):
                        status = f"http_{exc.response.status_code}"
                    self.failures += 1
                    if self.failures >= 3:
                        self.open_until = time.monotonic() + 30
                        self.failures = 0

        elapsed = round((time.monotonic() - start) * 1000, 2)
        if trace is not None:
            trace.status = status
            trace.elapsed_ms = elapsed
            trace.candidates = tuple(ranked)
        logger.log(logging.INFO if status in ("ok", "too_few") else logging.WARNING,
                   "rerank=%s candidates=%d elapsed_ms=%.2f", status, len(chunks), elapsed)
        return ranked
