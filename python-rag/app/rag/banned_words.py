"""违禁词流式匹配（P06 的 B 机制；词表来源在 P07）。

问题全量检查与答案增量检查共享归一化和前缀树，跨片段保留尚未匹配完的词。

匹配口径：

* ``CONTAINS``：流式可判，命中位置能映射回原始文本下标；
* ``EXACT``：只有整段答案结束后才能判，由 :meth:`BannedWordMatcher.check_full`
  在流末尾兜底。
"""

from __future__ import annotations

from collections.abc import Iterable, Sequence
from dataclasses import dataclass, field
from functools import lru_cache


@dataclass(frozen=True)
class BannedWord:
    word: str
    scope: str = "BOTH"          # QUESTION / ANSWER / BOTH
    match_type: str = "CONTAINS" # EXACT / CONTAINS


@dataclass(frozen=True)
class BannedHit:
    word: str
    raw_index: int
    scope: str
    match_type: str


def _normalize_char(ch: str) -> str:
    code = ord(ch)
    if 0xFF01 <= code <= 0xFF5E:
        ch = chr(code - 0xFEE0)
    return "" if ch.isspace() else ch.casefold()


def normalize_text(text: str) -> str:
    """去空白 + 全角 ASCII 转半角 + casefold。"""
    return "".join(_normalize_char(ch) for ch in text)


@dataclass(slots=True)
class _Node:
    children: dict[str, _Node] = field(default_factory=dict)
    word: str | None = None


@lru_cache(maxsize=4)
def _compile(
    words: tuple[BannedWord, ...], scope: str
) -> tuple[_Node, tuple[tuple[str, BannedWord], ...]]:
    """按词表内容和作用域复用只读前缀树，匹配进度始终属于单次请求。"""
    root = _Node()
    exact = []
    for entry in words:
        if (entry.scope or "BOTH").upper() not in {scope, "BOTH"}:
            continue
        word = normalize_text(entry.word)
        if not word:
            continue
        if (entry.match_type or "").upper() == "EXACT":
            exact.append((word, entry))
            continue
        node = root
        for ch in word:
            if ch not in node.children:
                node.children[ch] = _Node()
            node = node.children[ch]
        node.word = word
    return root, tuple(exact)


class BannedWordMatcher:
    """匹配清洗后的正文，safe_end 之前的字符才可以发给用户。"""

    def __init__(self, words: Sequence[BannedWord], *, scope: str = "ANSWER") -> None:
        self._scope = scope.upper()
        self._root, self._exact = _compile(tuple(words), self._scope)
        self._active: list[tuple[_Node, int]] = []
        self._length = 0

    @property
    def safe_end(self) -> int:
        # EXACT 必须等整段结束。CONTAINS 仅扣留最早仍可命中的前缀及其后的空白。
        if self._exact:
            return 0
        return self._active[0][1] if self._active else self._length

    def _scan(self, text: str, active: list[tuple[_Node, int]], base: int) -> BannedHit | None:
        if not self._root.children:
            return None
        for index, raw in enumerate(text, start=base):
            for ch in _normalize_char(raw):
                if not active and ch not in self._root.children:
                    continue
                # 同时保留重叠的起点，大小写折叠扩出的字符共用原始下标。
                active.append((self._root, index))
                advanced = []
                for node, start in active:
                    child = node.children.get(ch)
                    if child is None:
                        continue
                    if child.word:
                        return BannedHit(child.word, start, self._scope, "CONTAINS")
                    advanced.append((child, start))
                active[:] = advanced
        return None

    def feed(self, delta: str) -> BannedHit | None:
        hit = self._scan(delta, self._active, self._length)
        self._length += len(delta)
        return hit

    def check_full(self, text: str) -> BannedHit | None:
        """独立全量检查，不影响当前的流式进度。"""
        if self._exact:
            norm = normalize_text(text)
            for word, original in self._exact:
                if norm == word:
                    return BannedHit(original.word, 0, original.scope, "EXACT")
        return self._scan(text, [], 0)


def from_proto_words(words: Iterable[object]) -> list[BannedWord]:
    """把 ``pb2.BannedWord`` 转成本地结构；容忍空值，便于单测直接传 dict。"""
    result: list[BannedWord] = []
    for item in words:
        word = str(getattr(item, "word", "") or "").strip()
        if not word:
            continue
        result.append(
            BannedWord(
                word=word,
                scope=str(getattr(item, "scope", "") or "BOTH"),
                match_type=str(getattr(item, "match_type", "") or "CONTAINS"),
            )
        )
    return result
