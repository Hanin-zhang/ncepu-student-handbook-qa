"""Resolve short handbook follow-ups using topics from the user's own questions."""

import re
from collections.abc import Sequence
from dataclasses import dataclass, replace

from app.rag.retriever import RetrievedChunk


_ALIAS = {
    "转专业": "转专业", "更换专业": "转专业", "转学": "转学",
    "奖学金": "奖学金", "助学金": "助学金", "助学贷款": "助学贷款",
    "休学": "休学", "复学": "复学", "退学": "退学", "学籍": "学籍",
    "宿舍": "住宿", "住宿": "住宿", "搬宿舍": "住宿",
    "补考": "补考", "重修": "重修", "考试": "考试", "补办学生证": "学生证",
    "学生证": "学生证", "选课": "选课", "学分": "学分", "学位": "学位",
    "毕业": "毕业", "保研": "推免", "推免": "推免", "申诉": "申诉",
    "请假": "请假", "勤工助学": "勤工助学",
}
_TOPIC = re.compile("|".join(sorted(_ALIAS, key=len, reverse=True)))
_REFERENCE = re.compile(r"^(?:那么|那|这个|这项|这件事|该事项|它|上述)[，,、\s]*")
_OMITTED = re.compile(
    r"^(?:请问[，,\s]*)?(?:我(?:要|想)?\s*)?(?:什么时候|啥时候|何时|多久|怎么(?:申请|办理|提交)|"
    r"如何(?:申请|办理|提交)|需要(?:什么|哪些)|有哪些(?:条件|材料)|截止到|有几周)"
)
_ARTICLE = re.compile(r"(?m)^[ \t]*\*{0,2}(第[一二三四五六七八九十百零〇\d]+条)\*{0,2}[ \t]*")
_TIME_QUESTION = re.compile(r"什么时候|啥时候|何时|时间|多久|几周|截止|几天")
_TIME_VALUE = re.compile(r"(?:[一二三四五六七八九十两\d]+(?:月|学期|学年|年级|周|天)|开学[前后]|学期[初末])")
_ACTION = re.compile(r"申请|办理|手续|提交|截止")
_OTHER_INTENT = re.compile(r"(?:和|以及|及|并).{0,5}(?:条件|注意事项|材料|流程|资格)")


@dataclass(frozen=True)
class QueryContext:
    question: str
    topic: str | None = None
    clarify: bool = False


def _topics(text: str) -> set[str]:
    return {_ALIAS[match.group()] for match in _TOPIC.finditer(text)}


def resolve_question(question: str, history: Sequence) -> QueryContext:
    topics = _topics(question)
    if topics:
        return QueryContext(question, next(iter(topics)) if len(topics) == 1 else None)
    reference = _REFERENCE.match(question)
    if not reference and not _OMITTED.match(question):
        return QueryContext(question)
    tail = question[reference.end():] if reference else question
    if not _OMITTED.match(tail):
        return QueryContext(question, clarify=True)
    for turn in reversed(history):
        if turn.role != "user":
            continue
        topics = _topics(turn.content)
        if len(topics) > 1:
            break
        if topics:
            topic = next(iter(topics))
            subject = next(match.group() for match in _TOPIC.finditer(turn.content) if _ALIAS[match.group()] == topic)
            if "研究生" in turn.content and "本科" not in turn.content:
                subject = "研究生" + subject
            elif "本科" in turn.content and "研究生" not in turn.content:
                subject = "本科生" + subject
            return QueryContext(subject + tail, topic)
        if not (_REFERENCE.match(turn.content) or _OMITTED.match(turn.content)):
            break
    return QueryContext(question, clarify=True)


def timing_evidence(query: QueryContext, chunks: Sequence[RetrievedChunk]) -> list[RetrievedChunk]:
    """Return exact numbered sentences that state a date for the requested topic."""
    question = query.question
    if (not query.topic or not _TIME_QUESTION.search(question) or not _ACTION.search(question)
            or _OTHER_INTENT.search(question) or re.search(r"\d{4}年|具体日期|截止日期|《|第.+条", question)):
        return []
    found = []
    seen = set()
    for chunk in chunks:
        articles = list(_ARTICLE.finditer(chunk.text))
        for index, article in enumerate(articles):
            end = articles[index + 1].start() if index + 1 < len(articles) else len(chunk.text)
            for sentence in re.findall(r"[^。！？\n]+[。！？]?", chunk.text[article.end():end]):
                sentence = re.sub(r"^\s*\d+[.、]\s*", "", sentence).strip()
                if query.topic not in _topics(sentence) or not _TIME_VALUE.search(sentence):
                    continue
                if not _ACTION.search(sentence) and not re.search("进行.{0,20}组织", sentence):
                    # 重排首条有时间依据但缺少动作词，交给生成阶段综合判断，避免直接跳过它。
                    if chunk.rerank_score is not None and chunk.final_rank == 1:
                        return []
                    continue
                path = chunk.title + chunk.section_path
                if ("研究生" in question and "本科" in path and "研究生" not in path):
                    continue
                key = (chunk.doc_id, chunk.section_path, article.group(1))
                if key not in seen:
                    seen.add(key)
                    found.append(replace(chunk, clause=article.group(1), text=sentence))
                break
    action = "申请" if "申请" in question and "办理" not in question else "办理"
    # 重排后不再用动作词覆盖模型给出的排名；未重排保留原时间问答策略。
    if not any(chunk.rerank_score is not None for chunk in found):
        found.sort(key=lambda chunk: ("统一组织" not in chunk.text, action not in chunk.text, -chunk.score))
    return found[:2]
