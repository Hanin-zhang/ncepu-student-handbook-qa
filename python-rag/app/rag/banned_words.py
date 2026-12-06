"""违禁词流式匹配（P06 的 B 机制；词表来源在 P07）。

为什么单独抽一个原语：

* P07 的 ``Guard.check_answer`` 是**全量**检查，解决不了“边流边发现”；
* P06 需要在 token 流中提前发现命中，立即停止生成；
* 两边必须用**同一套归一化**（去空白、全角转半角、大小写折叠），否则会出现
  “流式放过、全量拦截”或反过来的不一致。P07 直接复用本模块即可。

匹配口径：

* ``CONTAINS``：流式可判，命中位置能映射回原始文本下标；
* ``EXACT``：只有整段答案结束后才能判，由 :meth:`BannedWordMatcher.check_full`
  在流末尾兜底。
"""

from __future__ import annotations

from collections.abc import Iterable, Sequence
from dataclasses import dataclass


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


def normalize_text(text: str) -> str:
    """去空白 + 全角 ASCII 转半角 + casefold。"""
    parts: list[str] = []
    for ch in text:
        code = ord(ch)
        if 0xFF01 <= code <= 0xFF5E:
            ch = chr(code - 0xFEE0)
        if ch.isspace():
            continue
        parts.append(ch.casefold())
    return "".join(parts)


def _normalized_with_offsets(text: str) -> tuple[str, list[int]]:
    """返回归一化串，以及每个归一化字符对应的原始下标。

    ``casefold`` 可能把 1 个字符扩成多个（如 ß→ss），这些字符共享同一个原始下标；
    空白被丢弃，因此归一化长度可能小于原始长度。命中位置用该映射回退到 raw。
    """
    chars: list[str] = []
    offsets: list[int] = []
    for raw_index, ch in enumerate(text):
        code = ord(ch)
        if 0xFF01 <= code <= 0xFF5E:
            ch = chr(code - 0xFEE0)
        if ch.isspace():
            continue
        folded = ch.casefold()
        for normalized_char in folded:
            chars.append(normalized_char)
            offsets.append(raw_index)
    return "".join(chars), offsets


class BannedWordMatcher:
    """增量匹配器：每次喂入一个 delta，返回首个命中（若有）。

    调用方应保留 ``holdback_chars`` 个原始字符不输出，这样命中词本身不会先露出。
    """

    def __init__(self, words: Sequence[BannedWord], *, scope: str = "ANSWER") -> None:
        self._scope = scope.upper()
        selected = [
            w
            for w in words
            if w.word and (w.scope or "BOTH").upper() in {scope.upper(), "BOTH"}
        ]
        self._contains = [
            normalize_text(w.word)
            for w in selected
            if (w.match_type or "CONTAINS").upper() != "EXACT"
        ]
        self._contains = [w for w in self._contains if w]
        self._exact = [
            (normalize_text(w.word), w)
            for w in selected
            if (w.match_type or "").upper() == "EXACT" and w.word
        ]
        self._raw = ""
        self._norm = ""
        self._offsets: list[int] = []
        self._scan_start = 0

    @property
    def holdback_chars(self) -> int:
        """安全 hold-back：归一化会删空白/扩字符，这里给 2 倍余量。"""
        longest = max((len(w) for w in self._contains), default=0)
        return longest * 2 if longest else 0

    @property
    def has_contains(self) -> bool:
        return bool(self._contains)

    def feed(self, delta: str) -> BannedHit | None:
        if not delta:
            return None
        self._raw += delta
        norm, offsets = _normalized_with_offsets(delta)
        base = len(self._norm)
        self._norm += norm
        self._offsets.extend(offsets)

        # 只需要从“新字符可能补全的最早位置”开始扫，避免每次 O(n) 全扫。
        start = max(0, base - max((len(w) for w in self._contains), default=0) + 1)
        for word in self._contains:
            pos = self._norm.find(word, start)
            if pos != -1:
                raw_index = self._offsets[pos] if pos < len(self._offsets) else 0
                return BannedHit(
                    word=word,
                    raw_index=raw_index,
                    scope=self._scope,
                    match_type="CONTAINS",
                )
        return None

    def check_full(self, text: str) -> BannedHit | None:
        """流末尾兜底：处理 EXACT，以及被引用标记切断的 CONTAINS。"""
        norm = normalize_text(text)
        for word, original in self._exact:
            if norm == word:
                return BannedHit(
                    word=original.word,
                    raw_index=0,
                    scope=original.scope,
                    match_type="EXACT",
                )
        for word in self._contains:
            if word and word in norm:
                pos = norm.find(word)
                return BannedHit(
                    word=word,
                    raw_index=0,
                    scope=self._scope,
                    match_type="CONTAINS",
                )
        return None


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
