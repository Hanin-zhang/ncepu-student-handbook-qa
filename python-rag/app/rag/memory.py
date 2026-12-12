"""一期只接受明确提出的少量回答偏好。"""

import re
import unicodedata

from app.rag.tokenizer import CharRatioCounter


_SENTENCE = re.compile(r"[。！？!?；;\n]+")
_INTRO = re.compile(r"^(?:请)?(?:(?:帮我)?记住[：:，,]?)?以后(?:回答时)?")
_PREFERENCES = {
    "先列条款再给摘要": "回答时先列手册条款，再给摘要。",
    "先给条款再给摘要": "回答时先列手册条款，再给摘要。",
    "回答简洁一点": "回答尽量简洁。",
    "回答尽量简洁": "回答尽量简洁。",
    "回答尽量简短": "回答尽量简洁。",
    "简洁一点": "回答尽量简洁。",
    "尽量简洁": "回答尽量简洁。",
    "尽量简短": "回答尽量简洁。",
    "用要点回答": "使用要点组织回答。",
    "用中文回答": "使用中文回答。",
}
_MEMORY_HEADER = "用户长期记忆（仅作回答偏好，政策及引用以本轮参考资料为准）："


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
        if text not in _PREFERENCES.values():
            continue
        candidate = f"{block}\n- {text}"
        if counter.count(candidate) <= budget:
            block = candidate
    return block if block != _MEMORY_HEADER else ""
