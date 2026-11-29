"""P03 端到端自测：对**真实**《学生手册》跑一遍完整解析 + 分块。

为什么单独一个文件：单元测试用的小夹具覆盖不了真实文档的体量（17 万字符、
292 个 H1~H3 标题、225 行表格）。很多问题只有全量跑才暴露——比如上一轮就是
在全文上才发现"重叠尾巴 + 新段落"会突破上限。

文件缺失时 skip，保证 CI 在没有手册副本的环境下不会红。
"""

from __future__ import annotations

import re
from pathlib import Path

import pytest

from app.rag.chunker import DocumentMeta, StructureAwareChunker
from app.rag.parser import MarkdownParser
from app.rag.tokenizer import CharRatioCounter

HANDBOOK = Path(__file__).resolve().parents[2] / "学生手册.md"

pytestmark = pytest.mark.skipif(not HANDBOOK.exists(), reason="未找到 学生手册.md")


@pytest.fixture(scope="module")
def result():
    text = HANDBOOK.read_text(encoding="utf-8")
    counter = CharRatioCounter(1.5)
    doc = MarkdownParser().parse(text.encode(), HANDBOOK.name)
    meta = DocumentMeta(doc_id="handbook", version="v1", source=HANDBOOK.name, permission="public")
    chunker = StructureAwareChunker(
        counter, target_tokens=400, max_tokens=600, overlap_tokens=80, min_tail_tokens=60
    )
    return text, counter, chunker.split(doc, meta)


def test_handbook_parsed_with_sections(result) -> None:
    text, _, chunks = result
    assert len(chunks) > 300, "全文应产出数百个块"
    assert all(c.section_path.strip() for c in chunks), "任何块都不能缺 section_path"
    assert "## 目录" not in text, "该文件应已剔除目录（目录只在 skill 中做索引指导）"


def test_handbook_respects_token_budget(result) -> None:
    _, counter, chunks = result
    over = [(c.chunk_index, c.token_count) for c in chunks if c.token_count > 600]
    assert not over, f"存在超过 CHUNK_MAX_TOKENS 的块：{over[:5]}"
    assert all(c.token_count == counter.count(c.text) for c in chunks), "token_count 口径必须自洽"


def test_handbook_clause_matches_chunk(result) -> None:
    """每块的 clause 必须是本块内第一个「有正文的条款定义」，且不能把引用当归属。

    这条守三件事：
    1. 不能按节取首条（否则整章共用第一个条款号）；
    2. 正文里的 `按照第十条的规定…` 是引用，不能算本块归属；
    3. `**第七条 附则**` 这类只有标题没正文的行是小标题，也不算归属。
    块内一个定义都没有（被切开的续块）时，允许沿用上一块。
    """
    _, _, chunks = result

    def first_definition(text: str) -> str:
        for m in re.finditer(r"(?m)^[ \t]*\*{0,2}[ \t]*(第[一二三四五六七八九十百零〇\d]+条)", text):
            line_end = text.find("\n", m.start())
            line = text[m.start(): line_end if line_end != -1 else len(text)]
            rest = line.split(m.group(1), 1)[-1].strip().strip("*").strip()
            if len(rest) > 12 or rest.endswith(("。", "！", "？", "；", "：", ":", "，")):
                return m.group(1)
        return ""

    def section_key(path: str) -> str:
        # H4 小节（第X节）属于同一个 H1~H3 节，条款续接不应在这里断开
        parts = path.split(" > ")
        if parts and re.fullmatch(r"第[一二三四五六七八九十百零〇\d]+节.*", parts[-1]):
            parts = parts[:-1]
        return " > ".join(parts)

    problems = []
    carry = ""
    current_section = ""
    for c in chunks:
        key = section_key(c.section_path)
        if key != current_section:  # 续接只在同一节内生效
            carry = ""
            current_section = key
        body = c.text[len(f"{c.section_path}\n\n"):]
        own = first_definition(body)
        if own:
            if own != c.clause:
                problems.append((c.chunk_index, c.clause, own))
            carry = own
        else:
            # 块内无定义时，允许三种来源：沿用上一块、留空、或来自"标题即条款"的小节名
            allowed = {carry, ""}
            last = c.section_path.split(" > ")[-1].strip().lstrip("#").strip()
            head = re.match(r"(第[一二三四五六七八九十百零〇\d]+条)", last)
            if head:
                allowed.add(head.group(1))
            if c.clause not in allowed:
                problems.append((c.chunk_index, c.clause, f"应属于 {allowed}"))
    assert not problems, f"{len(problems)} 块条款号与正文不符：{problems[:5]}"


def test_handbook_paths_are_specific(result) -> None:
    """路径要有区分度：H4 小节进路径后，唯一路径数量应接近有正文的节数。"""
    _, _, chunks = result
    paths = {c.section_path for c in chunks}
    assert len(paths) >= 270, f"唯一路径只有 {len(paths)} 个，疑似小节未进路径"
    assert any("第一节" in p or "第二节" in p for p in paths), "第X节 未出现在任何路径里"


