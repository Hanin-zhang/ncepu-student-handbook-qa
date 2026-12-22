"""P20/P21 核对评测依据与实际手册。召回与回答由 scripts/evaluate_p20.py 验证。"""

from __future__ import annotations

import re
from pathlib import Path

import pytest
import yaml

from app.rag.parser import MarkdownParser

CASES = Path(__file__).resolve().parent / "e2e" / "traceability_cases.yaml"
HANDBOOK = Path(__file__).resolve().parents[2] / "学生手册.md"

pytestmark = pytest.mark.skipif(not HANDBOOK.exists(), reason="未找到 学生手册.md")


@pytest.fixture(scope="module", params=[CASES, CASES.with_name("keyword_cases.yaml"),
                                       CASES.with_name("holdout_cases.yaml")])
def cases(request) -> list[dict]:
    data = yaml.safe_load(request.param.read_text(encoding="utf-8"))
    return data["cases"]


@pytest.fixture(scope="module")
def doc():
    return MarkdownParser().parse(HANDBOOK.read_bytes(), HANDBOOK.name)


def test_cases_shape(cases) -> None:
    assert len(cases) >= 12, f"评测集要求 ≥12 条，当前 {len(cases)}"
    ids = [c["id"] for c in cases]
    assert len(ids) == len(set(ids)), "用例 id 重复"
    for c in cases:
        for key in ("id", "question", "expected_section", "expected_clause"):
            assert c.get(key), f"{c.get('id')} 缺少字段 {key}"
        assert c["question"].strip().endswith(("？", "?")), f"{c['id']} 的 question 应是问句"


def test_cases_match_handbook(cases, doc) -> None:
    """期望章节必须存在，期望条款必须出现在该节正文中。"""
    for case in cases:
        assert case["answer_points"]
        for item in [case, *case.get("additional_evidence", [])]:
            target = item["expected_section"]
            clause = item["expected_clause"]
            sections = [s for s in doc.sections if s.section_path.startswith(target)]
            assert sections, (case["id"], target)
            body = "\n".join(s.text for s in sections)
            parts = re.split(r"(?m)^(?=\s*\*{0,2}第[一二三四五六七八九十百零〇0-9]+条)", body)
            assert any(p.lstrip().lstrip("*").startswith(clause) and item["evidence"] in p
                       for p in parts), (case["id"], clause)


def test_cases_cover_multiple_parts(cases) -> None:
    """覆盖面检查：至少跨 3 个"部分"，避免用例全挤在同一章。"""
    parts = {re.split(r"\s*>\s*", c["expected_section"])[0] for c in cases}
    assert len(parts) >= 3, f"只覆盖了 {len(parts)} 个部分：{parts}"
