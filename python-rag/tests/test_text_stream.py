"""流式文本处理：标记剥离、分帧、摘要截断。"""

from __future__ import annotations

from app.rag.text_stream import SentenceFramer, StreamingTextFilter, make_snippet


def test_marker_stripped_across_token_boundaries() -> None:
    stream = StreamingTextFilter()
    emitted: list[str] = []
    for token in ["答案", "[[C", "1]]", "继续", "。"]:
        emitted.extend(stream.feed(token))
    emitted.extend(stream.flush())

    text = "".join(emitted)
    assert "[[C" not in text
    assert text == "答案继续。"
    assert stream.citation_indices == [1]


def test_invalid_marker_is_flushed_literally() -> None:
    stream = StreamingTextFilter()
    emitted = []
    for token in ["前", "[[C", "x"]:
        emitted.extend(stream.feed(token))
    emitted.extend(stream.flush())
    assert "".join(emitted) == "前[[Cx"
    assert stream.citation_indices == []


def test_unclosed_marker_suffix_is_dropped_at_flush() -> None:
    stream = StreamingTextFilter()
    emitted = []
    for token in ["前", "[[C", "1"]:
        emitted.extend(stream.feed(token))
    emitted.extend(stream.flush())
    text = "".join(emitted)
    assert text == "前"
    assert "[[C" not in text
    assert stream.citation_indices == []


def test_framer_splits_at_sentence_boundary() -> None:
    framer = SentenceFramer(max_chars=80)
    frames = framer.feed("第一句。第二句！第三句")
    assert frames == ["第一句。", "第二句！"]
    assert framer.flush() == ["第三句"]


def test_framer_hard_splits_long_text() -> None:
    framer = SentenceFramer(max_chars=10)
    frames = framer.feed("一二三四五六七八九十十一十二")
    assert frames and all(len(f) <= 10 for f in frames)
    assert "".join(frames) + "".join(framer.flush()) == "一二三四五六七八九十十一十二"


def test_snippet_prefers_sentence_end() -> None:
    text = "第一句话。第二句话。第三句话。"
    snippet = make_snippet(text, max_chars=12)
    assert snippet.endswith("。…")
    assert "第三" not in snippet


def test_snippet_short_text_unchanged() -> None:
    assert make_snippet("很短。", max_chars=20) == "很短。"
