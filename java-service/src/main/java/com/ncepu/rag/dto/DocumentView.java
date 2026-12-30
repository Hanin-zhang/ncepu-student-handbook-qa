package com.ncepu.rag.dto;

import java.time.LocalDateTime;

/** 文档列表项（R-11）。 */
public record DocumentView(
        String docId,
        String fileName,
        String title,
        String version,
        String status,
        Long sizeBytes,
        Integer chunkCount,
        String errorMessage,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        Boolean webActive) {
}
