"""章节分块（03 §4.2.2）：结构优先 + Token 上限 + 同节 overlap + 表格保护。

四个硬规则，改之前先读：

1. **先按节切，再按长度切**：一个块绝不跨节（跨节就意味着 `section_path` 有歧义，
   引用会指错）。所以相邻块的重叠只在**同一节内部**发生。
2. **表格整体不切**：切开表格等于把"条款+标准"读成两半。只有表格本身超过上限时，
   才按行切，并把表头重挂到每个续块（借鉴 structchunk 的做法）。
3. **代码块整体不切**，超限才逐行切；段落超限优先在句末切，不硬切。
4. **前缀占额度**：`section_path` 写进块正文（让 embedding 看得到章节），
   因此 target/max 要先扣掉前缀长度，否则会突破上限。
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field

from app.rag.parser import Block, ParsedDocument, Section
from app.rag.tokenizer import TokenCounter

_SENTENCE_END = re.compile(r"[。！？；!?;]")


@dataclass
class DocumentMeta:
    """文档级元数据，来自上传时的数据库记录（P05 之后由 gRPC 传入）。"""

    doc_id: str
    version: str = "v1"
    source: str = ""
    permission: str = "public"


@dataclass
class Chunk:
    doc_id: str
    title: str
    section_path: str
    version: str
    source: str
    permission: str
    clause: str
    chunk_index: int
    text: str
    token_count: int
    meta: dict = field(default_factory=dict)


class StructureAwareChunker:
    def __init__(
        self,
        counter: TokenCounter,
        *,
        target_tokens: int = 400,
        max_tokens: int = 600,
        overlap_tokens: int = 80,
        min_tail_tokens: int = 60,
        prefix_section: bool = True,
    ) -> None:
        self.counter = counter
        self.target_tokens = target_tokens
        self.max_tokens = max_tokens
        self.overlap_tokens = overlap_tokens
        self.min_tail_tokens = min_tail_tokens
        self.prefix_section = prefix_section

    # ------------------------------------------------------------------ 入口
    def split(self, doc: ParsedDocument, meta: DocumentMeta) -> list[Chunk]:
        chunks: list[Chunk] = []
        for sec in doc.sections:
            chunks.extend(
                self._split_section(sec, meta, doc.title, start_index=len(chunks))
            )
        for i, c in enumerate(chunks):
            c.chunk_index = i
        return chunks

    # ------------------------------------------------------------ 单节切分
    def _split_section(
        self, sec: Section, meta: DocumentMeta, doc_title: str, start_index: int
    ) -> list[Chunk]:
        if not sec.text.strip():
            return []

        prefix = f"{sec.section_path}\n\n" if self.prefix_section else ""
        prefix_tokens = self.counter.count(prefix)
        budget_max = self.max_tokens - prefix_tokens
        budget_target = min(self.target_tokens, budget_max)
        if budget_max <= 0:  # 理论上不会发生（路径很短），保险起见
            budget_max = max(self.max_tokens // 2, 1)
            budget_target = budget_max

        units = self._expand_blocks(sec.blocks, budget_max)
        pieces = self._pack(units, budget_target, budget_max)
        pieces = self._merge_short_tail(pieces, budget_max)

        out: list[Chunk] = []
        for offset, piece in enumerate(pieces):
            text = f"{prefix}{piece}".strip()
            out.append(
                Chunk(
                    doc_id=meta.doc_id,
                    title=sec.title if sec.level else doc_title,
                    section_path=sec.section_path,
                    version=meta.version,
                    source=meta.source,
                    permission=meta.permission,
                    clause=sec.clause,
                    chunk_index=start_index + offset,
                    text=text,
                    token_count=self.counter.count(text),
                )
            )
        return out

    # --------------------------------------------------------- 块 → 切分单元
    def _expand_blocks(self, blocks: list[Block], budget_max: int) -> list[str]:
        """把块摊平成"不超过上限的原子单元"，并保留块的类型语义。"""
        units: list[str] = []
        for block in blocks:
            text = block.text.strip()
            if not text:
                continue
            # 留出重叠空间：段落本身没超上限、但"段落 + 重叠尾巴"放不下时，
            # 如果整段塞进去，就会出现"为了不超限只能丢掉重叠"。这里提前拆细。
            if self.counter.count(text) + self.overlap_tokens <= budget_max:
                units.append(text)
                continue

            if block.kind == "formula":
                # 公式是原子块：整块放进去；只有极端超长时才按行硬切（不按句子切，
                # 否则 \frac{}{} 之类会被切成看不懂的碎片）
                units.extend(self._split_by_lines(text, budget_max))
            elif block.kind == "table":
                units.extend(self._split_table(text, budget_max))
            elif block.kind == "code":
                units.extend(self._split_by_lines(text, budget_max))
            else:
                units.extend(self._split_by_sentence(text, budget_max))
        return units

    def _split_table(self, text: str, budget_max: int) -> list[str]:
        """超长表格按行切，表头（含分隔行）重挂到每个续块。"""
        rows = [ln for ln in text.splitlines() if ln.strip()]
        if len(rows) < 3:
            return [text]
        header, body = rows[:2], rows[2:]

        pieces: list[str] = []
        current = list(header)
        for row in body:
            if len(current) > len(header) and self.counter.count("\n".join(current + [row])) > budget_max:
                pieces.append("\n".join(current))
                current = list(header)
            current.append(row)
        if len(current) > len(header):
            pieces.append("\n".join(current))
        return pieces or [text]

    def _split_by_lines(self, text: str, budget_max: int) -> list[str]:
        pieces: list[str] = []
        buf: list[str] = []
        for line in text.splitlines():
            if buf and self.counter.count("\n".join(buf + [line])) > budget_max:
                pieces.append("\n".join(buf))
                buf = []
            buf.append(line)
        if buf:
            pieces.append("\n".join(buf))
        return pieces

    def _split_by_sentence(self, text: str, budget_max: int) -> list[str]:
        """拆到**单句**为止，而不是把句子重新打包成接近上限的大块。

        原因：单元越大，"重叠尾巴 + 单元"越容易超上限，只能丢掉重叠。
        让单元保持小而完整，`_pack` 才有空间把重叠放进去。
        """
        sentences = re.findall(r"[^。！？；!?;]+[。！？；!?;]?", text)
        units: list[str] = []
        for sent in sentences:
            sent = sent.strip()
            if not sent:
                continue
            if self.counter.count(sent) <= budget_max:
                units.append(sent)
                continue
            # 极端情况：单句仍超限 → 按字符比例硬切
            tokens = max(self.counter.count(sent), 1)
            chars_per_token = max(len(sent) / tokens, 1.0)
            step = max(int(budget_max * chars_per_token), 100)
            units.extend(sent[i:i + step] for i in range(0, len(sent), step))
        return units

    def _pack(self, units: list[str], target: int, max_tokens: int) -> list[str]:
        """贪心打包：单元只出现一次；块间重叠靠"上一块尾部"注入下一块开头。

        之前写成"溢出就 flush 再重新拼"，会在"尾巴 + 新单元仍超 target"时把尾巴单独
        吐成一块，产生重复内容。这里改成"结算上一块 → 用尾巴起头 → 放不下就丢尾巴"。
        """
        pieces: list[str] = []
        buf = ""

        for unit in units:
            if not buf:
                buf = unit
                continue

            cand = f"{buf}\n\n{unit}"
            if self.counter.count(cand) <= target:
                buf = cand
                continue

            pieces.append(buf.strip())
            tail = self._safe_tail(buf)
            cand = f"{tail}\n\n{unit}" if tail else unit
            # 尾巴与单元叠加超上限时逐步缩短尾巴（而不是直接丢掉，
            # 丢掉会让"同节相邻块必须重叠"这条约束在这里断掉）
            shrink = self.overlap_tokens
            while tail and self.counter.count(cand) > max_tokens and shrink > 1:
                shrink //= 2
                tail = self._safe_tail(buf, shrink)
                cand = f"{tail}\n\n{unit}" if tail else unit
            if self.counter.count(cand) > max_tokens:
                cand = unit
            buf = cand

        if buf.strip():
            pieces.append(buf.strip())
        return pieces

    def _safe_tail(self, text: str, tokens: int | None = None) -> str:
        """取重叠尾巴，但不允许它从公式中间开始或结束。

        单纯的"截到固定长度"会切进 `$$...$$` 里，让下一块以 `xt{课程学分}}$$`
        这种碎片开头（实测出现过）。这里按公式边界修正：

        * 尾巴起点落在公式内部（起点之前的 `$$` 为奇数）→ 跳到下一个 `$$` 之后；
        * 尾巴终点落在公式内部 → 截到该公式开头之前；
        * 夹在两个公式之间无法修正时，返回空串（宁可这一处不重叠）。
        """
        n = self.overlap_tokens if tokens is None else tokens
        raw = self.counter.tail(text, n)
        if raw.count("$$") % 2 == 0:
            return raw

        start = len(text) - len(raw)
        if text[:start].count("$$") % 2 == 1:
            # 起点在公式里：找它的结束标记
            idx = raw.find("$$")
            return raw[idx + 2:].lstrip() if idx >= 0 else ""
        # 终点在公式里：截到开标记之前
        idx = raw.rfind("$$")
        return raw[:idx].rstrip() if idx > 0 else ""

    def _merge_short_tail(self, pieces: list[str], max_tokens: int) -> list[str]:
        """尾块过短则并入前块（避免检索出"半句话"的碎片）。"""
        if len(pieces) >= 2 and self.counter.count(pieces[-1]) < self.min_tail_tokens:
            merged = f"{pieces[-2]}\n{pieces[-1]}"
            if self.counter.count(merged) <= max_tokens:
                return pieces[:-2] + [merged]
        return pieces

