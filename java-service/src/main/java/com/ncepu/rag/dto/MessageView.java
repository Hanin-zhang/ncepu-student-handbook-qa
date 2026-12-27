package com.ncepu.rag.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 消息列表项（R-06）。字段与 `docs/P11-接口文档.md` R-06 逐项对应。
 *
 * <p>{@code citations} 只有 ASSISTANT 消息可能非空；灰区（OK + 空正文 + 0 引用）
 * 是合法状态，前端据此显示「未找到直接依据」。
 */
public record MessageView(
        String messageId,
        String role,
        String content,
        String status,
        String refusalReason,
        String modelId,
        Integer latencyMs,
        LocalDateTime createdAt,
        List<ChatCitationView> citations,
        Feedback.State feedback) {

    public MessageView {
        citations = citations == null ? List.of() : List.copyOf(citations);
    }
}
