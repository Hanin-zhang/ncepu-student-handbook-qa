"""违禁词增量匹配：跨 token、归一化、EXACT 兜底、scope。"""

from __future__ import annotations

from app.rag.banned_words import BannedWord, BannedWordMatcher, normalize_text


def test_contains_matches_across_deltas() -> None:
    matcher = BannedWordMatcher([BannedWord("违禁词")], scope="ANSWER")
    assert matcher.feed("这是违") is None
    assert matcher.feed("禁") is None
    hit = matcher.feed("词。")
    assert hit is not None
    assert hit.raw_index == 2


def test_normalization_fullwidth_and_spaces() -> None:
    matcher = BannedWordMatcher([BannedWord("ＡＢＣ")], scope="ANSWER")
    assert matcher.feed("这里 a b") is None
    assert matcher.feed("c") is not None


def test_exact_only_matches_full_text() -> None:
    matcher = BannedWordMatcher([BannedWord("违禁词", match_type="EXACT")], scope="ANSWER")
    assert matcher.feed("这是违禁词") is None
    assert matcher.check_full("违禁词") is not None
    assert matcher.check_full("这是违禁词") is None


def test_scope_filters_question_words() -> None:
    words = [BannedWord("问题词", scope="QUESTION"), BannedWord("答案词", scope="ANSWER")]
    matcher = BannedWordMatcher(words, scope="ANSWER")
    assert matcher.feed("问题词") is None
    assert matcher.feed("答案词") is not None


def test_hit_scope_reflects_matcher_scope() -> None:
    question_matcher = BannedWordMatcher(
        [BannedWord("违禁词", scope="BOTH")], scope="QUESTION"
    )
    question_hit = question_matcher.check_full("这是违禁词")
    assert question_hit is not None and question_hit.scope == "QUESTION"

    answer_matcher = BannedWordMatcher(
        [BannedWord("违禁词", scope="BOTH")], scope="ANSWER"
    )
    answer_hit = answer_matcher.feed("违禁词")
    assert answer_hit is not None and answer_hit.scope == "ANSWER"


def test_hold_only_live_overlapping_prefixes() -> None:
    matcher = BannedWordMatcher([BannedWord("一二三四五"), BannedWord("二四五")])
    assert matcher.feed("正常一二") is None
    assert matcher.safe_end == 2
    assert matcher.feed("四") is None
    assert matcher.safe_end == 3
    assert matcher.feed("六") is None
    assert matcher.safe_end == 6
    assert normalize_text(" 全 角 Ａ ") == "全角a"


def test_cached_rules_isolate_requests_and_refresh_with_content() -> None:
    words = [BannedWord("ss词")]
    first = BannedWordMatcher(words)
    second = BannedWordMatcher(words)
    assert first.feed("正常ß") is None
    assert first.safe_end == 2
    assert second.feed("词") is None
    assert second.safe_end == 1
    hit = first.feed("词")
    assert hit and hit.raw_index == 2
    assert BannedWordMatcher([]).check_full("ß词") is None
    assert BannedWordMatcher([BannedWord("新词")]).check_full("新词")
