package com.ncepu.rag.dto;

/** 更新会话级模型响应：后续提问将使用新模型，历史消息保留各自模型。 */
public record SessionModelResp(String sessionId, String modelId) {
}
