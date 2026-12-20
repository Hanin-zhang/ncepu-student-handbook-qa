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
_CLAUSE_RE = re.compile(r"第[一二三四五六七八九十百零〇\d]+条")
# 只有"行首的定义"才算本块条款；正文中间的"按照第十条的规定"是引用，不是归属
_CLAUSE_DEF = re.compile(r"(?m)^[ \t]*\*{0,2}[ \t]*(第[一二三四五六七八九十百零〇\d]+条)")


@dataclass
class DocumentMeta:
    """文档级元数据，来自上传时的数据库记录（P05 之后由 gRPC 传入）。

    ``title`` 是**文档标题**（用于引用展示「文件名」那一段），不是章节标题。
    P03 初版把 ``Chunk.title`` 填成了节标题，直到 P05 接到上传链路才暴露：
    ``Citation.title`` 需要的是文档名，节名已经在 ``section_path`` 里了。
    """

    doc_id: str
    title: str = ""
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
        """按 H4 小节分组切分。

        为什么分组：H4 不单独成节（R3），但一个 H1~H3 节下可能有"第一节/第二节"多个小节。
        若整个节共用一条 `section_path`，就会出现"同一路径对应 20 个块、无法定位到具体条目"。
        分组后每块带上所在小节，路径才有区分度。
        """
        self._carry_clause = sec.clause if sec.locator else ""  # 二进制文档已在解析阶段按条款划界
        out: list[Chunk] = []
        for subsection, blocks in self._group_by_subsection(sec.blocks):
            path = f"{sec.section_path} > {subsection}" if subsection else sec.section_path
            out.extend(
                self._split_group(
                    sec, blocks, path, subsection, meta, doc_title, start_index + len(out)
                )
            )
        return out

    @staticmethod
    def _group_by_subsection(blocks: list[Block]) -> list[tuple[str, list[Block]]]:
        """按 `subsection` 把块分组，保持原顺序（同一小节连续出现）。

        小节的 H4 标题已经写进 `section_path`，正文里再留一份 `#### 第一节 …` 就是重复计权，
        所以放进该组的第一块若是这个标题本身，直接丢掉（评审指出：41 个块受影响）。
        """
        groups: list[tuple[str, list[Block]]] = []
        for block in blocks:
            if not groups or groups[-1][0] != block.subsection:
                groups.append((block.subsection, []))
            groups[-1][1].append(block)

        trimmed: list[tuple[str, list[Block]]] = []
        for subsection, group in groups:
            if subsection and group:
                head = group[0]
                text = head.text.strip().lstrip("#").strip()
                if head.kind == "heading" and text == subsection.strip():
                    group = group[1:]
            trimmed.append((subsection, group))
        return [(s, g) for s, g in trimmed if g]

    def _split_group(
        self,
        sec: Section,
        blocks: list[Block],
        path: str,
        subsection: str,
        meta: DocumentMeta,
        doc_title: str,
        start_index: int,
    ) -> list[Chunk]:
        # 手册里存在「标题即条款」的情形（如 `#### 第十六条 学代会代表团会议`）。
        # 标题去重后正文里不再有这行，条款号必须从 subsection 取，否则会退化成上一节的条款号。
        if subsection:
            head = _CLAUSE_RE.match(subsection.strip().lstrip("#").strip())
            if head:
                self._carry_clause = head.group(0)

        prefix = f"{path}\n\n" if self.prefix_section else ""
        budget_max = self.max_tokens - self.counter.count(prefix)
        budget_target = min(self.target_tokens, budget_max)
        if budget_max <= 0:  # 路径过长时保底，避免除零式的死循环
            budget_max = max(self.max_tokens // 2, 1)
            budget_target = budget_max

        units = self._expand_blocks(blocks, budget_max)
        pieces = self._merge_short_tail(self._pack(units, budget_target, budget_max), budget_max)

        out: list[Chunk] = []
        for offset, piece in enumerate(pieces):
            text = f"{prefix}{piece}".strip()
            out.append(
                Chunk(
                    doc_id=meta.doc_id,
                    title=meta.title or doc_title,
                    section_path=path,
                    version=meta.version,
                    source=meta.source,
                    permission=meta.permission,
                    clause=sec.clause if sec.locator else self._clause_of(piece),
                    chunk_index=start_index + offset,
                    text=text,
                    token_count=self.counter.count(text),
                )
            )
        return out

    def _clause_of(self, piece: str) -> str:
        """块级条款号：只认**行首定义且有正文**的条款。

        两个坑都是评审/核对时发现的：

        1. 正文里的 `可以按照第十条的规定…` 是**引用**，不是归属 → 只匹配行首；
        2. `**第七条 附则**` 这类**标题式条款**只有标题没有正文，它其实是下文的小标题，
           不能当作本块条款（否则整块被标成"第七条 附则"，而内容属于第八条）。

        块内没有可用的定义就沿用上一块，保证被切开的续块归属不变。
        """
        for match in _CLAUSE_DEF.finditer(piece):
            title = match.group(1)
            line_end = piece.find("\n", match.start())
            line = piece[match.start(): line_end if line_end != -1 else len(piece)]
            rest = line.split(title, 1)[-1].strip().strip("*").strip()
            is_heading_only = len(rest) <= 12 and not rest.endswith(("。", "！", "？", "；", "：", ":", "，"))
            if is_heading_only:
                continue  # 标题式条款，跳过
            self._carry_clause = title
            return title
        # 没有沿用值就留空：宁可空着，也不要回退成"节首条款号"——
        # 那会把"本章导语"这类块的条款号提前标成第三章，属于编造归属。
        return self._carry_clause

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
        """取重叠尾巴，但必须落在"可读的边界"上。

        两类碎片要避免，都是实测踩出来的：

        1. **公式内部**：下一块会以 `xt{课程学分}}$$` 开头；
        2. **表格内部**：下一块会以几行没有表头的 `| ... |` 开头，读者不知道列是什么。

        处理方式：公式按 `$$` 边界对齐；表格则只接受"自带表头（列名行 + 分隔行）"的整段，
        否则把开头的表格行整段丢掉。
        """
        n = self.overlap_tokens if tokens is None else tokens
        raw = self.counter.tail(text, n)
        if not raw:
            return ""

        # ---- 1. 公式对齐 ----
        if raw.count("$$") % 2 == 1:
            start = len(text) - len(raw)
            if text[:start].count("$$") % 2 == 1:
                idx = raw.find("$$")
                raw = raw[idx + 2:].lstrip() if idx >= 0 else ""
            else:
                idx = raw.rfind("$$")
                raw = raw[:idx].rstrip() if idx > 0 else ""
            if not raw:
                return ""

        # ---- 2. 表格对齐 ----
        # 两种情况都要处理，且必须**连在一起判断**：
        #   a) 从行中间开始（"优秀 |" / "话与您联系 |"）：丢掉这半行；
        #   b) 丢掉半行后剩下的是无表头的表格行（没有"列名行 + 分隔行"）：整段丢掉。
        # 早期只做了 a 或只做了 b，导致 ci=83 这种块仍以 "| 2 | 良好 |" 开头。
        lines = raw.splitlines()
        if lines and "|" in lines[0] and not lines[0].lstrip().startswith("|"):
            lines = lines[1:]

        if lines and lines[0].lstrip().startswith("|"):
            has_header = (
                len(lines) >= 2
                and set(lines[1].replace("|", "").replace(" ", "").replace(":", "")) <= {"-"}
            )
            if not has_header:
                i = 0
                while i < len(lines) and lines[i].lstrip().startswith("|"):
                    i += 1
                lines = lines[i:]

        return "\n".join(lines).lstrip()

    def _merge_short_tail(self, pieces: list[str], max_tokens: int) -> list[str]:
        """尾块过短则并入前块（避免检索出"半句话"的碎片）。"""
        if len(pieces) >= 2 and self.counter.count(pieces[-1]) < self.min_tail_tokens:
            merged = f"{pieces[-2]}\n{pieces[-1]}"
            if self.counter.count(merged) <= max_tokens:
                return pieces[:-2] + [merged]
        return pieces

