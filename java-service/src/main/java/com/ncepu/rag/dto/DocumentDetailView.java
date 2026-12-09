package com.ncepu.rag.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 文档详情（R-12）：元数据 + 分块清单。
 *
 * <p>{@code chunks} 按 {@code chunk_index} 升序，条数应等于 {@code chunkCount}
 * （P10 验收⑥就是拿这两个数对账）。
 */
public record DocumentDetailView(
        String docId,
        String fileName,
        String title,
        String version,
        String source,
        String permission,
        String mimeType,
        Long sizeBytes,
        String sha256,
        String status,
        String errorMessage,
        Integer chunkCount,
        Long uploaderId,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<DocumentChunkView> chunks) {

    public DocumentDetailView {
        chunks = chunks == null ? List.of() : List.copyOf(chunks);
    }
}
