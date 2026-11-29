"""溯源用例初稿的**自洽性**检查。

P03 只负责起草用例，P15 才定稿执行。但如果初稿的期望值在手册里根本对不上，
到了 P15 必然返工。这里做三件事：

1. 结构合法：字段齐全、条数 ≥ 10、id 唯一；
2. `expected_section` 能在解析结果里找到对应节（软约束，允许命中子节）；
3. `expected_clause` 真的出现在该节正文里（硬约束，防手写错条款号）。

这不能证明"检索能答对"，只能证明"用例本身没写错"——两件事要分开。
"""

from __future__ import annotations

import re
from pathlib import Path

import pytest
import yaml

from app.rag.parser import MarkdownParser

CASES = Path(__file__).resolve().parent / "e2e" / "traceability_cases.yaml"
HANDBOOK = Path(__file__).resolve().parents[2] / "学生手册.md"

pytestmark = pytest.mark.skipif(not HANDBOOK.exists(), reason="未找到 学生手册.md")


@pytest.fixture(scope="module")
def cases() -> list[dict]:
    data = yaml.safe_load(CASES.read_text(encoding="utf-8"))
    return data["cases"]


@pytest.fixture(scope="module")
def doc():
    return MarkdownParser().parse(HANDBOOK.read_bytes(), HANDBOOK.name)


def test_cases_shape(cases) -> None:
    assert len(cases) >= 10, f"初稿要求 ≥10 条，当前 {len(cases)}"
    ids = [c["id"] for c in cases]
    assert len(ids) == len(set(ids)), "用例 id 重复"
    for c in cases:
        for key in ("id", "question", "expected_section", "expected_clause"):
            assert c.get(key), f"{c.get('id')} 缺少字段 {key}"
        assert c["question"].strip().endswith(("？", "?")), f"{c['id']} 的 question 应是问句"


def test_cases_match_handbook(cases, doc) -> None:
    """期望章节必须存在，期望条款必须出现在该节正文中。"""
    problems: list[str] = []
    for c in cases:
        target = c["expected_section"].strip()
        hits = [s for s in doc.sections if s.section_path.startswith(target)]
        if not hits:
            problems.append(f"{c['id']}：找不到章节 {target}")
            continue
        clause = c["expected_clause"].strip()
        if not any(clause in s.text or s.clause == clause for s in hits):
            problems.append(f"{c['id']}：章节命中，但正文里没有 {clause}")
    assert not problems, "用例与手册不一致：\n" + "\n".join(problems)


def test_cases_cover_multiple_parts(cases) -> None:
    """覆盖面检查：至少跨 3 个"部分"，避免用例全挤在同一章。"""
    parts = {re.split(r"\s*>\s*", c["expected_section"])[0] for c in cases}
    assert len(parts) >= 3, f"只覆盖了 {len(parts)} 个部分：{parts}"
