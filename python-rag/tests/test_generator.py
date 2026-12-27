"""Generator / AnswerStream：引用解析、去重、分帧、违禁词停止、无引用降级。"""

from __future__ import annotations

import asyncio

from app.models.llm_provider import MockLLMProvider
from app.rag.banned_words import BannedWord
from app.rag.generator import (
    AnswerContent,
    AnswerRefusal,
    AnswerResult,
    AnswerStream,
    build_messages,
    parse_citations,
    select_chunks_within_budget,
)
from app.rag.retriever import RetrievedChunk
from app.rag.skill_loader import load_skill


def _chunk(
    index: int,
    text: str,
    *,
    clause: str = "",
    score: float = 0.9,
    path: str = "第三部分 > 转专业",
) -> RetrievedChunk:
    return RetrievedChunk(
        doc_id="d1",
        title="学生手册",
        section_path=path,
        clause=clause,
        source="教务处",
        version="v1",
        chunk_index=index,
        text=text,
        score=score,
    )


def _run(stream: AnswerStream):
    async def collect():
        return [event async for event in stream.events()]

    return asyncio.run(collect())


def test_parse_citations_and_strip() -> None:
    chunks = [_chunk(0, "正文一。", clause="第五条"), _chunk(1, "正文二。", clause="第六条")]
    cleaned, citations = parse_citations("答案[[C1]] 和 [[C2]]。", chunks)

    assert "[[C" not in cleaned
    assert [c.rank for c in citations] == [1, 2]
    assert [c.clause for c in citations] == ["第五条", "第六条"]


def test_dedup_same_clause_but_keep_empty_clause_chunks() -> None:
    chunks = [
        _chunk(0, "同 clause", clause="第五条"),
        _chunk(1, "同 clause 的另一块", clause="第五条"),
        _chunk(2, "空 clause A", clause=""),
        _chunk(3, "空 clause B", clause=""),
    ]
    _, citations = parse_citations("[[C1]][[C2]][[C3]][[C4]]", chunks)
    assert len(citations) == 3  # C1/C2 合并；C3/C4 按 chunk_index 区分


def test_invalid_marker_dropped() -> None:
    chunks = [_chunk(0, "正文")]
    _, citations = parse_citations("答案[[C99]]", chunks)
    assert citations == []


def test_budget_drops_low_score_but_keeps_order() -> None:
    chunks = [_chunk(0, "高分" * 50, score=0.9), _chunk(1, "低分" * 50, score=0.1)]
    kept = select_chunks_within_budget(
        chunks, budget_tokens=20, fixed_text="system prompt"
    )
    assert [c.chunk_index for c in kept] == [0]


def test_budget_tie_preserves_first_rank():
    chunks = [_chunk(i, "条文" * 50, score=0.25) for i in range(2)]
    assert select_chunks_within_budget(chunks, budget_tokens=20, fixed_text="") == chunks[:1]


def test_build_messages_contains_context_and_system() -> None:
    skill = load_skill("campus-policy-qa")
    messages = build_messages(skill, "转专业？", [_chunk(0, "正文", clause="第五条")])
    assert messages[0]["role"] == "system"
    assert "[[C1]]" in messages[0]["content"]
    assert "[C1]" in messages[-1]["content"]
    assert "转专业？" in messages[-1]["content"]


def test_answer_stream_parses_split_marker() -> None:
    llm = MockLLMProvider(["答案", "[[C", "1]]", "。更多。[[C2]]"])
    chunks = [_chunk(0, "正文一"), _chunk(1, "正文二")]
    events = _run(
        AnswerStream(llm, [{"role": "user", "content": "q"}], chunks, refusal_message="拒绝")
    )

    contents = [e for e in events if isinstance(e, AnswerContent)]
    result = [e for e in events if isinstance(e, AnswerResult)][0]
    text = "".join(e.text for e in contents)
    assert "[[C" not in text
    assert [c.rank for c in result.citations] == [1, 2]
    assert llm.calls == 1


def test_answer_stream_no_citation_returns_empty() -> None:
    llm = MockLLMProvider(["没有标记的答案。"])
    events = _run(
        AnswerStream(
            llm,
            [{"role": "user", "content": "q"}],
            [_chunk(0, "正文")],
            refusal_message="拒绝",
        )
    )
    result = [e for e in events if isinstance(e, AnswerResult)][0]
    assert result.citations == ()
    assert llm.calls == 1
    assert not any(isinstance(e, AnswerRefusal) for e in events)


def test_answer_stream_stops_on_banned_word_without_leaking_it() -> None:
    llm = MockLLMProvider(["这是违", "禁", "词。"])
    events = _run(
        AnswerStream(
            llm,
            [{"role": "user", "content": "q"}],
            [_chunk(0, "正文")],
            banned_words=[BannedWord("违禁词")],
            refusal_message="命中",
        )
    )
    text = "".join(e.text for e in events if isinstance(e, AnswerContent))
    assert "违禁" not in text
    refusal = [e for e in events if isinstance(e, AnswerRefusal)]
    assert refusal and refusal[0].reason == "ANSWER_BANNED"


def test_banned_word_split_by_citation_never_sent() -> None:
    events = _run(AnswerStream(
        MockLLMProvider(["正常。违[[C", "1]]禁词。", "后续。"]),
        [], [_chunk(0, "正文")], banned_words=[BannedWord("违禁词")],
        refusal_message="命中", frame_max_chars=1,
    ))
    text = "".join(e.text for e in events if isinstance(e, AnswerContent))
    assert text == "正常。"
    assert isinstance(events[-1], AnswerRefusal)
    assert not any(isinstance(e, AnswerResult) for e in events)


def test_banned_prefix_with_long_whitespace_never_sent() -> None:
    events = _run(AnswerStream(
        MockLLMProvider(["正常。Ａ", " " * 100, "Ｂ", "Ｃ。"]),
        [], [], banned_words=[BannedWord("abc")],
        refusal_message="命中", frame_max_chars=1,
    ))
    assert "".join(e.text for e in events if isinstance(e, AnswerContent)) == "正常。"
    assert isinstance(events[-1], AnswerRefusal)


def test_safe_partial_prefix_is_released_and_citation_preserved() -> None:
    events = _run(AnswerStream(
        MockLLMProvider(["申请。转", "[[C1]]", "学。转专"]),
        [], [_chunk(0, "正文")], banned_words=[BannedWord("转专业")],
        refusal_message="命中", frame_max_chars=1,
    ))
    result = events[-1]
    assert isinstance(result, AnswerResult)
    assert "".join(e.text for e in events if isinstance(e, AnswerContent)) == result.content
    assert result.content == "申请。转学。转专"
    assert len(result.citations) == 1


def test_answer_stream_exact_word_checked_at_end() -> None:
    llm = MockLLMProvider(["违禁词"])
    events = _run(
        AnswerStream(
            llm,
            [{"role": "user", "content": "q"}],
            [_chunk(0, "正文")],
            banned_words=[BannedWord("违禁词", match_type="EXACT")],
            refusal_message="命中",
        )
    )
    assert any(isinstance(e, AnswerRefusal) for e in events)
    assert not any(isinstance(e, AnswerContent) for e in events)
