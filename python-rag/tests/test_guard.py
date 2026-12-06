"""问题层 Guard：黑名单、超范围词、scope、归一化、配置 fail-fast。"""

from __future__ import annotations

from pathlib import Path

import pytest

from app.rag.banned_words import BannedWord
from app.rag.guard import Guard, GuardConfigError, GuardReason
from app.rag.skill_loader import Skill, load_skill


def _skill(tmp_path: Path, extra_yaml: str = "") -> Skill:
    skill_dir = tmp_path / "campus-test"
    skill_dir.mkdir()
    (skill_dir / "SKILL.md").write_text("system prompt", encoding="utf-8")
    config = "refusal_message: 统一引导语\n" + extra_yaml
    (skill_dir / "config.yaml").write_text(config, encoding="utf-8")
    return load_skill("campus-test", base_dir=tmp_path)


def test_question_banned_contains(tmp_path: Path) -> None:
    guard = Guard(_skill(tmp_path, "out_of_domain_keywords: [天气]\n"))

    result = guard.check_question(
        "这是敏感词的问题", [BannedWord("敏感词", "QUESTION", "CONTAINS")]
    )

    assert result.blocked is True
    assert result.reason == GuardReason.QUESTION_BANNED
    assert result.hit == "敏感词"


def test_scope_respected(tmp_path: Path) -> None:
    guard = Guard(_skill(tmp_path, "out_of_domain_keywords: [天气]\n"))
    answer_only = [BannedWord("敏感词", "ANSWER", "CONTAINS")]
    question_only = [BannedWord("敏感词", "QUESTION", "CONTAINS")]
    both = [BannedWord("敏感词", "BOTH", "CONTAINS")]

    assert guard.check_question("这是敏感词的问题", answer_only).blocked is False
    assert guard.check_question("这是敏感词的问题", question_only).blocked is True
    assert guard.check_question("这是敏感词的问题", both).blocked is True


def test_out_of_domain(tmp_path: Path) -> None:
    guard = Guard(_skill(tmp_path, "out_of_domain_keywords: [天气]\n"))

    result = guard.check_question("今天天气怎么样", [])

    assert result.blocked is True
    assert result.reason == GuardReason.OUT_OF_DOMAIN
    assert result.hit == "天气"


def test_exact_word_is_treated_as_contains(tmp_path: Path) -> None:
    """一期只做 CONTAINS：历史 EXACT 数据也按子串匹配，不能退化成整句等值。"""
    guard = Guard(_skill(tmp_path, "out_of_domain_keywords: [天气]\n"))

    result = guard.check_question(
        "这是敏感词的问题", [BannedWord("敏感词", "QUESTION", "EXACT")]
    )

    assert result.blocked is True
    assert result.reason == GuardReason.QUESTION_BANNED


def test_normalization_fullwidth_and_spaces(tmp_path: Path) -> None:
    guard = Guard(_skill(tmp_path, "out_of_domain_keywords: [写代码]\n"))

    assert guard.check_question("帮我写 代 码", []).blocked is True
    banned = [BannedWord("ＡＢＣ", "QUESTION", "CONTAINS")]
    assert guard.check_question("a b c", banned).blocked is True


def test_missing_out_of_domain_keywords_disables_domain_check(tmp_path: Path) -> None:
    guard = Guard(_skill(tmp_path))  # 没有 out_of_domain_keywords

    assert guard.check_question("今天天气怎么样", []).blocked is False


def test_refusal_message_comes_from_skill(tmp_path: Path) -> None:
    guard = Guard(_skill(tmp_path, "out_of_domain_keywords: [天气]\n"))

    assert guard.refusal_message == "统一引导语"


@pytest.mark.parametrize(
    "bad_yaml",
    [
        "out_of_domain_keywords: 天气\n",       # 不是列表
        "out_of_domain_keywords:\n  - ''\n",   # 空关键词
        "out_of_domain_keywords:\n  - 123\n",  # 非字符串
    ],
)
def test_invalid_keywords_fail_fast(tmp_path: Path, bad_yaml: str) -> None:
    skill = _skill(tmp_path, bad_yaml)

    with pytest.raises(GuardConfigError):
        Guard(skill)
