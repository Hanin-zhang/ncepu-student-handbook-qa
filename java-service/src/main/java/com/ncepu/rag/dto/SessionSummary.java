package com.ncepu.rag.dto;

import com.ncepu.rag.entity.ChatSession;
import java.time.LocalDateTime;

/** 侧边栏摘要，不查询消息总数。 */
public record SessionSummary(String sessionId, String title, String modelId, LocalDateTime updatedAt,
                             String titleSource, boolean memoryEnabled, LocalDateTime pinnedAt) {
    public static SessionSummary of(ChatSession row) {
        return new SessionSummary(row.getId().toString(), row.getTitle(), row.getModelId(),
                row.getUpdatedAt(), row.getTitleSource(), Boolean.TRUE.equals(row.getMemoryEnabled()),
                row.getPinnedAt());
    }
}
