package com.ncepu.rag.sse;

import com.ncepu.rag.client.ChatStreamer;
import com.ncepu.rag.client.RagChatCall;
import com.ncepu.rag.dto.ChatCitationView;
import com.ncepu.rag.dto.ChatSseEvents;
import com.ncepu.rag.entity.ChatMessageStatus;
import com.ncepu.rag.grpc.ChatChunk;
import com.ncepu.rag.grpc.ChatEventType;
import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.grpc.Citation;
import com.ncepu.rag.grpc.RefusalInfo;
import com.ncepu.rag.grpc.RefusalReason;
import com.ncepu.rag.service.ChatContext;
import com.ncepu.rag.service.ChatOutcome;
import com.ncepu.rag.service.ChatService;
import com.ncepu.rag.service.ReplayData;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

/**
 * P09 SSE 桥单测：帧全集/顺序、拒答、错误、断连 cancel、心跳、回放、虚拟线程。
 *
 * <p>用记录型 Sink + fake streamer，不连 Python，也不经 Servlet 容器；
 * 真实端口的异步派发由 ChatSseIntegrationTest 覆盖。
 */
class SseStreamBridgeTest {

    private ExecutorService sseExecutor;
    private ScheduledExecutorService heartbeatScheduler;
    private ChatService chatService;

    @BeforeEach
    void setUp() {
        sseExecutor = Executors.newVirtualThreadPerTaskExecutor();
        heartbeatScheduler = Executors.newScheduledThreadPool(1);
        chatService = mock(ChatService.class);
    }

    @AfterEach
    void tearDown() {
        sseExecutor.shutdownNow();
        heartbeatScheduler.shutdownNow();
    }

    @Test
    @DisplayName("test_sse_event_mapping：started 首帧、done 末帧、content/citation 顺序正确且线程为虚拟")
    void mapsFramesInOrder() {
        RecordingSseSink sink = new RecordingSseSink();
        FakeStreamer streamer = new FakeStreamer(observer -> {
            observer.onNext(content("a", 1));
            observer.onNext(content("b", 2));
            observer.onNext(citationChunk());
            observer.onNext(finished(4));
            observer.onCompleted();
        });
        SseStreamBridge bridge = bridge(streamer, new SseBridgeSettings(5000, 1000, 3000));

        ChatContext ctx = context();
        bridge.start(ctx, sink);

        assertThat(awaitComplete(sink)).isTrue();
        assertThat(sink.names()).containsExactly("started", "content", "content", "citation", "done");
        assertThat(sink.last().event()).isEqualTo("done");

        ChatSseEvents.Done done = (ChatSseEvents.Done) sink.last().data();
        assertThat(done.messageId()).isEqualTo("9");
        assertThat(done.answerLen()).isEqualTo(2);
        assertThat(done.citationCount()).isEqualTo(1);

        assertThat(streamer.driverThread).isNotNull();
        assertThat(streamer.driverThread.isVirtual()).isTrue();
        assertThat(sink.lastSendThread.isVirtual()).isTrue();

        ChatOutcome outcome = captureOutcome(ctx);
        assertThat(outcome.answer()).isEqualTo("ab");
        assertThat(outcome.citations()).hasSize(1);
        assertThat(outcome.refusal()).isNull();
        assertThat(outcome.error()).isNull();
    }

    @Test
    @DisplayName("拒答：只发 refusal + done，不写引用，outcome.refusal 非空")
    void refusalFrameAndDone() {
        RecordingSseSink sink = new RecordingSseSink();
        FakeStreamer streamer = new FakeStreamer(observer -> {
            observer.onNext(refusalChunk());
            observer.onNext(finished(2));
            observer.onCompleted();
        });
        SseStreamBridge bridge = bridge(streamer, new SseBridgeSettings(5000, 1000, 3000));

        ChatContext ctx = context();
        bridge.start(ctx, sink);

        assertThat(awaitComplete(sink)).isTrue();
        assertThat(sink.names()).containsExactly("started", "refusal", "done");
        ChatSseEvents.Refusal refusal = (ChatSseEvents.Refusal) sink.frames().get(1).data();
        assertThat(refusal.reason()).isEqualTo("OUT_OF_DOMAIN");
        assertThat(refusal.message()).isEqualTo("引导语");

        ChatOutcome outcome = captureOutcome(ctx);
        assertThat(outcome.refusal()).isNotNull();
        assertThat(outcome.citations()).isEmpty();
    }

