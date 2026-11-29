"""P03 用例（分块侧）：`test_chunker_*` 五条 + 表格保护两条。

用很小的预算（target=40 / max=60 / overlap=12 / min_tail=10）以便在小夹具上
就能触发切分、重叠、尾块合并三条路径，避免用真实手册跑单测（慢且不可控）。
"""

from __future__ import annotations

import re

import pytest

from app.rag.chunker import DocumentMeta, StructureAwareChunker
from app.rag.parser import MarkdownParser
from app.rag.tokenizer import CharRatioCounter

COUNTER = CharRatioCounter(1.5)
RATIO = 1.5
PARAMS = dict(target_tokens=40, max_tokens=60, overlap_tokens=12, min_tail_tokens=10)
META = DocumentMeta(doc_id="doc-1", version="v1", source="student_handbook.md", permission="public")

LONG_PARAGRAPH = (
    "第一条 学生应当按时参加教学计划规定的各项活动。"
    "因故不能参加的，应当事先请假并说明理由。"
    "未经批准擅自缺席的，按学校有关规定处理。"
    "请假超过一学期的，应当办理休学手续。"
    "休学期满应当及时复学，逾期不办理的按退学处理。"
)


def build(text: str, **overrides):
    doc = MarkdownParser().parse(text.encode(), "sample.md")
    params = {**PARAMS, **overrides}
    return StructureAwareChunker(COUNTER, **params).split(doc, META)


def test_chunker_max_tokens() -> None:
    """① 所有块 token_count ≤ CHUNK_MAX_TOKENS（本项目按 token 卡，不是按字符）。"""
    chunks = build(f"# 手册\n\n## 请假\n\n{LONG_PARAGRAPH}\n\n{LONG_PARAGRAPH}\n")
    assert chunks
    assert all(c.token_count <= PARAMS["max_tokens"] for c in chunks), [
        (c.chunk_index, c.token_count) for c in chunks
    ]
    # token_count 必须与 counter 口径一致，否则"不超限"就是自说自话
    assert all(c.token_count == COUNTER.count(c.text) for c in chunks)


def test_chunker_overlap() -> None:
    """② 同一节内相邻块必须重叠 ≥ CHUNK_OVERLAP_TOKENS（允许句末对齐带来的少量削减）。"""
    chunks = build(f"# 手册\n\n## 请假\n\n{LONG_PARAGRAPH}\n\n{LONG_PARAGRAPH}\n")
    assert len(chunks) >= 2, "夹具应触发切分"

    min_chars = int(PARAMS["overlap_tokens"] * RATIO * 0.8)  # 允许 20% 的句末对齐损失

    def body(c) -> str:
        # 前缀是元数据（让 embedding 看到章节），重叠发生在正文之间，比对前先剥掉
        prefix = f"{c.section_path}\n\n"
        return c.text[len(prefix):] if c.text.startswith(prefix) else c.text

    pairs = 0
    for prev, nxt in zip(chunks, chunks[1:]):
        if prev.section_path != nxt.section_path:
            continue
        pairs += 1
        a, b = body(prev), body(nxt)
        matched = max(
            (k for k in range(min(len(a), len(b), 200), 0, -1) if a[-k:] == b[:k]),
            default=0,
        )
        assert matched >= min_chars, f"块 {prev.chunk_index}→{nxt.chunk_index} 重叠仅 {matched} 字符"
    assert pairs >= 1


def test_chunker_section_order() -> None:
    """③ 块顺序 = 原文顺序，且任何一块都不跨节。"""
    text = (
        "# 手册\n\n## 甲的条款\n\n" + LONG_PARAGRAPH + "\n\n"
        "## 乙的条款\n\n" + LONG_PARAGRAPH + "\n"
    )
    chunks = build(text)
    paths = [c.section_path for c in chunks]

    # 同一节内的块必须连续出现（不允许交错）
    seen: list[str] = []
    for p in paths:
        if not seen or seen[-1] != p:
            seen.append(p)
    assert len(seen) == len(set(seen)), f"节被切开后交错：{seen}"

    assert paths[0].endswith("甲的条款") and paths[-1].endswith("乙的条款")
    # 每块正文里不应出现另一节独有的标题文本
    for c in chunks:
        assert ("乙的条款" in c.text) == c.section_path.endswith("乙的条款")


