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


def test_empty_retrieval_refuses_without_llm(settings_factory) -> None:
    llm = MockLLMProvider(["不应被调用"])
    chunks = _run(
        settings_factory(),
        _request(),
        retriever=FakeRetriever([]),
        llm=llm,
    )
    refusal = [c for c in chunks if c.event_type == pb2.CHAT_EVENT_REFUSAL][0]
    assert refusal.refusal.reason == pb2.REFUSAL_REASON_NO_CONTEXT
    assert llm.calls == 0
    assert chunks[-1].event_type == pb2.CHAT_EVENT_FINISHED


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


def test_answer_banned_refuses_without_citation(settings_factory) -> None:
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


def test_invalid_mode_and_empty_question_abort(settings_factory) -> None:
    retriever = FakeRetriever([_chunk()])
    context = FakeContext()
    with pytest.raises(Aborted):
        _run(
            settings_factory(),
            _request(retrieval=pb2.RetrievalOptions(mode=pb2.RETRIEVAL_MODE_HYBRID)),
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