    @Test
    @DisplayName("gRPC onError：发 error(RAG_UNAVAILABLE) + done，outcome.error 非空")
    void transportErrorFrameAndDone() {
        RecordingSseSink sink = new RecordingSseSink();
        FakeStreamer streamer = new FakeStreamer(observer -> observer.onError(
                Status.UNAVAILABLE.withDescription("python down").asRuntimeException()));
        SseStreamBridge bridge = bridge(streamer, new SseBridgeSettings(5000, 1000, 3000));

        ChatContext ctx = context();
        bridge.start(ctx, sink);

        assertThat(awaitComplete(sink)).isTrue();
        assertThat(sink.names()).containsExactly("started", "error", "done");
        ChatSseEvents.ErrorEvent error = (ChatSseEvents.ErrorEvent) sink.frames().get(1).data();
        assertThat(error.code()).isEqualTo("RAG_UNAVAILABLE");
        assertThat(error.message()).isEqualTo("python down");

        ChatOutcome outcome = captureOutcome(ctx);
        assertThat(outcome.error()).isNotNull();
        assertThat(outcome.error().getCode()).isEqualTo("RAG_UNAVAILABLE");
    }

    @Test
    @DisplayName("test_sse_client_disconnect_cancels_grpc：写失败 → cancel gRPC、不吐后续帧、落 ERROR")
    void clientDisconnectCancelsGrpc() {
        RecordingSseSink sink = new RecordingSseSink();
        sink.failAfterFrames = 0;
        FakeStreamer streamer = new FakeStreamer(null);
        SseStreamBridge bridge = bridge(streamer, new SseBridgeSettings(5000, 1000, 3000));

        ChatContext ctx = context();
        bridge.start(ctx, sink);

        assertThat(awaitComplete(sink)).isTrue();
        assertThat(sink.names()).isEmpty();
        assertThat(streamer.awaitCall()).isNotNull();
        assertThat(streamer.call.cancels.get()).isGreaterThanOrEqualTo(1);

        ChatOutcome outcome = captureOutcome(ctx);
        assertThat(outcome.error()).isNotNull();
        assertThat(outcome.error().getCode()).isEqualTo("CLIENT_DISCONNECTED");
    }

