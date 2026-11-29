"""Token 计数封装（03 §4.2.2 的 `tokenizer` 参数）。

**为什么必须是可替换的接口**：分块上限 `CHUNK_MAX_TOKENS` 的真实含义取决于 LLM 的
tokenizer，而供应商（Q-01）还没定。若现在就把 tiktoken 写死，将来换模型要重切全库。

一期默认用「字符近似」：中文 1 字 ≈ 1/1.5 token（经验值，非精确）。等 Q-01 定了，
换成 `TiktokenCounter` 即可，分块逻辑一行不用改。
"""

from __future__ import annotations

import math
import re
from typing import Protocol


class TokenCounter(Protocol):
    """分块只需要两个能力：数长度、取尾部。"""

    name: str

    def count(self, text: str) -> int: ...

    def tail(self, text: str, tokens: int) -> str: ...


_SENTENCE_END = re.compile(r"[。！？；!?;]")


class CharRatioCounter:
    """字符近似计数：`count = ceil(len / chars_per_token)`。

    默认 `chars_per_token=1.5`（中文正文的经验值）。这个数字只影响「块能装多少字」，
    不影响正确性——同一 counter 既用于切分也用于 `token_count`，口径自洽。
    """

    def __init__(self, chars_per_token: float = 1.5) -> None:
        if chars_per_token <= 0:
            raise ValueError("chars_per_token 必须为正数")
        self.chars_per_token = chars_per_token
        self.name = f"char-ratio({chars_per_token})"

    def count(self, text: str) -> int:
        return math.ceil(len(text) / self.chars_per_token)

    def tail(self, text: str, tokens: int) -> str:
        """取末尾约 `tokens` 个 token 对应的字符，尽量对齐到句子边界。

        对齐句子是为了让重叠部分读起来不是半句话——引用展示时这点很影响可读性。
        """
        if tokens <= 0:
            return ""
        chars = int(tokens * self.chars_per_token)
        if chars >= len(text):
            return text
        tail = text[-chars:]
        # 在重叠段里找一个句末，从它后面开始（最多再多牺牲 20% 长度）
        window = tail[: max(int(chars * 0.2), 1)]
        match = _SENTENCE_END.search(window)
        if match:
            return tail[match.end():].lstrip()
        return tail


class TiktokenCounter:
    """真实 tokenizer（可选依赖）。`pip install tiktoken` 后可用。

    一期不默认启用：模型未定，装错编码器比"字符近似"更危险。
    """

    def __init__(self, encoding_name: str = "cl100k_base") -> None:
        try:
            import tiktoken
        except ImportError as exc:  # pragma: no cover - 可选依赖
            raise RuntimeError("未安装 tiktoken，无法使用真实 tokenizer") from exc
        self._enc = tiktoken.get_encoding(encoding_name)
        self.name = f"tiktoken:{encoding_name}"

    def count(self, text: str) -> int:
        return len(self._enc.encode(text))

    def tail(self, text: str, tokens: int) -> str:
        if tokens <= 0:
            return ""
        ids = self._enc.encode(text)
        if tokens >= len(ids):
            return text
        return self._enc.decode(ids[-tokens:])


def build_counter(prefer_tiktoken: bool = False) -> TokenCounter:
    """按可用性挑一个 counter；默认字符近似。"""
    if prefer_tiktoken:
        try:
            return TiktokenCounter()
        except RuntimeError:
            pass
    return CharRatioCounter()
