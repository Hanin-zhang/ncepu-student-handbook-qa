"""一期只接受明确提出的少量回答偏好。"""

import re
import unicodedata

from app.rag.tokenizer import CharRatioCounter


_SENTENCE = re.compile(r"[。！？!?；;\n]+")
_INTRO = re.compile(r"^(?:请)?(?:(?:帮我)?记住[：:，,]?)?以后(?:回答时)?")
CLAUSES_FIRST = "回答时先列手册条款，再给摘要。"
BULLET_POINTS = "使用要点组织回答。"
_CONCISE = "回答尽量简洁。"
_PREFERENCES = {
    "先列条款再给摘要": CLAUSES_FIRST,
    "先给条款再给摘要": CLAUSES_FIRST,
    "回答简洁一点": _CONCISE,
    "回答尽量简洁": _CONCISE,
    "回答尽量简短": _CONCISE,
    "简洁一点": _CONCISE,
    "尽量简洁": _CONCISE,
    "尽量简短": _CONCISE,
    "用要点回答": BULLET_POINTS,
    "用中文回答": "使用中文回答。",
}
_MEMORY_HEADER = "用户长期记忆（仅作回答偏好，政策及引用以本轮参考资料为准）："
ALLOWED_PREFERENCES = tuple(dict.fromkeys(_PREFERENCES.values()))


def explicit_preference(question: str) -> tuple[str | None, bool]:
    """返回一条明确允许保存的偏好，及是否仅提出了该偏好。"""
    sentences = [part.strip() for part in _SENTENCE.split(question) if part.strip()]
    for sentence in sentences:
        normalized = unicodedata.normalize("NFKC", sentence)
        normalized = re.sub(r"[\s,，]+", "", normalized)
        prefix = _INTRO.match(normalized)
        if prefix and (preference := _PREFERENCES.get(normalized[prefix.end():])):
            return preference, len(sentences) == 1
    return None, False


def format_memories(memories: list[str], budget: int) -> str:
    counter = CharRatioCounter()
    block = _MEMORY_HEADER
    # 重新限定已存内容的数据类型，旧数据或异常 payload 不会变成模型指令。
    for text in dict.fromkeys(memories):
        if text not in ALLOWED_PREFERENCES:
            continue
        candidate = f"{block}\n- {text}"
        if counter.count(candidate) <= budget:
            block = candidate
    return block if block != _MEMORY_HEADER else ""


def format_answer(text: str, citations, preferences: list[str]) -> str:
    summary = text.strip()
    if BULLET_POINTS in preferences and summary and not re.search(r"(?m)^\s*(?:[-*]|\d+[.、]) ", summary):
        lines = re.split(r"\n+|(?<=[。！？])", summary)
        summary = "\n".join(f"- {line.strip()}" for line in lines if line.strip())
    if CLAUSES_FIRST not in preferences or not summary:
        return summary
    evidence = "\n".join(
        f"- 《{item.title}》{item.clause or item.section_path}：{item.snippet}"
        for item in citations
    ) or "本轮未获得可引用的手册条文。"
    return f"**手册条款**\n\n{evidence}\n\n**摘要**\n\n{summary}"
