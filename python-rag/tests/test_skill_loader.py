"""SkillLoader：加载、fail-fast、关闭开关、不碰 Qdrant。"""

from __future__ import annotations

from pathlib import Path

import pytest

from app.rag.skill_loader import (
    SkillLoadError,
    default_skills_dir,
    load_skill,
)


def test_loads_real_skill() -> None:
    skill = load_skill("campus-policy-qa")
    assert skill.enabled is True
    assert "[[C1]]" in skill.system_prompt
    assert skill.refusal_message
    assert skill.no_citation_hint


def test_missing_skill_fails_fast(tmp_path: Path) -> None:
    with pytest.raises(SkillLoadError):
        load_skill("not-exist", base_dir=tmp_path)


def test_empty_skill_fails_fast(tmp_path: Path) -> None:
    skill_dir = tmp_path / "empty"
    skill_dir.mkdir()
    (skill_dir / "SKILL.md").write_text("   \n", encoding="utf-8")
    with pytest.raises(SkillLoadError):
        load_skill("empty", base_dir=tmp_path)


def test_disabled_skill_uses_builtin_prompt() -> None:
    skill = load_skill("campus-policy-qa", enabled=False)
    assert skill.enabled is False
    assert "参考资料" in skill.system_prompt
    assert skill.refusal_message


def test_loader_does_not_touch_qdrant(monkeypatch) -> None:
    import app.store.qdrant_store as qdrant_module

    def explode(*args, **kwargs):
        raise AssertionError("SkillLoader 不应构造 QdrantStore")

    monkeypatch.setattr(qdrant_module.QdrantStore, "__init__", explode)
    skill = load_skill("campus-policy-qa")
    assert skill.name == "campus-policy-qa"


def test_default_skills_dir_is_under_app() -> None:
    path = default_skills_dir()
    assert path.name == "skills"
    assert (path / "campus-policy-qa" / "SKILL.md").is_file()
