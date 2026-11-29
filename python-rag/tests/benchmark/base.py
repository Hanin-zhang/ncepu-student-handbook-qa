"""三个方案共用的数据结构与参数。

**统一度量**：本对比统一用「字符数」衡量块大小。
原因：structchunk 只支持字符（`max_chars`），若我们和 LangChain 用 token、它用字符，
三者就不可比了。字符→token 的换算留到 Q-01（LLM 供应商）确定后用真实 tokenizer 校准。
"""

from __future__ import annotations

from dataclasses import dataclass, field

# 三个方案共用的参数（字符）：target 600 / max 900 / overlap 120 / 尾块下限 90
# 与 03 号 §4.2.2 的建议值（400/600/80/60 tokens）同比例，按约 1.5 字符/token 折算。
PARAMS = {
    "target": 600,
    "max": 900,
    "overlap": 120,
    "min_tail": 90,
}


@dataclass
class ChunkRecord:
    """各方案统一输出，便于横向比对。"""

    index: int
    text: str
    section_path: str
    meta: dict = field(default_factory=dict)

    @property
    def size(self) -> int:
        return len(self.text)


class EmptyDocumentError(RuntimeError):
    """空文档或零标题文档（03 §4.2.1 R6）。"""
