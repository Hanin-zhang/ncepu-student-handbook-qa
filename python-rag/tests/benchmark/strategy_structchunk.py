"""方案 B：structchunk 0.1.0（`pip install structchunk`，纯 Python、零依赖）。

调用其默认的 hierarchical 算法。参数只能给字符上限，没有 overlap 选项——
这正是本次对比要暴露的差异点之一。
"""

from __future__ import annotations

import structchunk

from base import PARAMS, ChunkRecord


def split(text: str, params: dict | None = None) -> list[ChunkRecord]:
    p = {**PARAMS, **(params or {})}

    chunks = structchunk.chunk(
        text,
        algorithm="hierarchical",
        max_chars=p["max"],
        min_chunk_size=p["min_tail"],
    )

    records: list[ChunkRecord] = []
    for i, c in enumerate(chunks):
        meta = c.metadata
        # breadcrumb 形如 ['# 华北电力大学学生手册', '## 第三部分 教学管理']
        breadcrumb = list(getattr(meta, "header_breadcrumb", []) or [])
        path = " > ".join(b.lstrip("# ").strip() for b in breadcrumb)
        records.append(
            ChunkRecord(
                index=i,
                text=c.content,
                section_path=path,
                meta={
                    "breadcrumb": breadcrumb,
                    "content_length": getattr(meta, "content_length", None),
                    "section_complete": getattr(meta, "is_section_complete", None),
                },
            )
        )
    return records
