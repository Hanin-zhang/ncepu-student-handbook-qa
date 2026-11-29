"""对比测试的语料切分：把《学生手册》按"页"截取前 20 页。

**关于分页规则**：`学生手册.md` 是 OCR 重排后的整理版，**不含任何页码标记**
（无换页符 ``\\f``、无"第 X 页"、无 `<!-- page -->`），因此不存在可直接使用的"现有分页规则"。

本测试采用如下**显式近似**，并在报告中标注：

* 一页 = 2000 字符（A4 中文正文一页约 1000~1500 字，含标题、空行与标点后约 2000 字符）；
* 前 20 页 = 前 40000 字符；
* 截断点**回退到最近的空行**，避免把一条条款从中间切断（否则三个方案都会在同一处失真）。

为什么用字符而不是"行数"：行长度差异大（目录行很短、条款行很长），按行切出来的"页"大小波动过大，
不适合作为统一基准。
"""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[3]
HANDBOOK = REPO_ROOT / "学生手册.md"

PAGE_CHARS = 2000
PAGES = 20


@dataclass(frozen=True)
class Corpus:
    """截取结果与必要的元信息（报告里要写清楚切了什么）。"""

    path: str
    text: str
    total_chars: int
    kept_chars: int
    total_lines: int
    kept_lines: int
    first_heading: str
    last_heading: str
    sliced: bool
    pages: int


def load_corpus(path: Path = HANDBOOK, pages: int = PAGES) -> Corpus:
    """pages<=0 表示不截取（整篇参与对比）。"""
    full = path.read_text(encoding="utf-8")
    total_chars = len(full)
    total_lines = full.count("\n") + 1

    limit = PAGE_CHARS * pages
    sliced = pages > 0 and len(full) > limit
    if not sliced:
        text = full
    else:
        cut = full.rfind("\n\n", 0, limit)
        if cut <= 0:
            cut = limit
        text = full[:cut]

    headings = [ln.strip() for ln in text.splitlines() if ln.startswith("#")]
    return Corpus(
        path=str(path),
        text=text,
        total_chars=total_chars,
        kept_chars=len(text),
        total_lines=total_lines,
        kept_lines=text.count("\n") + 1,
        first_heading=headings[0] if headings else "",
        last_heading=headings[-1] if headings else "",
        sliced=sliced,
        pages=pages,
    )


if __name__ == "__main__":  # 手动看一眼截了多少
    c = load_corpus()
    print(f"原文 {c.total_chars} 字符 / {c.total_lines} 行")
    print(f"截取 {c.kept_chars} 字符 / {c.kept_lines} 行（约 {c.kept_chars / PAGE_CHARS:.1f} 页）")
    print(f"首个标题: {c.first_heading}")
    print(f"末个标题: {c.last_heading}")
