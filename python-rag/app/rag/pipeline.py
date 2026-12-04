"""问答侧处理管线（03 §4.3 的 P06 部分）。

P06 负责步骤 3–7、9–10：

    问题向量化 → Qdrant 检索 → Prompt 组装 → LLM 流式生成
    → 引用标记解析 → （P07 的答案违禁词）→ 引用去重排序 → 输出

P07 的步骤 1（问题违禁词）、2（领域边界）、8（答案违禁词全量策略）不在这里
实现；本模块只保留插入点注释。答案级的**增量**违禁词匹配（B 机制）在
``AnswerStream`` 内完成，因为它必须边流边判。
"""

from __future__ import annotations

import logging
import time
from collections.abc import AsyncIterator

import grpc

from app.config import Settings
from app.grpc_gen_loader import pb2
from app.rag.banned_words import from_proto_words
from app.rag.generator import (
    AnswerContent,
    AnswerRefusal,
    AnswerResult,
    AnswerStream,
    CitationData,
    build_messages,
    select_chunks_within_budget,
)
from app.models.llm_provider import LLMError
from app.rag.retriever import RetrievalError, VectorRetriever
from app.rag.skill_loader import Skill

logger = logging.getLogger("rag_service.pipeline")


def _now_ms() -> int:
    return int(time.time() * 1000)


async def _abort(context, code: grpc.StatusCode, details: str) -> None:
    if context is None:
        raise RuntimeError(details)
    await context.abort(code, details)


def _event(event_type: int, seq: int, trace_id: str, **kwargs) -> pb2.ChatChunk:
    return pb2.ChatChunk(
        event_type=event_type,
        trace_id=trace_id,
        seq=seq,
        emitted_at_ms=_now_ms(),
        **kwargs,
    )


def _to_proto_citation(citation: CitationData) -> pb2.Citation:
    return pb2.Citation(
        doc_id=citation.doc_id,
        title=citation.title,
        section_path=citation.section_path,
        clause=citation.clause,
        source=citation.source,
        version=citation.version,
        chunk_index=citation.chunk_index,
        score=citation.score,
        snippet=citation.snippet,
        rank=citation.rank,
    )


def _top_k(request, settings: Settings) -> int:
    requested = request.retrieval.top_k if request.HasField("retrieval") else 0
    if requested <= 0:
        return max(1, min(settings.retrieval_top_k, settings.retrieval_max_top_k))
    if requested > settings.retrieval_max_top_k:
        logger.warning(
            "请求 top_k=%d 超过上限 %d，已夹紧", requested, settings.retrieval_max_top_k
        )
        return settings.retrieval_max_top_k
    return max(1, requested)


def _score_threshold(request, settings: Settings) -> float:
    requested = request.retrieval.score_threshold if request.HasField("retrieval") else 0.0
    if requested > 0:
        return float(requested)
    return float(settings.retrieval_min_score)


def _retrieval_mode(request) -> int:
    return int(request.retrieval.mode) if request.HasField("retrieval") else 0


def _roles_snapshot(request) -> str:
    roles = [str(r).replace("\n", " ").replace("\r", " ").strip() for r in request.user_roles]
    return ",".join(r for r in roles if r)[:200]


async def run_chat(
    request,
    context,
    *,
    settings: Settings,
    skill: Skill,
    retriever: VectorRetriever,
    llm,
    trace_id: str,
) -> AsyncIterator[pb2.ChatChunk]:
    seq = 1
    question = (request.question or "").strip()
    if not question:
        await _abort(context, grpc.StatusCode.INVALID_ARGUMENT, "问题不能为空")

    mode = _retrieval_mode(request)
    if mode not in (0, 1):
        await _abort(
            context,
            grpc.StatusCode.INVALID_ARGUMENT,
            f"一期只支持向量检索，retrieval.mode={mode}",
        )

    roles = _roles_snapshot(request)
    if roles:
        # proto 约定：角色快照用于 FR-40 排查；不记录问题原文与任何 Secret。
        logger.info("chat user_id=%s session_id=%s roles=%s trace_id=%s",
                    request.user_id, request.session_id, roles, trace_id)

    top_k = _top_k(request, settings)
    threshold = _score_threshold(request, settings)

    try:
        chunks = await retriever.retrieve(
            question,
            top_k=top_k,
            score_threshold=threshold,
            mode=mode,
        )
    except RetrievalError as exc:
        logger.warning("检索不可用 trace_id=%s: %s", trace_id, exc)
        await _abort(context, grpc.StatusCode.UNAVAILABLE, "retrieval")

    if not chunks:
        # 无依据不生成：检索为空时直接拒答，不调 LLM（§4.2.4）。
        yield _event(
            pb2.CHAT_EVENT_REFUSAL,
            seq,
            trace_id,
            refusal=pb2.RefusalInfo(
                reason=pb2.REFUSAL_REASON_NO_CONTEXT,
                message=skill.refusal_message,
            ),
        )
        seq += 1
        yield _event(pb2.CHAT_EVENT_FINISHED, seq, trace_id, finished=True)
        return

    fixed_text = skill.system_prompt + question + "".join(
        str(getattr(turn, "content", "") or "") for turn in request.history
    )
    kept = select_chunks_within_budget(
        chunks,
        budget_tokens=settings.prompt_budget_tokens,
        fixed_text=fixed_text,
    )
    messages = build_messages(skill, question, kept, request.history)

    stream = AnswerStream(
        llm,
        messages,
        kept,
        banned_words=from_proto_words(request.banned_words),
        refusal_message=skill.refusal_message,
        snippet_length=settings.citation_snippet_length,
    )

    had_content = False
    try:
        async for event in stream.events():
            if isinstance(event, AnswerContent):
                if not event.text:
                    continue
                had_content = True
                yield _event(
                    pb2.CHAT_EVENT_CONTENT, seq, trace_id, content=event.text
                )
                seq += 1
            elif isinstance(event, AnswerRefusal):
                yield _event(
                    pb2.CHAT_EVENT_REFUSAL,
                    seq,
                    trace_id,
                    refusal=pb2.RefusalInfo(
                        reason=pb2.REFUSAL_REASON_ANSWER_BANNED,
                        message=event.message,
                    ),
                )
                seq += 1
                yield _event(pb2.CHAT_EVENT_FINISHED, seq, trace_id, finished=True)
                return
            elif isinstance(event, AnswerResult):
                # 空引用也显式发 CITATION：Java/前端据此区分“确实没有引用”与“事件丢失”。
                yield _event(
                    pb2.CHAT_EVENT_CITATION,
                    seq,
                    trace_id,
                    citations=[_to_proto_citation(c) for c in event.citations],
                )
                seq += 1
    except LLMError as exc:
        code = exc.code if not had_content else "LLM_INTERRUPTED"
        logger.warning("LLM 失败 trace_id=%s code=%s: %s", trace_id, code, exc)
        yield _event(
            pb2.CHAT_EVENT_ERROR,
            seq,
            trace_id,
            error=pb2.ErrorInfo(
                code=code,
                message=str(exc)[:500],
                retryable=bool(exc.retryable and not had_content),
            ),
        )
        seq += 1

    yield _event(pb2.CHAT_EVENT_FINISHED, seq, trace_id, finished=True)