def test_chunker_min_tail_merge() -> None:
    """④ 尾块过短必须并入前块——不允许出现 < min_tail 的碎片（能被合并时）。"""
    chunks = build(f"# 手册\n\n## 条款\n\n{LONG_PARAGRAPH}\n\n短尾。\n")
    same_section = [c for c in chunks if c.section_path.endswith("条款")]
    for prev, nxt in zip(same_section, same_section[1:]):
        if nxt.token_count < PARAMS["min_tail_tokens"]:
            assert prev.token_count + nxt.token_count > PARAMS["max_tokens"], (
                f"尾块 {nxt.chunk_index} 只有 {nxt.token_count} token，却未被合并"
            )


def test_chunker_meta_complete() -> None:
    """⑤ 六个元数据字段非空（clause 允许为空，但不允许编造）。"""
    chunks = build(f"# 手册\n\n## 请假\n\n第一条 学生应当请假。\n")
    assert chunks
    for c in chunks:
        for field in ("doc_id", "title", "section_path", "version", "source", "permission"):
            assert getattr(c, field).strip(), f"字段 {field} 为空"
    # chunk_index 从 0 连续递增
    assert [c.chunk_index for c in chunks] == list(range(len(chunks)))
    assert chunks[0].clause == "第一条"


def test_chunker_table_intact() -> None:
    """⑥ 表格整体不切：普通表格必须完整落在同一块里。"""
    table = (
        "| 项目 | 比例 |\n| --- | --- |\n"
        "| 平时 | 30% |\n| 期中 | 20% |\n| 期末 | 50% |\n"
    )
    chunks = build(f"# 手册\n\n## 成绩\n\n成绩比例如下。\n\n{table}\n")
    body = "\n".join(c.text for c in chunks)
    assert "| 期末 | 50% |" in body
    holders = [c for c in chunks if "| 平时 |" in c.text]
    assert len(holders) == 1
    assert "| 期末 | 50% |" in holders[0].text, "表格被切开了"


def test_chunker_table_row_split_repeats_header() -> None:
    """⑦ 超长表格按行切，且每个续块都要重挂表头（否则续块读不懂列含义）。"""
    rows = "\n".join(f"| 学生{i} | {60 + i}分 |" for i in range(40))
    table = f"| 姓名 | 成绩 |\n| --- | --- |\n{rows}\n"
    chunks = build(f"# 手册\n\n## 成绩\n\n{table}\n", target_tokens=60, max_tokens=80)

    table_chunks = [c for c in chunks if "| 姓名 |" in c.text]
    assert len(table_chunks) >= 2, "超长表格应被切成多块"
    for c in table_chunks:
        assert c.text.count("| 姓名 | 成绩 |") == 1, "续块缺少表头"
    assert all(c.token_count <= 80 for c in chunks)


def test_chunker_formula_not_cut() -> None:
    """⑨ 块级公式必须整块落在同一块里，且不能出现在重叠尾巴的碎片中。"""
    formula = "$$\\text{平均学分绩}=\\frac{\\sum(\\text{课程成绩}\\times\\text{课程学分})}{\\sum\\text{课程学分}}$$"
    text = f"# 手册\n\n## 绩点\n\n{LONG_PARAGRAPH}\n\n{formula}\n\n{LONG_PARAGRAPH}\n"
    chunks = build(text, target_tokens=40, max_tokens=60)

    holders = [c for c in chunks if formula in c.text]
    assert len(holders) == 1, "公式必须完整出现在恰好一个块里"
    assert not any(c.text.count("$$") % 2 for c in chunks), "有块出现不成对的 $$（公式被切断）"


