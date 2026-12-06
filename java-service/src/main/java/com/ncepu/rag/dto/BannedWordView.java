package com.ncepu.rag.dto;

import java.time.LocalDateTime;

/**
 * 违禁词列表项 / 新增修改结果（R-15~R-17）。
 *
 * @param id        主键
 * @param word      词条
 * @param scope     QUESTION / ANSWER / BOTH
 * @param matchType 一期恒为 CONTAINS
 * @param enabled   是否启用
 * @param createdBy 创建管理员（P08 前为占位）
 */
public record BannedWordView(
        Long id,
        String word,
        String scope,
        String matchType,
        Boolean enabled,
        Long createdBy,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {
}
