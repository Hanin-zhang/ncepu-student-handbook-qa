package com.ncepu.rag.dto;

import java.time.LocalDateTime;

/**
 * 审计日志项（R-20）。
 *
 * <p>{@code detail} 返回**已解析的 JSON 对象**（不是字符串）：前端可以直接渲染键值，
 * 不必再 `JSON.parse` 一次；历史脏数据解析失败时退化为原始字符串。
 */
public record AuditLogView(
        String id,
        String action,
        String result,
        Long operatorId,
        String resourceType,
        String resourceId,
        Object detail,
        String ip,
        String userAgent,
        String traceId,
        LocalDateTime createdAt) {
}
