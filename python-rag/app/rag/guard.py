"""问题层边界守卫（P07，03 §4.2.6 / §4.3 步骤 1–2）。

只做两件事，**必须在检索之前**执行：

1. 问题层违禁词：``scope`` 为 ``QUESTION`` / ``BOTH`` 的词条，按归一化后的
   ``CONTAINS`` 子串匹配；命中 → ``QUESTION_BANNED``；
2. 超范围关键词：``skill.config.out_of_domain_keywords`` 命中 → ``OUT_OF_DOMAIN``。

灰区（关键词未命中但检索为空）**不在这里拒答**：由 pipeline 按 Q-10 降级为
空 ``CITATION`` + ``FINISHED``，不产生 ``REFUSAL``。

一期只支持 ``CONTAINS``：即使上游传来 ``EXACT``，也按 ``CONTAINS`` 处理，
避免历史数据让匹配语义悄悄变回“整句等值”。匹配与归一化复用
:mod:`app.rag.banned_words`，保证与答案层流式匹配是同一套口径。
"""

from __future__ import annotations

import logging
from collections.abc import Sequence
from dataclasses import dataclass
from enum import Enum
from typing import Any

from app.rag.banned_words import BannedWord, BannedWordMatcher, normalize_text
from app.rag.skill_loader import Skill

logger = logging.getLogger("rag_service.guard")


class GuardConfigError(RuntimeError):
    """Skill 配置里的边界关键词格式非法。启动阶段必须失败，避免静默关闭拦截。"""


class GuardReason(str, Enum):
    QUESTION_BANNED = "QUESTION_BANNED"
    OUT_OF_DOMAIN = "OUT_OF_DOMAIN"


@dataclass(frozen=True)
class GuardResult:
    blocked: bool
    reason: GuardReason | None = None
    hit: str | None = None


class Guard:
    """问题层守卫。构造一次、随服务复用；内部只做字符串比较，无外部调用。"""

    def __init__(self, skill: Skill) -> None:
        # 文案统一从 Skill 取，Guard 里不写死（FR-30）。
        self.refusal_message = skill.refusal_message
        raw_keywords = (skill.config or {}).get("out_of_domain_keywords")
        self._out_of_domain = _normalize_keywords(
            raw_keywords, key="out_of_domain_keywords"
        )
        if not self._out_of_domain:
            # 缺失不等于配置错误：只关闭领域判定，黑名单仍然生效。
            logger.warning(
                "out_of_domain_keywords 为空，领域边界判定关闭（违禁词仍生效）"
            )

    def check_question(
        self, question: str, banned: Sequence[BannedWord]
    ) -> GuardResult:
        """先违禁词、后超范围关键词；命中即返回，调用方不再检索/调 LLM。"""

        # 一期只走 CONTAINS：把 EXACT 等未知值统一收敛掉，避免 BannedWordMatcher
        # 的 EXACT 分支被触发（它只做“整句等值”，与一期口径不符）。
        contains_only = [
            BannedWord(word=w.word, scope=w.scope, match_type="CONTAINS")
            for w in banned
            if w.word
        ]
        matcher = BannedWordMatcher(contains_only, scope="QUESTION")
        hit = matcher.check_full(question)
        if hit is not None:
            return GuardResult(blocked=True, reason=GuardReason.QUESTION_BANNED, hit=hit.word)

        normalized_question = normalize_text(question)
        for keyword in self._out_of_domain:
            if keyword in normalized_question:
                return GuardResult(
                    blocked=True, reason=GuardReason.OUT_OF_DOMAIN, hit=keyword
                )

        return GuardResult(blocked=False)


def _normalize_keywords(raw: Any, *, key: str) -> list[str]:
    """把配置里的关键词列表归一化并去重；格式错误直接失败。

    * 缺失/``None`` → 空列表（调用方 WARN，不阻断启动）；
    * 不是 list（例如 YAML 写成字符串）→ 配置错误；
    * 条目不是非空字符串 → 配置错误（空条目通常意味着 YAML 写错了）。
    """

    if raw is None:
        return []
    if not isinstance(raw, list):
        raise GuardConfigError(f"{key} 必须是字符串列表")

    normalized: list[str] = []
    for item in raw:
        if not isinstance(item, str):
            raise GuardConfigError(f"{key} 的条目必须是字符串: {item!r}")
        keyword = normalize_text(item)
        if not keyword:
            raise GuardConfigError(f"{key} 存在空关键词")
        normalized.append(keyword)

    # dict.fromkeys 去重且保持配置顺序，方便排查“哪条先命中”。
    return list(dict.fromkeys(normalized))
