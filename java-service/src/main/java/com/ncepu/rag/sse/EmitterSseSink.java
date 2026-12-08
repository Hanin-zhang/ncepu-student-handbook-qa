package com.ncepu.rag.sse;

import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;

/** {@link SseEmitter} 的薄适配；除转发外不做任何事，保证测试实现与真实实现同构。 */
public final class EmitterSseSink implements SseSink {

    private final SseEmitter emitter;

    public EmitterSseSink(SseEmitter emitter) {
        this.emitter = emitter;
    }

    @Override
    public void send(String event, Object data) throws IOException {
        emitter.send(SseEmitter.event()
                .name(event)
                .data(data, MediaType.APPLICATION_JSON));
    }

    @Override
    public void complete() {
        emitter.complete();
    }
}
