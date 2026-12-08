package com.ncepu.rag.sse;

import java.io.IOException;

/**
 * SSE 写的测试接缝（P09）。
 *
 * <p>{@code SseEmitter.send} 并发不安全且会抛 {@link IOException}，所以真实实现
 * 只包一层；单元测试用记录型实现，不依赖 Servlet 容器。
 */
public interface SseSink {

    void send(String event, Object data) throws IOException;

    void complete();
}
