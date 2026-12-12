package com.ncepu.rag.dto;

import java.time.LocalDateTime;

/**
 * 会话列表项（R-04）。
 *
 * @param sessionId    字符串形式主键，与 R-05/R-06 一致
 * @param title        标题（可能仍是「新会话」）
 * @param modelId      会话级模型；null 表示服务端默认
 * @param updatedAt    最近活跃时间，列表按它倒序
 * @param messageCount 该会话消息条数（含 USER 与 ASSISTANT）
 * @param titleSource  AUTO=自动生成 / USER=用户手改
 * @param memoryEnabled 是否为该会话开启长期记忆
 */
public record SessionView(
        String sessionId,
        String title,
        String modelId,
        LocalDateTime updatedAt,
        long messageCount,
        String titleSource,
        boolean memoryEnabled) {
}