    @Test
    @DisplayName("test_sse_heartbeat：空闲时发 ping，且 done 之后不再有 ping")
    void heartbeatStopsBeforeDone() throws Exception {
        RecordingSseSink sink = new RecordingSseSink();
        FakeStreamer streamer = new FakeStreamer(null);
        SseStreamBridge bridge = bridge(streamer, new SseBridgeSettings(5000, 20, 3000));

        ChatContext ctx = context();
        bridge.start(ctx, sink);

        long deadline = System.currentTimeMillis() + 1500;
        while (System.currentTimeMillis() < deadline && sink.count("ping") == 0) {
            Thread.sleep(10);
        }
        assertThat(sink.count("ping")).isGreaterThanOrEqualTo(1);

        streamer.awaitCall().complete();

        assertThat(awaitComplete(sink)).isTrue();
        assertThat(sink.last().event()).isEqualTo("done");
        long doneIndex = -1;
        List<String> names = sink.names();
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).equals("done")) {
                doneIndex = i;
            }
        }
        assertThat(doneIndex).isEqualTo(names.size() - 1);
    }

    @Test
    @DisplayName("重复 trace 回放：不调 gRPC，发 started/content/citation/done")
    void replayDoesNotCallGrpc() {
        RecordingSseSink sink = new RecordingSseSink();
        FakeStreamer streamer = new FakeStreamer(observer -> {
            throw new AssertionError("回放不应调用 gRPC");
        });
        SseStreamBridge bridge = bridge(streamer, new SseBridgeSettings(5000, 1000, 3000));

        ChatCitationView view = new ChatCitationView(
                "d", "t", "s", "c", "src", "v", 1, 0.5f, "snip", 1);
        ChatContext ctx = new ChatContext(1L, 7L, 9L, "trace-1", "q", null, null,
                System.nanoTime(),
                new ReplayData(ChatMessageStatus.OK, "存量答案", null, List.of(view)));

        bridge.start(ctx, sink);

        assertThat(awaitComplete(sink)).isTrue();
        assertThat(sink.names()).containsExactly("started", "content", "citation", "done");
        assertThat(streamer.calls.get()).isZero();
        ChatSseEvents.Done done = (ChatSseEvents.Done) sink.last().data();
        assertThat(done.answerLen()).isEqualTo(4);
        assertThat(done.citationCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("回放拒答：started/refusal/done，不调 gRPC")
    void replayRefusal() {
        RecordingSseSink sink = new RecordingSseSink();
        FakeStreamer streamer = new FakeStreamer(null);
        SseStreamBridge bridge = bridge(streamer, new SseBridgeSettings(5000, 1000, 3000));

        ChatContext ctx = new ChatContext(1L, 7L, 9L, "trace-1", "q", null, null,
                System.nanoTime(),
                new ReplayData(ChatMessageStatus.REFUSED, "引导语", "OUT_OF_DOMAIN", List.of()));

        bridge.start(ctx, sink);

        assertThat(awaitComplete(sink)).isTrue();
        assertThat(sink.names()).containsExactly("started", "refusal", "done");
        assertThat(streamer.calls.get()).isZero();
    }

    // ---------------------------------------------------------------- helpers

    private SseStreamBridge bridge(ChatStreamer streamer, SseBridgeSettings settings) {
        return new SseStreamBridge(streamer, chatService, sseExecutor,
                heartbeatScheduler, settings);
    }

    private boolean awaitComplete(RecordingSseSink sink) {
        try {
            return sink.completed.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException exc) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private ChatOutcome captureOutcome(ChatContext ctx) {
        ArgumentCaptor<ChatOutcome> captor = ArgumentCaptor.forClass(ChatOutcome.class);
        verify(chatService, timeout(3000)).finish(eq(ctx), captor.capture());
        return captor.getValue();
    }

    @Test
    void manualReviewOnlySignalsPendingAfterSavingTheDraft() {
        RecordingSseSink sink = new RecordingSseSink();
        FakeStreamer streamer = new FakeStreamer(observer -> {
            observer.onNext(content("未审核", 1));
            observer.onNext(citationChunk());
            observer.onNext(finished(3));
            observer.onCompleted();
        });
        var ctx = manualContext();
        org.mockito.Mockito.doAnswer(call -> {
            assertThat(sink.names()).containsExactly("started");
            return null;
        }).when(chatService).finish(eq(ctx), any());
        bridge(streamer, new SseBridgeSettings(5000, 1000, 3000)).start(ctx, sink);
        assertThat(awaitComplete(sink)).isTrue();
        assertThat(sink.names()).containsExactly("started", "review_pending", "done");
        assertThat(sink.last().data()).isEqualTo(new ChatSseEvents.Done("9", 0, 0));
        var draft = captureOutcome(ctx);
        assertThat(draft.answer()).isEqualTo("未审核");
        assertThat(draft.citations()).hasSize(1);
    }

    @Test
    void lateRefusalInManualModeHidesPriorContentAndCitations() {
        var sink = new RecordingSseSink();
        var streamer = new FakeStreamer(observer -> {
            observer.onNext(content("未审核", 1));
            observer.onNext(citationChunk());
            observer.onNext(refusalChunk());
            observer.onCompleted();
        });
        bridge(streamer, new SseBridgeSettings(5000, 1000, 3000)).start(manualContext(), sink);
        assertThat(awaitComplete(sink)).isTrue();
        assertThat(sink.names()).containsExactly("started", "refusal", "done");
        assertThat(sink.last().data()).isEqualTo(new ChatSseEvents.Done("9", 0, 0));
    }

    @Test
    void failedSubmissionDoesNotSignalSuccessOrExposeDraft() {
        var ctx = manualContext();
        var sink = new RecordingSseSink();
        var streamer = new FakeStreamer(observer -> {
            observer.onNext(content("未审核", 1));
            observer.onNext(finished(3));
            observer.onCompleted();
        });
        org.mockito.Mockito.doThrow(new IllegalStateException("DB")).doNothing()
                .when(chatService).finish(eq(ctx), any());
        bridge(streamer, new SseBridgeSettings(5000, 1000, 3000)).start(ctx, sink);
        assertThat(awaitComplete(sink)).isTrue();
        assertThat(sink.names()).containsExactly("started", "error", "done");
        var calls = ArgumentCaptor.forClass(ChatOutcome.class);
        verify(chatService, org.mockito.Mockito.times(2)).finish(eq(ctx), calls.capture());
        assertThat(calls.getValue().error().getCode()).isEqualTo("REVIEW_FAILED");
        assertThat(calls.getValue().answer()).isEmpty();
    }

    private static ChatContext manualContext() {
        return new ChatContext(1L, 7L, 9L, "trace-1", "q", null,
                ChatRequest.getDefaultInstance(), System.nanoTime(), null, null, true);
    }

    private static ChatContext context() {
        return new ChatContext(1L, 7L, 9L, "trace-1", "q", null,
                ChatRequest.getDefaultInstance(), System.nanoTime(), null);
    }

    private static ChatChunk content(String text, int seq) {
        return ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_CONTENT)
                .setContent(text)
                .setSeq(seq)
                .setEmittedAtMs(System.currentTimeMillis())
                .build();
    }

    private static ChatChunk citationChunk() {
        return ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_CITATION)
                .addCitations(Citation.newBuilder()
                        .setDocId("doc-1")
                        .setRank(1)
                        .setScore(0.5f)
                        .build())
                .setEmittedAtMs(System.currentTimeMillis())
                .build();
    }

    private static ChatChunk refusalChunk() {
        return ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_REFUSAL)
                .setRefusal(RefusalInfo.newBuilder()
                        .setReason(RefusalReason.REFUSAL_REASON_OUT_OF_DOMAIN)
                        .setMessage("引导语")
                        .build())
                .setEmittedAtMs(System.currentTimeMillis())
                .build();
    }

    private static ChatChunk finished(int seq) {
        return ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_FINISHED)
                .setFinished(true)
                .setSeq(seq)
                .setEmittedAtMs(System.currentTimeMillis())
                .build();
    }

    private static final class FakeStreamer implements ChatStreamer {
        private final Consumer<StreamObserver<ChatChunk>> behavior;
        final AtomicInteger calls = new AtomicInteger();
        volatile Thread driverThread;
        volatile FakeCall call;

        FakeStreamer(Consumer<StreamObserver<ChatChunk>> behavior) {
            this.behavior = behavior;
        }

        @Override
        public RagChatCall stream(ChatRequest request, StreamObserver<ChatChunk> observer) {
            calls.incrementAndGet();
            driverThread = Thread.currentThread();
            call = new FakeCall(observer);
            if (behavior != null) {
                behavior.accept(observer);
            }
            return call;
        }

        FakeCall awaitCall() {
            long deadline = System.currentTimeMillis() + 2000;
            while (call == null && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException exc) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return call;
        }
    }

    private static final class FakeCall implements RagChatCall {
        private final StreamObserver<ChatChunk> observer;
        final AtomicInteger cancels = new AtomicInteger();
        final AtomicBoolean closed = new AtomicBoolean();

        FakeCall(StreamObserver<ChatChunk> observer) {
            this.observer = observer;
        }

        @Override
        public void cancel(String reason) {
            cancels.incrementAndGet();
        }

        @Override
        public void close() {
            closed.set(true);
        }

        void complete() {
            observer.onCompleted();
        }
    }
}
