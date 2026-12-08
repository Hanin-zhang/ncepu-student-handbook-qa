package com.ncepu.rag.sse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** P09：单线程串行发送器（帧顺序、断连、drain 后 complete）。 */
class SseSenderTest {

    @Test
    @DisplayName("所有帧按入队顺序写出，且写线程是虚拟线程")
    void sendsInOrderOnVirtualThread() {
        RecordingSseSink sink = new RecordingSseSink();
        SseSender sender = new SseSender(sink, () -> { });

        sender.send("started", "1");
        sender.send("content", "2");
        sender.send("done", "3");
        sender.awaitDrainThenComplete();

        assertThat(sink.names()).containsExactly("started", "content", "done");
        assertThat(sink.completeCount).isEqualTo(1);
        assertThat(sink.lastSendThread).isNotNull();
        assertThat(sink.lastSendThread.isVirtual()).isTrue();
    }

    @Test
    @DisplayName("写失败 → 置 closed、断连回调只执行一次、后续帧丢弃")
    void writeFailureTriggersSingleDisconnect() {
        RecordingSseSink sink = new RecordingSseSink();
        sink.failAfterFrames = 1;
        AtomicInteger disconnects = new AtomicInteger();
        SseSender sender = new SseSender(sink, disconnects::incrementAndGet);

        sender.send("started", "1");
        sender.send("content", "2");
        sender.send("done", "3");
        sender.awaitDrainThenComplete();

        assertThat(sink.names()).containsExactly("started");
        assertThat(disconnects.get()).isEqualTo(1);
        assertThat(sender.isClosed()).isTrue();
    }

    @Test
    @DisplayName("awaitDrainThenComplete 幂等：complete 只调用一次")
    void completesOnlyOnce() {
        RecordingSseSink sink = new RecordingSseSink();
        SseSender sender = new SseSender(sink, () -> { });

        sender.send("done", "1");
        sender.awaitDrainThenComplete();
        sender.awaitDrainThenComplete();

        assertThat(sink.completeCount).isEqualTo(1);
    }
}
