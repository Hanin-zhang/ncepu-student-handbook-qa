"""Pipeline：事件顺序、空检索、无引用、top_k 夹紧、违禁词、LLM 错误。"""

from __future__ import annotations

import asyncio

import grpc
import pytest

from app.grpc_gen_loader import pb2
from app.models.llm_provider import LLMUnavailableError, MockLLMProvider
from app.rag.pipeline import run_chat
from app.rag.retriever import RetrievedChunk
from app.rag.skill_loader import load_skill


class Aborted(Exception):
    pass


class FakeContext:
    def __init__(self) -> None:
        self.aborted: tuple[grpc.StatusCode, str] | None = None

    async def abort(self, code, details):
        self.aborted = (code, details)
        raise Aborted(details)


class FakeRetriever:
    def __init__(self, chunks, *, raises: Exception | None = None) -> None:
        self.chunks = chunks
        self.raises = raises
        self.calls: list[dict] = []

    async def retrieve(self, question, *, top_k, score_threshold, mode):
        self.calls.append(
            {"question": question, "top_k": top_k, "threshold": score_threshold, "mode": mode}
        )
        if self.raises:
            raise self.raises
        return list(self.chunks)


def _chunk(index: int = 0, text: str = "转专业需要满足条件。") -> RetrievedChunk:
    return RetrievedChunk(
        doc_id="d1",
        title="学生手册",
        section_path="第三部分 > 转专业",
        clause="第五条",
        source="教务处",
        version="v1",
        chunk_index=index,
        text=text,
        score=0.9,
    )


def _run(settings, request, *, retriever, llm, context=None):
    async def collect():
        return [
            chunk
            async for chunk in run_chat(
                request,
                context or FakeContext(),
                settings=settings,
                skill=load_skill("campus-policy-qa"),
                retriever=retriever,
                llm=llm,
                trace_id="t-1",
            )
        ]

    return asyncio.run(collect())


def _request(**kwargs) -> pb2.ChatRequest:
    return pb2.ChatRequest(question="转专业需要什么条件？", trace_id="t-1", **kwargs)


def test_event_order_and_metadata(settings_factory) -> None:
    llm = MockLLMProvider(["转专业需要满足条件。", "具体见规定。[[C1]]"])
    chunks = _run(
        settings_factory(),
        _request(),
        retriever=FakeRetriever([_chunk()]),
        llm=llm,
    )

    types = [c.event_type for c in chunks]
    assert types[-1] == pb2.CHAT_EVENT_FINISHED
    assert pb2.CHAT_EVENT_CITATION in types
    assert types.index(pb2.CHAT_EVENT_CITATION) < types.index(pb2.CHAT_EVENT_FINISHED)
    assert [c.seq for c in chunks] == list(range(1, len(chunks) + 1))
    assert all(c.trace_id == "t-1" for c in chunks)
    assert all(c.emitted_at_ms > 0 for c in chunks)

    content = "".join(c.content for c in chunks if c.event_type == pb2.CHAT_EVENT_CONTENT)
    assert len([c for c in chunks if c.event_type == pb2.CHAT_EVENT_CONTENT]) >= 2
    assert "[[C" not in content
    citation = [c for c in chunks if c.event_type == pb2.CHAT_EVENT_CITATION][0]
    assert len(citation.citations) == 1


def test_retriever_empty_result(settings_factory) -> None:
    """灰区（Q-10，03 §10 test_retriever_empty_result）：检索为空不产生 REFUSAL，
    只发空 CITATION + FINISHED，且不调 LLM。"""
    llm = MockLLMProvider(["不应被调用"])
    chunks = _run(
        settings_factory(),
        _request(),
        retriever=FakeRetriever([]),
        llm=llm,
    )
    assert not any(c.event_type == pb2.CHAT_EVENT_REFUSAL for c in chunks)
    assert not any(c.event_type == pb2.CHAT_EVENT_CONTENT for c in chunks)
    citations = [c for c in chunks if c.event_type == pb2.CHAT_EVENT_CITATION]
    assert len(citations) == 1
    assert list(citations[0].citations) == []
    assert llm.calls == 0
    assert chunks[-1].event_type == pb2.CHAT_EVENT_FINISHED


