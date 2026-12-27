package com.ncepu.rag.service;

import com.ncepu.rag.grpc.ChatRequest;

/**
 * 一次问答的上下文（P09）。
 *
 * <p>{@code grpcRequest} 在 {@link ChatService#prepare} 里一次性组装好：
 * 词表快照、model_id、user_roles、trace 全部在这里定稿，桥接层只负责发。
 *
 * <p>{@code replay != null} 表示这是同一 trace 的重复请求（终态），
 * 不调 gRPC、不写库；只有 {@code grpcRequest == null}。
 *
 * @param startedNanos 收尾时算 latency_ms 用；{@code System.nanoTime()}，不是墙钟
 */
public record ChatContext(
        long userId,
        long sessionId,
        long assistantMessageId,
        String traceId,
        String question,
        String modelId,
        ChatRequest grpcRequest,
        long startedNanos,
        ReplayData replay,
        com.ncepu.rag.dto.DailyQuotaView quota,
        boolean reviewRequired) {
    public ChatContext(long userId, long sessionId, long assistantMessageId, String traceId, String question,
                       String modelId, ChatRequest grpcRequest, long startedNanos, ReplayData replay) {
        this(userId, sessionId, assistantMessageId, traceId, question, modelId, grpcRequest, startedNanos, replay, null, false);
    }

    public boolean isReplay() {
        return replay != null;
    }
}
