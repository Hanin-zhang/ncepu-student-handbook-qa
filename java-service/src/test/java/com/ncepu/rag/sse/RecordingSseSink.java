package com.ncepu.rag.sse;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/** 记录型 SseSink：单测用，不依赖 Servlet 容器。 */
final class RecordingSseSink implements SseSink {

    record Frame(String event, Object data) {
    }

    private final List<Frame> frames = Collections.synchronizedList(new ArrayList<>());
    final CountDownLatch completed = new CountDownLatch(1);

    volatile Thread lastSendThread;
    volatile int completeCount;
    /** {@code >=0} 时，第 N 帧（0 基）开始抛 IOException，模拟客户端断开。 */
    volatile int failAfterFrames = -1;

    @Override
    public void send(String event, Object data) throws IOException {
        lastSendThread = Thread.currentThread();
        if (failAfterFrames >= 0 && frames.size() >= failAfterFrames) {
            throw new IOException("client gone");
        }
        frames.add(new Frame(event, data));
    }

    @Override
    public void complete() {
        completeCount++;
        completed.countDown();
    }

    List<Frame> frames() {
        synchronized (frames) {
            return List.copyOf(frames);
        }
    }

    List<String> names() {
        return frames().stream().map(Frame::event).toList();
    }

    Frame last() {
        List<Frame> snapshot = frames();
        return snapshot.isEmpty() ? null : snapshot.get(snapshot.size() - 1);
    }

    long count(String name) {
        return frames().stream().filter(frame -> frame.event().equals(name)).count();
    }
}
