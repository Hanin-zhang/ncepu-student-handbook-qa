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

import asyncio
import logging
import time
from collections.abc import AsyncIterator

import grpc

from app.config import Settings
from app.grpc_gen_loader import pb2
from app.models.llm_provider import LLMError
from app.rag.banned_words import BannedWordMatcher, from_proto_words
from app.rag.context import QueryContext, resolve_question, timing_evidence
from app.rag.evidence import direct_article, exam_evidence, organize, sensitive, supported
from app.rag.generator import (
    AnswerContent,
    AnswerRefusal,
    AnswerResult,
    AnswerStream,
    CitationData,
    build_citations,
    build_messages,
    select_chunks_within_budget,
)
from app.rag.guard import Guard, GuardReason
from app.rag.hybrid_retriever import HybridRetriever
from app.rag.memory import BULLET_POINTS, CLAUSES_FIRST, explicit_preference, format_answer, format_memories
from app.rag.retriever import RetrievalError, VectorRetriever
from app.rag.session_context import prepare_context
from app.rag.skill_loader import Skill
from app.rag.tokenizer import CharRatioCounter
from app.store.memory_store import MemoryStore

logger = logging.getLogger("rag_service.pipeline")
_blocked_counts: dict[str, int] = {}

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


def _complete_reply(trace_id, text, citations=()):
    return (
        _event(pb2.CHAT_EVENT_CONTENT, 1, trace_id, content=text),
        _event(pb2.CHAT_EVENT_CITATION, 2, trace_id, citations=[_to_proto_citation(c) for c in citations]),
        _event(pb2.CHAT_EVENT_FINISHED, 3, trace_id, finished=True),
    )


