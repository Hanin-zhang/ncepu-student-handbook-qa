"""RAG 核心模块（P03 起）：解析 → 分块。"""

from app.rag.chunker import Chunk, DocumentMeta, StructureAwareChunker
from app.rag.parser import (
    BaseParser,
    Block,
    EmptyDocumentError,
    MarkdownParser,
    ParsedDocument,
    ParserRegistry,
    Section,
    UnsupportedFormatError,
)
from app.rag.tokenizer import CharRatioCounter, TokenCounter, build_counter

__all__ = [
    "BaseParser",
    "Block",
    "CharRatioCounter",
    "Chunk",
    "DocumentMeta",
    "EmptyDocumentError",
    "MarkdownParser",
    "ParsedDocument",
    "ParserRegistry",
    "Section",
    "StructureAwareChunker",
    "TokenCounter",
    "UnsupportedFormatError",
    "build_counter",
]
