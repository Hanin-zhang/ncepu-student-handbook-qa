package com.ncepu.rag.sse;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * 每流一个的单线程串行发送器（03 §3.5 / SSE-8）。
 *
 * <p>为什么必须串行：{@code SseEmitter.send} 不是线程安全的，而心跳线程与
 * gRPC 回调线程会并发写同一个 emitter。串行化只能用**单线程队列**，
 * 不能用 {@code synchronized}——JDK 21 上它会 pin 住载体线程。
 *
 * <p>为什么线程是虚拟线程：每个流要活几十秒，池化只会把并发上限重新钉死。
 *
 * <p>断连处理：{@code send} 抛 {@link java.io.IOException}/{@link IllegalStateException}
 * 时置 closed、回调一次 {@code onDisconnect}（由桥接层 cancel gRPC），后续帧全部丢弃。
 */
public final class SseSender {

    private final SseSink sink;
    private final Runnable onDisconnect;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean disconnected = new AtomicBoolean(false);
    private final AtomicBoolean completed = new AtomicBoolean(false);
    private final ExecutorService single;

    private volatile Thread senderThread;

    public SseSender(SseSink sink, Runnable onDisconnect) {
        this.sink = sink;
        this.onDisconnect = onDisconnect == null ? () -> { } : onDisconnect;
        this.single = Executors.newSingleThreadExecutor(
                Thread.ofVirtual().name("sse-sender-", 0).factory());
    }

    /** 入队一帧；返回后不代表已写出。关闭后调用是 no-op。 */
    public void send(String event, Object data) {
        send(event, data, () -> true);
    }

    /**
     * 带“入队时再判一次”的发送。
     *
     * <p>心跳必须用它：只在调用方线程检查 {@code finished} 不够——心跳可能已被调度、
     * 检查通过后又被抢占，等 driver 发完 {@code done} 才入队。把判定放到实际执行的
     * 单线程任务里，才能保证 {@code done} 之后不会冒出 {@code ping}。
     */
    public void send(String event, Object data, BooleanSupplier permit) {
        if (closed.get()) {
            return;
        }
        try {
            single.execute(() -> {
                if (closed.get() || !permit.getAsBoolean()) {
                    return;
                }
                senderThread = Thread.currentThread();
                try {
                    sink.send(event, data);
                } catch (java.io.IOException | RuntimeException exc) {
                    // 客户端已断开：置标记、只 cancel 一次，不把异常抛回执行器。
                    closed.set(true);
                    if (disconnected.compareAndSet(false, true)) {
                        onDisconnect.run();
                    }
                }
            });
        } catch (RejectedExecutionException exc) {
            // 已 shutdown：流已结束，丢弃即可。
            closed.set(true);
        }
    }

    public boolean isClosed() {
        return closed.get();
    }

    /** 供测试断言：真正执行 send 的线程是不是虚拟线程。 */
    Thread senderThread() {
        return senderThread;
    }

    /**
     * 先 drain 再 complete：反过来的话最后一帧 {@code done} 会被丢掉，
     * 前端收不到结束帧就会一直 loading。
     */
    public void awaitDrainThenComplete() {
        if (!completed.compareAndSet(false, true)) {
            return;
        }
        single.shutdown();
        try {
            if (!single.awaitTermination(2, TimeUnit.SECONDS)) {
                single.shutdownNow();
            }
        } catch (InterruptedException exc) {
            Thread.currentThread().interrupt();
            single.shutdownNow();
        }
        try {
            sink.complete();
        } catch (RuntimeException ignore) {
            // 客户端断开/已 complete：容器可能已关闭该 emitter，无需再处理。
        }
    }

    /** 收尾兜底：未正常 drain 时强制释放线程，避免持有 emitter 引用。 */
    public void shutdownNow() {
        single.shutdownNow();
    }
}