def test_handbook_overlap_within_section(result) -> None:
    _, _, chunks = result
    pairs = 0
    zero = 0
    for prev, nxt in zip(chunks, chunks[1:]):
        if prev.section_path != nxt.section_path:
            continue
        pairs += 1
        a = prev.text[len(f"{prev.section_path}\n\n"):]
        b = nxt.text[len(f"{nxt.section_path}\n\n"):]
        matched = max(
            (k for k in range(min(len(a), len(b), 300), 0, -1) if a[-k:] == b[:k]),
            default=0,
        )
        if matched == 0:
            zero += 1
    assert pairs > 50, "全文应有大量同节相邻对"
    # 允许极少数零重叠：上一块以表格/公式结尾时，为避免碎片宁可不重叠
    assert zero / pairs <= 0.02, f"{zero}/{pairs} 对同节无重叠，超出容忍范围"


def test_handbook_meta_complete(result) -> None:
    _, _, chunks = result
    for c in chunks:
        for field in ("doc_id", "title", "section_path", "version", "source", "permission"):
            assert getattr(c, field).strip(), f"{field} 不能为空"
    assert [c.chunk_index for c in chunks] == list(range(len(chunks)))


def test_handbook_content_coverage(result) -> None:
    """覆盖率：正文按 20 字窗切片，99% 以上必须能被找到（切分不许丢内容）。"""
    text, _, chunks = result
    norm = lambda s: re.sub(r"\s+", "", s)  # noqa: E731
    body = "".join(
        ln for ln in text.splitlines()
        if ln.strip() and not ln.lstrip().startswith("#")
    )
    # 每块正文前都挂了 section_path 前缀，算覆盖率时先剥掉，
    # 否则"跨块的 20 字窗"会因为中间插了路径文字而查不到（不是内容丢失）
    def body_of(c) -> str:
        prefix = f"{c.section_path}\n\n"
        return c.text[len(prefix):] if c.text.startswith(prefix) else c.text

    src, blob = norm(body), norm("".join(body_of(c) for c in chunks))
    windows = [src[i:i + 20] for i in range(0, max(len(src) - 20, 0), 20)]
    hit = sum(1 for w in windows if w in blob)
    assert hit / len(windows) >= 0.99, f"覆盖率仅 {hit / len(windows):.3f}"


def test_handbook_tables_not_broken(result) -> None:
    """表格整体不切：原文每个表格行都必须原样出现在某个块里。"""
    text, _, chunks = result
    rows = [ln for ln in text.splitlines() if ln.strip().startswith("|")]
    assert rows, "手册应包含表格"
    blob = "\n".join(c.text for c in chunks)
    missing = [r for r in rows if r not in blob]
    assert not missing, f"{len(missing)} 行表格被切断，例如：{missing[:2]}"


def test_handbook_formulas_intact(result) -> None:
    """块级公式（$$...$$）必须整块保留，且不允许出现不成对的 $$。"""
    text, _, chunks = result
    formulas = [
        ln.strip() for ln in text.splitlines()
        if ln.strip().startswith("$$") and ln.strip().endswith("$$")
    ]
    assert formulas, "手册应包含块级公式（平均学分绩、GPA、综测成绩）"

    blob = "\n".join(c.text for c in chunks)
    missing = [f for f in formulas if f not in blob]
    assert not missing, f"{len(missing)} 个公式没有完整保留：{missing[:2]}"

    broken = [c.chunk_index for c in chunks if c.text.count("$$") % 2]
    assert not broken, f"这些块出现不成对的 $$（重叠尾巴截断了公式）：{broken}"


def test_handbook_no_headerless_table_fragment(result) -> None:
    """不允许出现"以表格行开头但没有表头"的块（重叠尾巴造成的残表）。"""
    _, _, chunks = result
    sep = re.compile(r"^\|[\s:\-|]+\|$")
    bad = []
    for c in chunks:
        body = c.text[len(f"{c.section_path}\n\n"):].lstrip()
        lines = body.splitlines()
        if lines and lines[0].startswith("|"):
            if len(lines) < 2 or not sep.match(lines[1].strip()):
                bad.append(c.chunk_index)
    assert not bad, f"这些块以表格行开头却缺表头：{bad}"


def test_handbook_clause_coverage(result) -> None:
    """条款号不丢：原文出现的每个「第X条」都应至少出现在一个块里。"""
    text, _, chunks = result
    clauses = set(re.findall(r"第[一二三四五六七八九十百零〇\d]+条", text))
    blob = "".join(c.text for c in chunks)
    missing = [c for c in clauses if c not in blob]
    assert not missing, f"以下条款号没有落进任何块：{missing[:5]}"
