package com.ncepu.rag.dto;

/**
 * 分块预览项（R-12）。来自 {@code doc_chunk_meta}，**不含正文**：
 * 正文在 Qdrant payload 里，管理端只展示章节路径与块大小（04 P10 验收⑥）。
 */
public record DocumentChunkView(
        int chunkIndex,
        String sectionPath,
        String clause,
        Integer tokenCount,
        String qdrantPointId) {
}
