"""问答侧处理管线（03 §4.3）。

P06 负责步骤 3–7、9–10：

    问题向量化 → Qdrant 检索 → Prompt 组装 → LLM 流式生成
    → 引用标记解析 → 引用去重排序 → 输出

P07 补上步骤 1–2：

    问题层违禁词 → 超范围关键词 → 检索

两步都发生在检索之前；命中只发 ``REFUSAL + FINISHED``，不向量化、不调 LLM。
检索为空属于“灰区”，按 Q-10 降级为**空 CITATION + FINISHED**，不产生 REFUSAL。

答案层的**增量**违禁词匹配（B 机制）仍在 ``AnswerStream`` 内完成，因为它必须
边流边判。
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
from app.rag.guard import Guard, GuardReason
from app.models.llm_provider import LLMError
from app.rag.retriever import RetrievalError, VectorRetriever
from app.rag.skill_loader import Skill

logger = logging.getLogger("rag_service.pipeline")

_REFUSAL_REASON = {
    GuardReason.QUESTION_BANNED: pb2.REFUSAL_REASON_QUESTION_BANNED,
    GuardReason.OUT_OF_DOMAIN: pb2.REFUSAL_REASON_OUT_OF_DOMAIN,
}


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
    guard: Guard | None = None,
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

    banned_words = from_proto_words(request.banned_words)
    guard = guard or Guard(skill)
    guard_result = guard.check_question(question, banned_words)
    if guard_result.blocked:
        # 只记原因/命中词长度，不记问题原文、不记词条原文（NFR-12 / Q-13）。
        logger.warning(
            "问题被拦截 reason=%s hit_len=%d banned_words=%d version=%d trace_id=%s",
            guard_result.reason.value if guard_result.reason else "UNKNOWN",
            len(guard_result.hit or ""),
            len(banned_words),
            request.banned_words_version,
            trace_id,
        )
        yield _event(
            pb2.CHAT_EVENT_REFUSAL,
            seq,
            trace_id,
            refusal=pb2.RefusalInfo(
                reason=_REFUSAL_REASON[guard_result.reason],
                message=guard.refusal_message,
            ),
        )
        seq += 1
        yield _event(pb2.CHAT_EVENT_FINISHED, seq, trace_id, finished=True)
        return

    logger.info(
        "chat guard pass banned_words=%d version=%d trace_id=%s",
        len(banned_words),
        request.banned_words_version,
        trace_id,
    )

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
        # 灰区（Q-10）：关键词未命中且检索为空。无依据不生成，因此不调 LLM；
        # 但也不映射成 REFUSAL——只发空 CITATION + FINISHED，由前端显示
        # no_citation_hint（“未找到直接依据”）。
        logger.info("检索为空，返回空引用 trace_id=%s", trace_id)
        yield _event(pb2.CHAT_EVENT_CITATION, seq, trace_id, citations=[])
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
        banned_words=banned_words,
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
