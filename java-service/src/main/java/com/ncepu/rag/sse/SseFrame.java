package com.ncepu.rag.sse;

/** 一个待写出的 SSE 帧：帧名 + 已结构化的 payload（由 SseEmitter 序列化为 JSON）。 */
public record SseFrame(String event, Object data) {
}
