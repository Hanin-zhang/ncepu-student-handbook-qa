package com.ncepu.rag.dto;

import java.time.LocalDateTime;

/**
 * 管理端问答日志项（R-14）：一条 ASSISTANT 记录 + 同 trace 的提问。
 *
 * <p>{@code question} 来自同 trace 的 USER 行（`uk_trace_role` 保证唯一）；
 * {@code refused} 是 {@code status=REFUSED} 的布尔投影，方便前端筛选与展示。
 */
public record ChatLogView(
        String logId,
        Long userId,
        String username,
        String sessionId,
        String question,
        String status,
        boolean refused,
        Integer latencyMs,
        String traceId,
        LocalDateTime createdAt) {
}
