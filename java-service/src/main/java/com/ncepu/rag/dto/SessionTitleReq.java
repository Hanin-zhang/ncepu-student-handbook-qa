package com.ncepu.rag.dto;

/**
 * R-26：用户手动修改会话标题。
 *
 * <p>长度与 DB 列一致（≤128），但建议前端限制在 16~30 字；换行会被拒绝。
 */
public record SessionTitleReq(String title) {
}
