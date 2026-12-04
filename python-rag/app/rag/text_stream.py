"""答案文本的流式处理：引用标记剥离、分帧、摘要截断。

P06 选择“边流边发”后，``[[Cn]]`` 可能被 token 边界切开。这里用一个小状态：
保留可能是标记前缀的尾部，只输出确定安全的前缀；完整标记被记录并从正文删除。
"""

from __future__ import annotations

import re

_MARKER = re.compile(r"\[\[C(\d{1,4})\]\]")
# 可能是标记前缀的尾部：`[`、`[[`、`[[C`、`[[C12`、`[[C12]`
_PARTIAL_MARKER = re.compile(r"\[\[C\d{0,4}\]?$|\[\[C?$|\[$")
_SENTENCE_END = re.compile(r"[。！？!?；;\n]")
_SOFT_BREAK = re.compile(r"[，、,;；]")


def _partial_marker_start(text: str) -> int:
    """返回尾部“可能是标记前缀”的起点；没有则返回 ``len(text)``。"""
    match = _PARTIAL_MARKER.search(text)
    return match.start() if match else len(text)


class StreamingTextFilter:
    """剥离 ``[[Cn]]`` 并保留 hold-back，避免把半个标记发给前端。

    :param holdback: 额外扣住的原始字符数（用于违禁词匹配，防止词本身先露出）。
    """

    def __init__(self, *, holdback: int = 0) -> None:
        if holdback < 0:
            raise ValueError("holdback 不能为负")
        self._holdback = holdback
        self._buf = ""
        self.citation_indices: list[int] = []

    def feed(self, text: str) -> list[str]:
        if text:
            self._buf += text
        pieces: list[str] = []

        while True:
            match = _MARKER.search(self._buf)
            if not match:
                break
            if match.start() > 0:
                pieces.append(self._buf[: match.start()])
            self.citation_indices.append(int(match.group(1)))
            self._buf = self._buf[match.end():]

        # 同时扣住：① 可能是标记前缀的尾部；② 违禁词匹配需要的 hold-back。
        safe_len = max(0, len(self._buf) - self._holdback)
        emit_len = min(safe_len, _partial_marker_start(self._buf))
        if emit_len > 0:
            pieces.append(self._buf[:emit_len])
            self._buf = self._buf[emit_len:]

        return [piece for piece in pieces if piece]

    def flush(self) -> list[str]:
        """流结束：剩余的完整标记再剥一次；未闭合的半个标记必须丢弃。

        否则模型在末尾输出一个不完整的 ``[[C`` 时，正文会残留 ``[[C``，
        违反 P06 验收②（答案正文不含该字样）。
        """
        pieces: list[str] = []
        while True:
            match = _MARKER.search(self._buf)
            if not match:
                break
            if match.start() > 0:
                pieces.append(self._buf[: match.start()])
            self.citation_indices.append(int(match.group(1)))
            self._buf = self._buf[match.end():]

        partial = _PARTIAL_MARKER.search(self._buf)
        if partial:
            if partial.start() > 0:
                pieces.append(self._buf[: partial.start()])
            self._buf = ""
        elif self._buf:
            pieces.append(self._buf)
            self._buf = ""
        return [piece for piece in pieces if piece]


class SentenceFramer:
    """把清洗后的文本切成适合 SSE 的 CONTENT 增片。

    * 优先在句末切；
    * 单句过长时在逗号/分号处切；
    * 仍过长才硬切，保证不会把一整段塞进一个帧。
    """

    def __init__(self, *, max_chars: int = 80) -> None:
        if max_chars <= 0:
            raise ValueError("max_chars 必须大于 0")
        self._max = max_chars
        self._buf = ""

    def feed(self, text: str) -> list[str]:
        self._buf += text
        frames: list[str] = []

        while self._buf:
            window = self._buf[: self._max]
            end = self._first_break(_SENTENCE_END, window)
            if end is None and len(self._buf) >= self._max:
                end = self._last_break(_SOFT_BREAK, window)
            if end is None and len(self._buf) >= self._max:
                end = self._max
            if end is None:
                # 还没到句末/长度上限：继续等下一个 token，避免碎成单字帧。
                break

            frames.append(self._buf[:end])
            self._buf = self._buf[end:]

        return [frame for frame in frames if frame]

    def flush(self) -> list[str]:
        if not self._buf:
            return []
        frame, self._buf = self._buf, ""
        return [frame]

    @staticmethod
    def _first_break(pattern: re.Pattern[str], window: str) -> int | None:
        match = pattern.search(window)
        return match.end() if match else None

    @staticmethod
    def _last_break(pattern: re.Pattern[str], window: str) -> int | None:
        last: int | None = None
        for match in pattern.finditer(window):
            last = match.end()
        return last


def make_snippet(text: str, max_chars: int = 200) -> str:
    """生成引用摘要：优先在句末截断，避免硬切半句话。"""
    if max_chars <= 0:
        return ""
    normalized = re.sub(r"\s+", " ", text).strip()
    if len(normalized) <= max_chars:
        return normalized

    window = normalized[:max_chars]
    floor = max(1, int(max_chars * 0.6))
    end: int | None = None
    for match in _SENTENCE_END.finditer(window):
        if match.end() >= floor:
            end = match.end()
    if end is None:
        for match in _SOFT_BREAK.finditer(window):
            if match.end() >= floor:
                end = match.end()
    if end is None:
        end = max_chars
    return normalized[:end].rstrip() + "…"