def test_question_banned_refuses_before_retrieval_or_llm(settings_factory) -> None:
    skill = load_skill("campus-policy-qa")
    retriever = FakeRetriever([_chunk()])
    llm = MockLLMProvider(["不应被调用"])
    request = pb2.ChatRequest(
        question="包含违禁词的问题",
        trace_id="t-1",
        banned_words=[
            pb2.BannedWord(word="违禁词", scope="QUESTION", match_type="CONTAINS")
        ],
    )

    chunks = _run(settings_factory(), request, retriever=retriever, llm=llm)

    refusal = [c for c in chunks if c.event_type == pb2.CHAT_EVENT_REFUSAL]
    assert len(refusal) == 1
    assert refusal[0].refusal.reason == pb2.REFUSAL_REASON_QUESTION_BANNED
    assert refusal[0].refusal.message == skill.refusal_message
    assert not any(c.event_type == pb2.CHAT_EVENT_CITATION for c in chunks)
    assert retriever.calls == []
    assert llm.calls == 0
    assert chunks[-1].event_type == pb2.CHAT_EVENT_FINISHED


def test_out_of_domain_refuses_before_retrieval_or_llm(settings_factory) -> None:
    retriever = FakeRetriever([_chunk()])
    llm = MockLLMProvider(["不应被调用"])
    request = pb2.ChatRequest(question="今天天气怎么样", trace_id="t-1")

    chunks = _run(settings_factory(), request, retriever=retriever, llm=llm)

    refusal = [c for c in chunks if c.event_type == pb2.CHAT_EVENT_REFUSAL]
    assert len(refusal) == 1
    assert refusal[0].refusal.reason == pb2.REFUSAL_REASON_OUT_OF_DOMAIN
    assert retriever.calls == []
    assert llm.calls == 0


def test_out_of_domain_message_is_consistent(settings_factory) -> None:
    """FR-30：不同超范围问题的引导语必须逐字相同，且等于 Skill 配置。"""
    skill = load_skill("campus-policy-qa")
    messages = []
    for question in ("今天天气怎么样", "推荐几只股票", "帮我写代码"):
        chunks = _run(
            settings_factory(),
            pb2.ChatRequest(question=question, trace_id="t-1"),
            retriever=FakeRetriever([_chunk()]),
            llm=MockLLMProvider(["不应被调用"]),
        )
        refusals = [c for c in chunks if c.event_type == pb2.CHAT_EVENT_REFUSAL]
        assert len(refusals) == 1
        assert refusals[0].refusal.reason == pb2.REFUSAL_REASON_OUT_OF_DOMAIN
        messages.append(refusals[0].refusal.message)

    assert messages[0] == messages[1] == messages[2] == skill.refusal_message


def test_disabled_word_takes_effect_on_next_request(settings_factory) -> None:
    """验收④：服务端不缓存词表，去掉词条后下一次请求立即放行。"""
    question = "包含违禁词的问题"
    banned = [pb2.BannedWord(word="违禁词", scope="QUESTION", match_type="CONTAINS")]

    blocked = _run(
        settings_factory(),
        pb2.ChatRequest(question=question, trace_id="t-1", banned_words=banned),
        retriever=FakeRetriever([_chunk()]),
        llm=MockLLMProvider(["答案。[[C1]]"]),
    )
    assert any(c.event_type == pb2.CHAT_EVENT_REFUSAL for c in blocked)

    allowed = _run(
        settings_factory(),
        pb2.ChatRequest(question=question, trace_id="t-1"),
        retriever=FakeRetriever([_chunk()]),
        llm=MockLLMProvider(["答案。[[C1]]"]),
    )
    assert not any(c.event_type == pb2.CHAT_EVENT_REFUSAL for c in allowed)


def test_question_scope_word_does_not_block_answer(settings_factory) -> None:
    """scope=QUESTION 的词只在问题层生效，不应拦答案。"""
    llm = MockLLMProvider(["这是敏感词。"])
    request = _request(
        banned_words=[
            pb2.BannedWord(word="敏感词", scope="QUESTION", match_type="CONTAINS")
        ]
    )

    chunks = _run(
        settings_factory(),
        request,
        retriever=FakeRetriever([_chunk()]),
        llm=llm,
    )

    assert not any(c.event_type == pb2.CHAT_EVENT_REFUSAL for c in chunks)
    assert llm.calls == 1


