"""Markdown 解析：把文档变成「章节树 + 块列表」（03 §4.2.1）。

规则 R1~R6（文档已定，这里逐条落地）：

* R1 层级栈：遇 `heading_open(n)` 弹掉所有 `level >= n` 再压入；
* R2 `section_path` 用 `" > "` 连接，含 H1；
* R3 **H4 及更深不单独成节**，其标题与正文并入最近的 H2/H3 节（保留 `####` 标记）；
* R4 第一个标题之前的正文归 `（前言）`；
* R5 条款抽取：`第X条`，取**首个**匹配，抽不到留空（禁止编造）；
* R6 标题跳级不报错；空文档/零标题抛 `EmptyDocumentError`。

**为什么用 markdown-it-py 的 token 流而不是正则**：`token.map` 直接给出每个块的
行号区间，代码块里的 `#`、表格里的 `|` 都不会被误判成标题或分隔符。
"""

from __future__ import annotations

import re
from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from pathlib import Path

from markdown_it import MarkdownIt

_MD = MarkdownIt("commonmark").enable("table")

SECTION_MAX_LEVEL = 3  # H1~H3 成节，H4+ 并入父节（R3）

_CLAUSE_RE = re.compile(r"第[一二三四五六七八九十百零〇\d]+条")

_KIND_BY_TOKEN = {
    "paragraph_open": "paragraph",
    "fence": "code",
    "code_block": "code",
    "table_open": "table",
    "bullet_list_open": "list",
    "ordered_list_open": "list",
    "blockquote_open": "quote",
}


class UnsupportedFormatError(ValueError):
    """该扩展名没有可用解析器。"""


class EmptyDocumentError(ValueError):
    """空文档，或一个标题都没有——无法生成 section_path。"""


@dataclass(frozen=True)
class Block:
    """章节内的一块内容。

    `kind` 决定切分策略；`subsection` 记录该块处于哪个 H4 小节之下（没有则空）。
    H4 不单独成节（R3），但"第一节/第二节"这类小节对定位很关键，所以单独记下来，
    切分时拼进 `section_path`。
    """

    kind: str  # heading / paragraph / table / code / formula / list / quote
    text: str
    subsection: str = ""


@dataclass
class Section:
    level: int
    title: str
    section_path: str
    clause: str
    blocks: list[Block] = field(default_factory=list)
    page: int = 0
    locator: str = ''

    @property
    def text(self) -> str:
        return "\n\n".join(b.text for b in self.blocks if b.text.strip())


@dataclass
class ParsedDocument:
    file_name: str
    title: str
    sections: list[Section]
    warnings: list[str] = field(default_factory=list)
    original_html: str = ''
    pages: int = 0


class BaseParser(ABC):
    """所有解析器的统一接口（NFR-14）：二期加 PDF/DOCX 只需实现并注册。"""

    @abstractmethod
    def supports(self, file_name: str) -> bool: ...

    @abstractmethod
    def parse(self, raw: bytes, file_name: str) -> ParsedDocument: ...


