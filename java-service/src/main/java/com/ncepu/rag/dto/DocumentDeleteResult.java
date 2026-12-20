package com.ncepu.rag.dto;

/** affectedChunks 仅统计本次成功清理的向量点。 */
public record DocumentDeleteResult(String documentId, String status, int affectedChunks) {
}