def test_answer_scope_word_does_not_block_question(settings_factory) -> None:
    """scope=ANSWER 的词只用于答案层，不应拦截问题。"""
    retriever = FakeRetriever([_chunk()])
    llm = MockLLMProvider(["正常答案。[[C1]]"])
    request = pb2.ChatRequest(
        question="包含违禁词的问题",
        trace_id="t-1",
        banned_words=[
            pb2.BannedWord(word="违禁词", scope="ANSWER", match_type="CONTAINS")
        ],
    )

    chunks = _run(settings_factory(), request, retriever=retriever, llm=llm)

    assert not any(c.event_type == pb2.CHAT_EVENT_REFUSAL for c in chunks)
    assert len(retriever.calls) == 1
    assert llm.calls == 1


def test_no_citation_returns_empty_citation_not_refusal(settings_factory) -> None:
    llm = MockLLMProvider(["没有标记的答案。"])
    chunks = _run(
        settings_factory(),
        _request(),
        retriever=FakeRetriever([_chunk()]),
        llm=llm,
    )
    assert not any(c.event_type == pb2.CHAT_EVENT_REFUSAL for c in chunks)
    citation = [c for c in chunks if c.event_type == pb2.CHAT_EVENT_CITATION][0]
    assert list(citation.citations) == []
    assert llm.calls == 1


def test_top_k_clamped_to_settings(settings_factory) -> None:
    settings = settings_factory(retrieval_max_top_k=10)
    retriever = FakeRetriever([_chunk()])
    request = _request(retrieval=pb2.RetrievalOptions(top_k=1000))

    _run(settings, request, retriever=retriever, llm=MockLLMProvider(["答案。[[C1]]"]))

    assert retriever.calls[0]["top_k"] == 10


def test_guard_answer_banned(settings_factory) -> None:
    llm = MockLLMProvider(["这是违", "禁", "词。"])
    request = _request(
        banned_words=[pb2.BannedWord(word="违禁词", scope="ANSWER", match_type="CONTAINS")]
    )
    chunks = _run(
        settings_factory(),
        request,
        retriever=FakeRetriever([_chunk()]),
        llm=llm,
    )
    refusal = [c for c in chunks if c.event_type == pb2.CHAT_EVENT_REFUSAL][0]
    assert refusal.refusal.reason == pb2.REFUSAL_REASON_ANSWER_BANNED
    assert not any(c.event_type == pb2.CHAT_EVENT_CITATION for c in chunks)
    assert chunks[-1].event_type == pb2.CHAT_EVENT_FINISHED


def test_llm_error_maps_to_error_event(settings_factory) -> None:
    class FailingLLM:
        async def stream_chat(self, messages, **opts):
            raise LLMUnavailableError("upstream down")
            yield ""  # pragma: no cover

    chunks = _run(
        settings_factory(),
        _request(),
        retriever=FakeRetriever([_chunk()]),
        llm=FailingLLM(),
    )
    error = [c for c in chunks if c.event_type == pb2.CHAT_EVENT_ERROR][0]
    assert error.error.code == "LLM_UNAVAILABLE"
    assert chunks[-1].event_type == pb2.CHAT_EVENT_FINISHED


def test_hybrid_mode_selected(settings_factory):
    retriever = FakeRetriever([_chunk()])
    _run(settings_factory(), _request(retrieval=pb2.RetrievalOptions(mode=2)),
         retriever=retriever, llm=MockLLMProvider(["x"]))
    assert retriever.calls[0]["mode"] == 2


def test_invalid_mode_and_empty_question_abort(settings_factory) -> None:
    retriever = FakeRetriever([_chunk()])
    context = FakeContext()
    with pytest.raises(Aborted):
        _run(
            settings_factory(),
            _request(retrieval=pb2.RetrievalOptions(mode=999)),
            retriever=retriever,
            llm=MockLLMProvider(["x"]),
            context=context,
        )
    assert context.aborted[0] == grpc.StatusCode.INVALID_ARGUMENT

    context = FakeContext()
    with pytest.raises(Aborted):
        _run(
            settings_factory(),
            pb2.ChatRequest(question="   "),
            retriever=retriever,
            llm=MockLLMProvider(["x"]),
            context=context,
        )
    assert context.aborted[0] == grpc.StatusCode.INVALID_ARGUMENT
