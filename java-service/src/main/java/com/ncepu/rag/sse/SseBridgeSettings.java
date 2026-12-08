package com.ncepu.rag.sse;

import com.ncepu.rag.config.AppProperties;

/**
 * 桥接层的三个时间参数。
 *
 * <p>{@code awaitMs} 比 gRPC deadline 多留 5s：正常情况下 gRPC 会先以
 * {@code DEADLINE_EXCEEDED} 结束并让 driver 发 error 帧；driver 的等待只是兜底，
 * 防止框架某种情况下既不回调 onError 也不回调 onCompleted。
 *
 * @param sseTimeoutMs SseEmitter 超时（必须 > gRPC deadline，否则 emitter 先断）
 * @param heartbeatMs  心跳间隔
 * @param awaitMs      driver 等待流终止的上限
 */
public record SseBridgeSettings(long sseTimeoutMs, long heartbeatMs, long awaitMs) {

    public static SseBridgeSettings from(AppProperties props) {
        return new SseBridgeSettings(
                props.sse().timeoutMs(),
                props.sse().heartbeatMs(),
                props.rag().timeouts().chatMs() + 5_000L);
    }
}