class MarkdownParser(BaseParser):
    """`.md` / `.txt` 解析器。"""

    def supports(self, file_name: str) -> bool:
        # 口径与 Java 侧 UPLOAD_ALLOWED_EXT=md,txt 保持一致；不接受 .markdown
        return file_name.lower().endswith((".md", ".txt"))

    def parse(self, raw: bytes, file_name: str) -> ParsedDocument:
        if raw.startswith((b'%PDF-', b'PK\x03\x04')) or b'\x00' in raw:
            raise UnsupportedFormatError('内容与文本格式不符，请使用原始扩展名')
        text = raw.decode("utf-8", errors="replace")
        if not text.strip():
            raise EmptyDocumentError(f"{file_name} 内容为空")

        lines = text.splitlines(keepends=True)
        items = self._scan_blocks(text, lines)

        if not any(it[0] == "heading" and it[2] <= SECTION_MAX_LEVEL for it in items):
            raise EmptyDocumentError(f"{file_name} 没有任何 H1~H3 标题，无法生成 section_path")

        sections: list[Section] = []
        stack: list[tuple[int, str]] = []
        current: Section | None = None
        current_sub = ""  # 当前所处的 H4 小节标题

        def open_section(level: int, title: str) -> Section:
            while stack and stack[-1][0] >= level:
                stack.pop()
            stack.append((level, title))
            return Section(
                level=level,
                title=title,
                section_path=" > ".join(t for _, t in stack),
                clause="",
            )

        for kind, body, level, title in items:
            if kind == "heading" and level <= SECTION_MAX_LEVEL:
                if current is not None:
                    sections.append(current)
                current = open_section(level, title)
                current_sub = ""
                continue

            if current is None:
                # R4：第一个标题之前的正文 → 前言
                current = Section(level=0, title="（前言）", section_path="（前言）", clause="")

            if kind == "heading":  # H4+：保留 #### 标记，作为普通块并入（R3）
                if level == 4:
                    current_sub = title
                current.blocks.append(Block(kind="heading", text=body, subsection=current_sub))
            else:
                current.blocks.append(Block(kind=kind, text=body, subsection=current_sub))

        if current is not None:
            sections.append(current)

        h1 = next((it[3] for it in items if it[0] == "heading" and it[2] == 1), "")
        for sec in sections:
            sec.clause = self._extract_clause(sec)

        return ParsedDocument(file_name=file_name, title=h1 or Path(file_name).stem, sections=sections)

    # ------------------------------------------------------------------ 内部
    def _scan_blocks(self, text: str, lines: list[str]) -> list[tuple]:
        """按 token.map 切出顶层块，返回 (kind, text, level, title)。

        用 `cursor` 跳过容器内部重复出现的块 token（列表项里也会有 paragraph_open）。
        """
        tokens = _MD.parse(text)
        items: list[tuple] = []
        cursor = 0

        for i, tok in enumerate(tokens):
            if not tok.map:
                continue
            start, end = tok.map
            if start < cursor:
                continue

            if tok.type == "heading_open":
                level = int(tok.tag[1])
                title = tokens[i + 1].content.strip() if i + 1 < len(tokens) else ""
                items.append(("heading", "".join(lines[start:end]).strip(), level, title))
                cursor = end
                continue

            kind = _KIND_BY_TOKEN.get(tok.type)
            if kind:
                body = "".join(lines[start:end]).strip()
                # 单独成行的 $$...$$ 是块级公式：commonmark 不认数学语法，会把它当段落。
                # 这里打个标记，让切分器按"原子块"处理（不切开、不做重叠尾巴）。
                if kind == "paragraph" and body.startswith("$$") and body.endswith("$$") and len(body) > 4:
                    kind = "formula"
                items.append((kind, body, 0, ""))
                cursor = end

        return items

    @staticmethod
    def _extract_clause(sec: Section) -> str:
        """条款编号只从正文抽（标题里通常是"第X章"，不是引用粒度所需的"第X条"）。"""
        match = _CLAUSE_RE.search(sec.text)
        return match.group(0) if match else ""


class ParserRegistry:
    """按扩展名分发（NFR-14）。新增格式 = 实现 BaseParser + register。"""

    def __init__(self, parsers: list[BaseParser] | None = None) -> None:
        from app.rag.binary import PdfParser, DocxParser
        self._parsers: list[BaseParser] = parsers or [MarkdownParser(), PdfParser(), DocxParser()]

    def register(self, parser: BaseParser) -> None:
        self._parsers.insert(0, parser)

    def resolve(self, file_name: str) -> BaseParser:
        for parser in self._parsers:
            if parser.supports(file_name):
                return parser
        raise UnsupportedFormatError(
            f"不支持的格式：{file_name}（支持 .md / .txt / .pdf / .docx）"
        )

    def parse(self, raw: bytes, file_name: str) -> ParsedDocument:
        return self.resolve(file_name).parse(raw, file_name)
