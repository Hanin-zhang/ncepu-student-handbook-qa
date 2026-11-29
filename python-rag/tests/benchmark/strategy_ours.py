"""方案 A：自研（03 号 §4.2.1 / §4.2.2 的原型实现）。

只实现对比所需的部分：标题栈 → `section_path`、按段落切块、同节内 overlap、尾块合并。
**不含**条款抽取、六元数据组装（那些不影响本次比对的三个指标）。

解析用 markdown-it-py 的 token 流而非正则：token 的 `map` 字段直接给出标题所在行号，
据此切正文区间，不会被代码块里的 `#` 干扰。
"""

from __future__ import annotations

import re
from dataclasses import dataclass

from markdown_it import MarkdownIt

from base import PARAMS, ChunkRecord, EmptyDocumentError

_MD = MarkdownIt("commonmark").enable("table")
_SECTION_MAX_LEVEL = 3  # H4 及更深不单独成节（R3）


@dataclass
class Section:
    path: str
    title: str
    level: int
    body: str


def parse_sections(text: str) -> list[Section]:
    tokens = _MD.parse(text)
    lines = text.splitlines(keepends=True)

    heads: list[dict] = []
    for i, tok in enumerate(tokens):
        if tok.type != "heading_open" or tok.map is None:
            continue
        title = ""
        if i + 1 < len(tokens) and tokens[i + 1].type == "inline":
            title = tokens[i + 1].content.strip()
        heads.append(
            {"level": int(tok.tag[1]), "title": title, "start": tok.map[0], "end": tok.map[1]}
        )

    if not heads:
        raise EmptyDocumentError("文档没有任何标题，无法生成 section_path")

    # ★ 只有 H1~H3 成节；H4+ 不是节，它们的#### 标题与正文都归入最近的 H2/H3 节。
    # 因此正文区间的右边界必须是「下一个 level<=3 的标题」，而不是「下一个任意标题」——
    # 后者会让 H4 小节被跳过、其内容无人认领（实测漏掉 18 行正文，见 节选语料）。
    section_heads: list[dict] = [h for h in heads if h["level"] <= _SECTION_MAX_LEVEL]

    sections: list[Section] = []
    stack: list[dict] = []

    for pos, h in enumerate(section_heads):
        while stack and stack[-1]["level"] >= h["level"]:
            stack.pop()
        stack.append(h)

        body_end = (
            section_heads[pos + 1]["start"] if pos + 1 < len(section_heads) else len(lines)
        )
        body = "".join(lines[h["end"]:body_end]).strip()
        path = " > ".join(x["title"] for x in stack)
        sections.append(Section(path=path, title=h["title"], level=h["level"], body=body))

    intro = "".join(lines[: heads[0]["start"]]).strip()
    if intro:
        sections.insert(0, Section(path="（前言）", title="（前言）", level=0, body=intro))
    return sections


def _sentences(text: str) -> list[str]:
    """按中英文句末切分，超长句再按长度硬切（避免把一个整段撑爆）。"""
    parts = re.split(r"(?<=[。！？!?；;])\s*", text)
    return [p for p in parts if p]


def _pack_units(units: list[str], *, target: int, max_size: int, overlap: int) -> list[str]:
    """把若干文本单元贪心装进不超过 target 的块，块间保留 overlap 字符。"""
    chunks: list[str] = []
    buf = ""

    def flush() -> None:
        nonlocal buf
        if buf.strip():
            chunks.append(buf.strip())
        buf = buf[-overlap:] if overlap else ""

    for unit in units:
        # 单条单元本身就超上限：先硬切（保留 overlap），剩下的继续。
        # 注意：此时不能再把 buf 拼到 head 前面——head 已占满上限，拼接必超。
        while len(unit) > max_size:
            head = unit[:max_size]
            if buf.strip() and len(buf) + len(head) <= max_size:
                head = buf + head
            chunks.append(head.strip())
            buf = ""
            unit = unit[max_size - overlap:] if overlap else unit[max_size:]

        candidate = f"{buf}\n\n{unit}" if buf else unit
        if len(candidate) <= target:
            buf = candidate
        else:
            flush()
            candidate = f"{buf}\n\n{unit}" if buf else unit
            # flush 后 buf 是 overlap 尾巴，与新单元相加仍可能超上限（实测出现 1011 > 900）。
            # 按需缩短尾巴：宁可少一点重叠，也不能破硬上限。
            if len(candidate) > max_size:
                room = max_size - len(unit) - 2
                tail = buf[-room:] if room > 0 else ""
                candidate = f"{tail}\n\n{unit}" if tail else unit
            buf = candidate

    if buf.strip():
        chunks.append(buf.strip())
    return chunks


def split(text: str, params: dict | None = None, prefix_section: bool = False) -> list[ChunkRecord]:
    """`prefix_section=True` 时把 `section_path` 写进块正文（补充实验用）。

    动机：embedding 只看正文，若正文里没有"这是哪个章节"的信息，检索会丢上下文。
    structchunk 就是这么做的（breadcrumb 进正文）。加前缀要占用额度，所以切分时
    要把 target/max 相应用减掉，否则会突破上限。
    """
    p = {**PARAMS, **(params or {})}
    records: list[ChunkRecord] = []
    idx = 0

    for sec in parse_sections(text):
        body = sec.body
        if not body:
            continue

        prefix = f"{sec.path}\n\n" if prefix_section else ""
        eff_max = p["max"] - len(prefix)
        eff_target = min(p["target"], eff_max)

        if len(body) + len(prefix) <= p["max"]:
            records.append(ChunkRecord(index=idx, text=prefix + body, section_path=sec.path))
            idx += 1
            continue

        units: list[str] = []
        for para in re.split(r"\n\s*\n", body):
            para = para.strip()
            if not para:
                continue
            units.extend(_sentences(para) if len(para) > p["max"] else [para])

        for piece in _pack_units(units, target=eff_target, max_size=eff_max, overlap=p["overlap"]):
            records.append(ChunkRecord(index=idx, text=prefix + piece, section_path=sec.path))
            idx += 1

        # 尾块过短：并入前一块（同节内），并保证不超上限
        if len(records) >= 2:
            last, prev = records[-1], records[-2]
            if last.size < p["min_tail"] and prev.section_path == last.section_path:
                if prev.size + last.size + 1 <= p["max"]:
                    prev.text = f"{prev.text}\n{last.text}"
                    records.pop()

    for i, r in enumerate(records):
        r.index = i
    return records
