"""Skill 加载器（03 §4.2.7 / FR-28）。

约束：

* Skill 只从文件系统读取（``app/skills/{name}/SKILL.md`` + ``config.yaml``），
  **不进入 Qdrant**，也不参与向量化；
* 启动时一次性加载；``SKILL.md`` 缺失或为空 → 快速失败，不静默使用空 prompt；
* 一期不做热更新，改 Skill 需要重启服务；
* 路径基于 ``__file__`` 解析，而不是当前工作目录——从仓库根或任意目录启动
  都应能找到 ``app/skills``；
* P07 起移除 ``ENABLE_SKILL`` 开关：Skill 配置恒定加载。之前的开关会把
  ``config.yaml`` 一起清空，导致「关掉提示词顺带关掉边界词与拒答文案」，
  属于半开状态，已经去掉。
"""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import yaml

_DEFAULT_REFUSAL = "该问题超出学生手册范围，建议咨询相关部门或查阅其他资料。"
_DEFAULT_NO_CITATION_HINT = "未找到直接依据"


class SkillLoadError(RuntimeError):
    """Skill 文件缺失/为空/格式错误。启动阶段必须失败，而不是带着空 prompt 运行。"""


@dataclass(frozen=True)
class Skill:
    name: str
    system_prompt: str
    refusal_message: str
    no_citation_hint: str = _DEFAULT_NO_CITATION_HINT
    config: Mapping[str, Any] = field(default_factory=dict)


def default_skills_dir() -> Path:
    """``app/rag/skill_loader.py`` → ``app/skills``。"""
    return Path(__file__).resolve().parents[1] / "skills"


def load_skill(name: str, *, base_dir: Path | None = None) -> Skill:
    skills_dir = Path(base_dir) if base_dir is not None else default_skills_dir()
    skill_dir = skills_dir / name
    skill_md = skill_dir / "SKILL.md"
    if not skill_md.is_file():
        raise SkillLoadError(f"Skill {name} 缺少 SKILL.md: {skill_md}")

    try:
        system_prompt = skill_md.read_text(encoding="utf-8").strip()
    except OSError as exc:
        raise SkillLoadError(f"读取 {skill_md} 失败: {exc}") from exc
    if not system_prompt:
        raise SkillLoadError(f"Skill {name} 的 SKILL.md 为空: {skill_md}")

    config: dict[str, Any] = {}
    config_path = skill_dir / "config.yaml"
    if config_path.is_file():
        try:
            raw = yaml.safe_load(config_path.read_text(encoding="utf-8"))
        except (OSError, yaml.YAMLError) as exc:
            raise SkillLoadError(f"解析 {config_path} 失败: {exc}") from exc
        if raw is not None and not isinstance(raw, dict):
            raise SkillLoadError(f"{config_path} 顶层必须是对象")
        config = dict(raw or {})

    refusal_message = str(config.get("refusal_message") or _DEFAULT_REFUSAL).strip()
    if not refusal_message:
        raise SkillLoadError(f"Skill {name} 的 refusal_message 不能为空")

    return Skill(
        name=name,
        system_prompt=system_prompt,
        refusal_message=refusal_message,
        no_citation_hint=str(
            config.get("no_citation_hint") or _DEFAULT_NO_CITATION_HINT
        ).strip(),
        config=config,
    )
