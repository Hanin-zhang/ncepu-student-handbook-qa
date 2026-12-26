package com.ncepu.rag.dto;

/** R-05 响应：{@code data.sessionId}。字符串类型在 R-05 / R-08 / R-06 三处保持一致。 */
public record SessionCreatedResp(String sessionId, boolean memoryEnabled, SessionSummary session) {
}