def test_chunker_clause_per_chunk() -> None:
    """⑩ 条款号必须按块取，不能整节共用首个条款（实测 178/476 块标错）。

    同一节里三条款挤在一起，切分成多块后，每块应标自己范围内第一条；
    若某块从条款中间开始（块内没有"第X条"），应沿用上一块，而不是回退成节首条。
    """
    text = (
        "# 手册\n\n## 学籍\n\n"
        "第十条 学生入学后应当按期注册。逾期两周未注册的，视为放弃入学资格。\n\n"
        "第十一条 学生应当按培养方案选课。未选课而擅自听课的，不计成绩。\n\n"
        "第十二条 学生请假应当履行审批手续。未履行手续的按旷课处理。\n"
    )
    chunks = build(text, target_tokens=20, max_tokens=30)
    assert len(chunks) >= 3, "夹具应触发多块"

    for c in chunks:
        body = c.text[len(f"{c.section_path}\n\n"):]
        first = next((ln for ln in body.splitlines() if "第" in ln and "条" in ln), "")
        own = re.search(r"第[一二三四五六七八九十]+条", first)
        if own:
            assert c.clause == own.group(0), f"块 {c.chunk_index} 条款号错：{c.clause} vs {own.group(0)}"
        else:
            assert c.clause.startswith("第"), f"块 {c.chunk_index} 没有条款号，应沿用上一块"


def test_chunker_clause_ignores_citation() -> None:
    """正文里的条款**引用**不能劫持块归属（如"按照第十条的规定…"）。

    这是评审发现的真实错位：块开头是"可以按照第十条的规定保留入学资格"（引用），
    真正的定义在后面（**第十二条**），早期规则会把整块标成第十条。
    """
    text = (
        "# 手册\n\n## 学籍\n\n"
        "复查中发现学生身心状况不适宜在校学习的，可以按照第十条的规定保留入学资格。\n\n"
        "**第十二条** 每学期开学时，学生应当按学校规定办理注册手续。\n"
    )
    chunks = build(text, target_tokens=200, max_tokens=300)
    assert chunks[0].clause == "第十二条", f"被引用条款劫持了：{chunks[0].clause}"


def test_chunker_clause_skips_heading_only_clause() -> None:
    """`**第七条 附则**` 这种只有标题的条款是小标题，不能作为块归属。"""
    text = (
        "# 手册\n\n## 办法\n\n"
        "**第七条 附则**\n\n"
        "**第八条** 本办法由学生处负责解释，自发布之日起施行。\n"
    )
    chunks = build(text, target_tokens=200, max_tokens=300)
    assert chunks[0].clause == "第八条", f"标题式条款被当成了归属：{chunks[0].clause}"


def test_chunker_subsection_in_path() -> None:
    """⑪ H4 小节（第X节）要进 section_path，否则同一章下多个小节无法区分。"""
    text = (
        "# 手册\n\n## 学籍管理规定\n\n### 第三章 学籍管理\n\n"
        "#### 第一节 入学与注册\n\n第八条 新生应当按期报到。\n\n"
        "#### 第二节 考核与成绩记载\n\n第九条 学生应当参加课程考核。\n"
    )
    chunks = build(text)
    paths = {c.section_path for c in chunks}
    assert any("第一节 入学与注册" in p for p in paths), f"小节未进路径：{paths}"
    assert any("第二节 考核与成绩记载" in p for p in paths), f"小节未进路径：{paths}"
    assert len(paths) >= 2, "两个小节应产出两条不同路径"


def test_chunker_prefix_section() -> None:
    """⑧ 标题前缀：开启时块正文以 section_path 开头，且不因此突破上限。"""
    chunks = build(f"# 手册\n\n## 请假\n\n{LONG_PARAGRAPH}\n", prefix_section=True)
    assert all(c.text.startswith(c.section_path) for c in chunks)
    assert all(c.token_count <= PARAMS["max_tokens"] for c in chunks)

    plain = build(f"# 手册\n\n## 请假\n\n{LONG_PARAGRAPH}\n", prefix_section=False)
    assert not any(c.text.startswith(c.section_path) for c in plain)
