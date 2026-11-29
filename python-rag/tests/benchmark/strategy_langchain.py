"""方案 C：LangChain 组合（MarkdownHeaderTextSplitter + RecursiveCharacterTextSplitter）。

两个要点：
* `strip_headers=False`：标题行保留在正文里，否则引用无法展示章节名；
* `separators` 必须补中文标点，默认那套是英文的，中文长段会退化到按字符硬切。
"""

from __future__ import annotations

from langchain_text_splitters import (
    MarkdownHeaderTextSplitter,
    RecursiveCharacterTextSplitter,
)

from base import PARAMS, ChunkRecord

HEADERS = [("#", "h1"), ("##", "h2"), ("###", "h3")]

SEPARATORS = ["\n\n", "\n", "。", "！", "？", "；", "，", " ", ""]


def split(text: str, params: dict | None = None) -> list[ChunkRecord]:
    p = {**PARAMS, **(params or {})}

    header_splitter = MarkdownHeaderTextSplitter(
        headers_to_split_on=HEADERS,
        strip_headers=False,
    )
    docs = header_splitter.split_text(text)

    size_splitter = RecursiveCharacterTextSplitter(
        chunk_size=p["max"],
        chunk_overlap=p["overlap"],
        separators=SEPARATORS,
        keep_separator=True,
    )
    pieces = size_splitter.split_documents(docs)

    records: list[ChunkRecord] = []
    for i, d in enumerate(pieces):
        path = " > ".join(
            d.metadata[k] for k in ("h1", "h2", "h3") if d.metadata.get(k)
        )
        records.append(
            ChunkRecord(
                index=i,
                text=d.page_content,
                section_path=path,
                meta={"metadata_keys": sorted(d.metadata.keys())},
            )
        )
    return records
