package com.ncepu.rag.dto;

/**
 * 更新会话级模型请求（不影响会话历史与标题）。
 */
public record SessionModelReq(String modelId) {
}