async def run_chat(
    request,
    context,
    *,
    settings: Settings,
    skill: Skill,
    retriever: VectorRetriever | HybridRetriever,
    llm,
    trace_id: str,
    guard: Guard | None = None,
    memory_store: MemoryStore | None = None,
) -> AsyncIterator[pb2.ChatChunk]:
    seq = 1
    question = (request.question or "").strip()
    if not question:
        await _abort(context, grpc.StatusCode.INVALID_ARGUMENT, "问题不能为空")

    mode = _retrieval_mode(request)
    if mode not in (0, 1, pb2.RETRIEVAL_MODE_HYBRID):
        await _abort(
            context,
            grpc.StatusCode.INVALID_ARGUMENT,
            f"不支持的检索模式，retrieval.mode={mode}",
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
        reason = guard_result.reason.value if guard_result.reason else "UNKNOWN"
        count = _blocked_counts.get(reason, 0) + 1
        _blocked_counts[reason] = count
        if count % 100 == 1:
            logger.warning("问题被拦截 reason=%s total=%d trace_id=%s", reason, count, trace_id)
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
    conversation = prepare_context(request, guard, banned_words, settings)
    preference, preference_only = explicit_preference(question)

    async def save_preference() -> bool:
        try:
            await asyncio.wait_for(
                memory_store.save(request.user_id, request.session_id, preference),
                timeout=settings.memory_timeout_seconds,
            )
            return True
        except Exception as exc:
            logger.warning("长期记忆写入失败 trace_id=%s type=%s", trace_id, type(exc).__name__)
            return False

    if preference_only:
        message = "当前会话的长期记忆已关闭或暂不可用。"
        if memory_store:
            saved = await save_preference()
            message = "已保存这条回答偏好。" if saved else "这次未能确认保存回答偏好，请稍后再试。"
        for event in _complete_reply(trace_id, message):
            yield event
        return

    query = resolve_question(question, (), previous_subject=conversation.subject)
    if query.clarify:
        for event in _complete_reply(trace_id, "你想问的是哪项学生手册事项？请带上事项名称再问一次。"):
            yield event
        return
    if query.question != question and guard.check_question(query.question, banned_words).blocked:
        query = QueryContext(question)
    search_question = query.question
    follow_up = search_question != question

    try:
        retrieval_start = time.perf_counter()
        active_web_ids = tuple(request.retrieval.active_web_ids)
        chunks = await retriever.retrieve(
            search_question,
            top_k=top_k,
            score_threshold=threshold,
            mode=mode,
            **({"active_web_ids": active_web_ids} if active_web_ids else {}),
        )

    except RetrievalError as exc:
        logger.warning("检索不可用 trace_id=%s: %s", trace_id, exc)
        await _abort(context, grpc.StatusCode.UNAVAILABLE, "retrieval")

    logger.debug("retrieval_ms=%.2f trace_id=%s", (time.perf_counter() - retrieval_start) * 1000, trace_id)
    if not chunks:
        if follow_up:
            for event in _complete_reply(trace_id, "这次没有找到可直接引用的条文。请补充你想查询的具体事项。"):
                yield event
            return
        # 灰区（Q-10）：关键词未命中且检索为空。无依据不生成，因此不调 LLM；
        # 但也不映射成 REFUSAL——只发空 CITATION + FINISHED，由前端显示
        # no_citation_hint（“未找到直接依据”）。
        logger.info("检索为空，返回空引用 trace_id=%s", trace_id)
        yield _event(pb2.CHAT_EVENT_CITATION, seq, trace_id, citations=[])
        seq += 1
        yield _event(pb2.CHAT_EVENT_FINISHED, seq, trace_id, finished=True)
        return

    fixed_text = skill.system_prompt + search_question
    kept = select_chunks_within_budget(
        organize(search_question, chunks),
        budget_tokens=settings.prompt_budget_tokens,
        fixed_text=fixed_text,
    )
    memory_context = ""
    preferences = []
    if memory_store:
        counter = CharRatioCounter()
        remaining = settings.prompt_budget_tokens - counter.count(fixed_text)
        remaining -= sum(counter.count(chunk.text) for chunk in kept)
        budget = min(settings.memory_prompt_tokens, remaining)
        if budget > 0:
            try:
                memories = await asyncio.wait_for(
                    memory_store.search(request.user_id),
                    timeout=settings.memory_timeout_seconds,
                )
                memory_context = format_memories(memories, budget)
                applied_lines = set(memory_context.splitlines())
                preferences = [value for value in memories if f"- {value}" in applied_lines]
            except Exception as exc:
                logger.warning("长期记忆检索失败 trace_id=%s type=%s", trace_id, type(exc).__name__)

    evidence = (direct_article(search_question, kept) or exam_evidence(search_question, kept)
                or timing_evidence(query, kept))
    if evidence:
        citations = build_citations(range(1, len(evidence) + 1), evidence,
                                    snippet_length=settings.citation_snippet_length)
        answer = format_answer("\n\n".join(item.text for item in evidence), citations, preferences)
        if not BannedWordMatcher(banned_words, scope="ANSWER").check_full(answer):
            if preference and memory_store:
                await save_preference()
            for event in _complete_reply(trace_id, answer, citations):
                yield event
            return

    # Keep streaming for ordinary answers. A follow-up without direct evidence or an
    # explicit layout preference needs the final citations before the text can be shown.
    verify = sensitive(search_question, kept)
    buffer_answer = verify or follow_up or CLAUSES_FIRST in preferences or BULLET_POINTS in preferences
    messages = build_messages(skill, search_question, kept, memory_context=memory_context)
    if conversation.turns or conversation.summary:
        # 按实际格式计算剩余空间，包含资料标题、编号、偏好及会话边界提示。
        counter = CharRatioCounter()
        template = build_messages(
            skill, search_question, kept, memory_context=memory_context, conversation_context=" ",
        )
        remaining = settings.prompt_budget_tokens - sum(counter.count(m["content"]) for m in template)
        context_text = conversation.render(
            min(settings.context_prompt_tokens, remaining), settings.context_recent_turns,
        )
        if context_text:
            messages = build_messages(
                skill, search_question, kept, memory_context=memory_context, conversation_context=context_text,
            )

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
        model_start = time.perf_counter()
        first_event = True
        async for event in stream.events():
            if first_event:
                first_event = False
                logger.debug("model_first_event_ms=%.2f trace_id=%s", (time.perf_counter() - model_start) * 1000, trace_id)
            if isinstance(event, AnswerContent):
                if not event.text:
                    continue
                if buffer_answer:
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
                if buffer_answer:
                    if (follow_up and not event.citations) or (verify and not supported(
                            search_question, event.content, event.citations, kept)):
                        for reply in _complete_reply(trace_id, "这次没有找到可直接引用的条文。请补充你想查询的具体事项。"):
                            yield reply
                        return
                    answer = format_answer(event.content, event.citations, preferences)
                    if BannedWordMatcher(banned_words, scope="ANSWER").check_full(answer):
                        yield _event(pb2.CHAT_EVENT_REFUSAL, seq, trace_id, refusal=pb2.RefusalInfo(
                            reason=pb2.REFUSAL_REASON_ANSWER_BANNED, message=guard.refusal_message,
                        ))
                        yield _event(pb2.CHAT_EVENT_FINISHED, seq + 1, trace_id, finished=True)
                        return
                    if answer:
                        yield _event(pb2.CHAT_EVENT_CONTENT, seq, trace_id, content=answer)
                        seq += 1
                # 空引用也显式发 CITATION：Java/前端据此区分“确实没有引用”与“事件丢失”。
                yield _event(
                    pb2.CHAT_EVENT_CITATION,
                    seq,
                    trace_id,
                    citations=[_to_proto_citation(c) for c in event.citations],
                )
                seq += 1
                if preference and memory_store and event.content.strip():
                    await save_preference()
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
