"""P03 用例（解析侧）：`test_parser_*` 六条。

夹具 `fixtures/student_handbook.md` 是刻意设计的：多级标题、H2→H4 跳级、前言、
表格、代码块、空节都在里面，所以这些用例不需要各自构造字符串。
"""

from __future__ import annotations

from pathlib import Path

import pytest

from app.rag.parser import (
    EmptyDocumentError,
    MarkdownParser,
    ParserRegistry,
    UnsupportedFormatError,
)

FIXTURE = Path(__file__).resolve().parents[1] / "fixtures" / "student_handbook.md"


@pytest.fixture(scope="module")
def doc():
    return MarkdownParser().parse(FIXTURE.read_bytes(), "student_handbook.md")


def test_parser_h2_h3(doc) -> None:
    """① 至少 3 个 H2 节、5 个 section_path 非空的节；H1 参与路径（R2）。"""
    sections = [s for s in doc.sections if s.section_path.strip()]
    assert len([s for s in sections if s.level == 2]) >= 3
    assert len(sections) >= 5

    intro = [s for s in doc.sections if s.section_path == "（前言）"]
    assert len(intro) == 1 and "第一个标题之前" in intro[0].text

    school = next(s for s in sections if s.title == "学校简介")
    assert school.section_path == "华北电力大学学生手册 > 学校简介"


def test_parser_h3_nested(doc) -> None:
    """② H3 挂在 H2 下，路径三层；H4 不单独成节但保留 `####` 标记（R3）。"""
    sec = next(s for s in doc.sections if s.title == "申请条件")
    assert sec.section_path == "华北电力大学学生手册 > 转专业管理 > 申请条件"

    titles = [s.title for s in doc.sections]
    assert "附则" not in titles, "H4 不应单独成节"
    assert "附录" not in [t for t in titles if t == "附则"]

    body = " ".join(b.text for s in doc.sections for b in s.blocks)
    assert "#### 附则" in body, "H4 的标题行必须保留在正文里，否则层级信息丢了"
    assert "第三条" in body, "H4 下的正文不能丢"


def test_parser_heading_jump(doc) -> None:
    """③ H2 后直接 H4（成绩考核 → 免修申请）不报错，H4 内容并入父节。"""
    sec = next(s for s in doc.sections if s.title == "成绩考核")
    assert sec.section_path == "华北电力大学学生手册 > 成绩考核"
    text = " ".join(b.text for b in sec.blocks)
    assert "#### 免修申请" in text
    assert "第四条" in text


def test_parser_empty_doc() -> None:
    """④ 空文档与零标题文档都必须抛 EmptyDocumentError（R6）。"""
    parser = MarkdownParser()
    with pytest.raises(EmptyDocumentError):
        parser.parse(b"   \n\n  ", "empty.md")
    with pytest.raises(EmptyDocumentError):
        parser.parse("只有正文，没有任何标题".encode(), "no_heading.txt")


def test_parser_unsupported_ext() -> None:
    """⑤ 注册表对 .pdf/.docx 抛 UnsupportedFormatError（NFR-14 的分发能力）。

    这条与「HTTP 侧前置拒绝」是两条独立路径：上传 .pdf 由 Java 按扩展名白名单
    直接拦下（P05 验收），Python 根本收不到请求；这里验证的是解析器注册表本身。
    """
    registry = ParserRegistry()
    for name in ("a.pdf", "b.docx", "c.markdown", "d"):
        with pytest.raises(UnsupportedFormatError):
            registry.parse(b"whatever", name)
    # 支持的两种能正常解析
    assert registry.resolve("a.md").supports("a.md")
    assert registry.resolve("a.txt").supports("a.txt")


def test_parser_formula_block() -> None:
    """⑨ 单独成行的 `$$...$$` 要被识别成 formula 块，而不是普通段落。

    commonmark 不认数学语法，不特殊处理的话公式会混在段落里，切分时可能被切开。
    """
    text = "# 手册\n\n## 绩点\n\n$$\\text{GPA}=\\frac{a}{b}$$\n\n正文。\n"
    parsed = MarkdownParser().parse(text.encode(), "f.md")
    kinds = [b.kind for s in parsed.sections for b in s.blocks]
    assert "formula" in kinds, f"未识别出公式块：{kinds}"


def test_parser_subsection_recorded(doc) -> None:
    """⑩ H4 小节要记录到 Block.subsection（供切分时拼进 section_path）。"""
    sec = next(s for s in doc.sections if s.title == "申请条件")
    subs = [b.subsection for b in sec.blocks]
    assert "附则" in subs, f"H4 小节未记录：{set(subs)}"

    school = next(s for s in doc.sections if s.title == "学校简介")
    assert all(b.subsection == "" for b in school.blocks), "无 H4 的节不应带小节名"


def test_parser_clause_extract(doc) -> None:
    """⑥ 条款抽取：取首个「第X条」，支持中文数字；抽不到必须留空，不许编造。"""
    by_title = {s.title: s for s in doc.sections}
    assert by_title["申请条件"].clause == "第一条"
    assert by_title["成绩考核"].clause == "第四条"  # H2 下 H4 里的条款也算本节
    assert by_title["学校简介"].clause == "", "没有条款号时必须留空"
    assert by_title["（前言）"].clause == ""
