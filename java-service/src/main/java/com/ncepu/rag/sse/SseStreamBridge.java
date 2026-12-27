package com.ncepu.rag.sse;

import com.ncepu.rag.client.ChatStreamer;
import com.ncepu.rag.client.RagChatCall;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.ChatSseEvents;
import com.ncepu.rag.entity.ChatMessageStatus;
import com.ncepu.rag.grpc.ChatChunk;
import com.ncepu.rag.grpc.Citation;
import com.ncepu.rag.grpc.ErrorInfo;
import com.ncepu.rag.grpc.RefusalInfo;
import com.ncepu.rag.service.ChatContext;
import com.ncepu.rag.service.ChatOutcome;
import com.ncepu.rag.service.ChatService;
import com.ncepu.rag.service.ReplayData;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * gRPC 流 → SSE 帧的桥接（P09，03 §3.5）。
 *
 * <p>线程模型：
 * <ul>
 *   <li>Tomcat 请求线程只做 prepare，返回 emitter 后立即归还；</li>
 *   <li>每个流一条 driver 虚拟线程（{@code sseExecutor}），阻塞等 gRPC 结束；</li>
 *   <li>每个流一个 {@link SseSender} 单线程虚拟执行器，串行写所有帧；</li>
 *   <li>心跳由一条共享平台线程调度，每流只是一个 {@link ScheduledFuture}。</li>
 * </ul>
 *
 * <p>三个必须守住的顺序：
 * <ol>
 *   <li>{@code started} 必为首帧；</li>
 *   <li>{@code done} 必为末帧，正常/拒答/错误都发；</li>
 *   <li>先 drain 再 {@code complete()}，否则尾帧会被截断。</li>
 * </ol>
 *
 * <p>断连：写失败 → 置 closed → cancel gRPC（SSE-4），driver 被唤醒后照常收尾落库
 * （status=ERROR），不会留下永远 PENDING 的行。
 */
@Component
public class SseStreamBridge {

    private static final Logger log = LoggerFactory.getLogger(SseStreamBridge.class);
    private static final int MAX_ERROR_MESSAGE_LEN = 500;

    private final ChatStreamer chatStreamer;
    private final ChatService chatService;
    private final ExecutorService sseExecutor;
    private final ScheduledExecutorService heartbeatScheduler;
    private final SseBridgeSettings settings;

    public SseStreamBridge(
            ChatStreamer chatStreamer,
            ChatService chatService,
            ExecutorService sseExecutor,
            ScheduledExecutorService heartbeatScheduler,
            SseBridgeSettings settings) {
        this.chatStreamer = chatStreamer;
        this.chatService = chatService;
        this.sseExecutor = sseExecutor;
        this.heartbeatScheduler = heartbeatScheduler;
        this.settings = settings;
    }

    public SseEmitter start(ChatContext ctx) {
        return start(ctx, null);
    }

    /**
     * 包级重载：测试注入记录型 {@link SseSink}，不依赖 Servlet 容器。
     * 生产入口只传 null，使用真实的 {@link EmitterSseSink}。
     */
    SseEmitter start(ChatContext ctx, SseSink customSink) {
        SseEmitter emitter = new SseEmitter(settings.sseTimeoutMs());
        AtomicBoolean closed = new AtomicBoolean(false);
        AtomicBoolean timedOut = new AtomicBoolean(false);
        AtomicBoolean finished = new AtomicBoolean(false);
        AtomicBoolean doneSent = new AtomicBoolean(false);
        CountDownLatch terminal = new CountDownLatch(1);
        AtomicReference<RagChatCall> callRef = new AtomicReference<>();

        SseSink sink = customSink != null ? customSink : new EmitterSseSink(emitter);

        // 写失败（客户端断开）时只 cancel 一次，并唤醒 driver，避免等到超时。
        SseSender sender = new SseSender(sink, () -> {
            closed.set(true);
            cancel(callRef, "client disconnected");
            terminal.countDown();
        });

        emitter.onTimeout(() -> {
            timedOut.set(true);
            closed.set(true);
            terminal.countDown();
            cancel(callRef, "sse timeout");
        });
        emitter.onError(exc -> {
            closed.set(true);
            terminal.countDown();
            cancel(callRef, "sse error");
        });
        emitter.onCompletion(() -> closed.set(true));

        if (ctx.isReplay()) {
            sseExecutor.execute(() -> replay(ctx, sender));
            return emitter;
        }

        sender.send("started", new ChatSseEvents.Started(
                String.valueOf(ctx.assistantMessageId()), ctx.traceId(),
                String.valueOf(ctx.sessionId()), ctx.quota()));

        ScheduledFuture<?> heartbeat = heartbeatScheduler.scheduleAtFixedRate(() -> {
            if (closed.get() || finished.get()) {
                return;
            }
            // 入队时再判一次 finished：保证 done 之后不可能再出现 ping。
            sender.send("ping", new ChatSseEvents.Ping(System.currentTimeMillis()),
                    () -> !finished.get());
        }, settings.heartbeatMs(), settings.heartbeatMs(), TimeUnit.MILLISECONDS);

        sseExecutor.execute(() -> runStream(ctx, sender, closed, finished, doneSent,
                terminal, callRef, heartbeat, timedOut));
        return emitter;
    }

    // ------------------------------------------------------------------ driver

    private void runStream(ChatContext ctx, SseSender sender, AtomicBoolean closed,
                           AtomicBoolean finished, AtomicBoolean doneSent,
                           CountDownLatch terminal, AtomicReference<RagChatCall> callRef,
                           ScheduledFuture<?> heartbeat, AtomicBoolean timedOut) {

        StringBuilder answer = new StringBuilder();
        List<Citation> citations = new ArrayList<>();
        RefusalInfo[] refusal = new RefusalInfo[1];
        ErrorInfo[] error = new ErrorInfo[1];
        long startedAtMs = System.currentTimeMillis();
        long[] firstContentMs = {-1L};
        long[] lastEmitMs = {0L};

        Runnable emitDone = () -> {
            // 先停心跳再入队 done；配合 sender 的 permit 二次判定，done 必为末帧。
            finished.set(true);
            heartbeat.cancel(false);
            if (closed.get() || !doneSent.compareAndSet(false, true)) {
                return;
            }
            sender.send("done", new ChatSseEvents.Done(
                    String.valueOf(ctx.assistantMessageId()),
                    ctx.reviewRequired() ? 0 : answer.length(), ctx.reviewRequired() ? 0 : citations.size()));
        };

        try {
            StreamObserver<ChatChunk> observer = new StreamObserver<>() {
                @Override
                public void onNext(ChatChunk chunk) {
                    if (closed.get()) {
                        return;
                    }
                    long emitted = chunk.getEmittedAtMs();
                    switch (chunk.getEventType()) {
                        case CHAT_EVENT_CONTENT -> {
                            answer.append(chunk.getContent());
                            if (firstContentMs[0] < 0) {
                                firstContentMs[0] = emitted > 0
                                        ? Math.max(0L, emitted - startedAtMs)
                                        : System.currentTimeMillis() - startedAtMs;
                                log.info("首块到达 first_chunk_ms={} trace_id={}",
                                        firstContentMs[0], ctx.traceId());
                            }
                        }
                        case CHAT_EVENT_CITATION -> citations.addAll(chunk.getCitationsList());
                        case CHAT_EVENT_REFUSAL -> refusal[0] = chunk.getRefusal();
                        case CHAT_EVENT_ERROR -> error[0] = chunk.getError();
                        default -> {
                            // FINISHED/UNSPECIFIED：done 必须等 onCompleted 后再发。
                        }
                    }
                    if (emitted > 0 && lastEmitMs[0] > 0) {
                        log.debug("帧间隔 frame_gap_ms={} trace_id={}",
                                emitted - lastEmitMs[0], ctx.traceId());
                    }
                    if (emitted > 0) {
                        lastEmitMs[0] = emitted;
                    }
                    // 在映射前截断正文和引用，含同一流稍后转为拒答或失败的情形。
                    if (ctx.reviewRequired()) {
                        switch (chunk.getEventType()) {
                            case CHAT_EVENT_REFUSAL, CHAT_EVENT_ERROR -> { /* 仅保留系统终态 */ }
                            default -> { return; }
                        }
                    }
                    ChatEventMapper.map(chunk)
                            .ifPresent(frame -> sender.send(frame.event(), frame.data()));
                }

                @Override
                public void onError(Throwable throwable) {
                    if (closed.get()) {
                        // 客户端已断：只需唤醒 driver 收尾，不能再写帧。
                        terminal.countDown();
                        return;
                    }
                    if (error[0] == null) {
                        error[0] = transportErrorInfo(throwable);
                    }
                    // ★ 必须先入队 error 再 countDown：driver 被唤醒后会立刻发 done
                    // 并 drain/complete，顺序反了 error 帧要么落在 done 之后，要么
                    // 在 sender 已 shutdown 时被丢弃（真机自测踩到）。
                    SseFrame frame = transportErrorFrame(throwable);
                    sender.send(frame.event(), frame.data());
                    log.warn("Chat 流异常 trace_id={} grpc={} code={}",
                            ctx.traceId(), Status.fromThrowable(throwable).getCode(),
                            ErrorCodes.fromThrowable(throwable));
                    terminal.countDown();
                }

                @Override
                public void onCompleted() {
                    terminal.countDown();
                }
            };

            RagChatCall call = chatStreamer.stream(ctx.grpcRequest(), observer);
            callRef.set(call);
            if (closed.get()) {
                // started 发出后、gRPC 发起前客户端就断了：别让模型白跑。
                call.cancel("client disconnected before stream");
            }

            boolean terminated = terminal.await(settings.awaitMs(), TimeUnit.MILLISECONDS);
            if (!terminated) {
                log.warn("等待 Chat 流终止超时 trace_id={}", ctx.traceId());
                if (error[0] == null) {
                    error[0] = transportErrorInfo(Status.DEADLINE_EXCEEDED
                            .withDescription("等待 RAG 流终止超时").asRuntimeException());
                }
                if (!closed.get()) {
                    sender.send("error", new ChatSseEvents.ErrorEvent(
                            "RAG_TIMEOUT", "等待 RAG 流终止超时"));
                }
                call.cancel("stream wait timeout");
            }
        } catch (InterruptedException exc) {
            Thread.currentThread().interrupt();
            failAndDone(sender, error, emitDone, "RAG_ERROR", "SSE 处理被中断");
        } catch (RuntimeException exc) {
            log.error("SSE driver 异常 trace_id={}", ctx.traceId(), exc);
            failAndDone(sender, error, emitDone, "RAG_ERROR", "RAG 调用失败");
        } finally {
            finished.set(true);
            heartbeat.cancel(false);
            // 客户端中途断开且没有任何业务终态时，必须落 ERROR：
            // 否则会留下一条 content 为空、status=OK 的“成功”记录，P10 的日志会失真。
            if (closed.get() && error[0] == null && refusal[0] == null) {
                error[0] = ErrorInfo.newBuilder()
                        .setCode(timedOut.get() ? "SSE_TIMEOUT" : "CLIENT_DISCONNECTED")
                        .setMessage(timedOut.get() ? "SSE 响应超时" : "客户端在流结束前断开")
                        .build();
            }
            // 在 HTTP 流结束前提交退次，客户端读到 EOF 后即可查询最新额度。
            boolean submitting = ctx.reviewRequired() && refusal[0] == null && error[0] == null;
            try {
                chatService.finish(ctx, new ChatOutcome(answer.toString(), citations, refusal[0], error[0]));
                if (submitting && !closed.get()) sendPending(ctx, sender);
            } catch (RuntimeException failure) {
                log.error("审核提交失败 message_id={}", ctx.assistantMessageId(), failure);
                String message = "未能提交审核，请刷新确认后重试";
                var failed = ErrorInfo.newBuilder().setCode("REVIEW_FAILED").setMessage(message).build();
                chatService.finish(ctx, new ChatOutcome("", List.of(), null, failed));
                if (!closed.get()) sender.send("error", new ChatSseEvents.ErrorEvent("REVIEW_FAILED", message));
            }
            emitDone.run();
            sender.awaitDrainThenComplete();
            RagChatCall call = callRef.get();
            if (call != null) {
                try {
                    // close() 带取消语义，只能在流进入终态之后调用。
                    call.close();
                } catch (RuntimeException ignore) {
                    // 已关闭/已取消：无需再处理。
                }
            }
        }
    }

    private static void sendPending(ChatContext ctx, SseSender sender) {
        sender.send("review_pending", new ChatSseEvents.ReviewPending(String.valueOf(ctx.assistantMessageId())));
    }

    private void failAndDone(SseSender sender, ErrorInfo[] error,
                             Runnable emitDone, String code, String message) {
        if (error[0] == null) {
            error[0] = transportErrorInfo(Status.INTERNAL
                    .withDescription(message).asRuntimeException());
        }
        if (!sender.isClosed()) {
            sender.send("error", new ChatSseEvents.ErrorEvent(code, message));
        }
        emitDone.run();
    }

    // ------------------------------------------------------------------ replay

    /** 同 trace 已终态：不调 gRPC、不写库，直接把库里的结果翻译成帧。 */
    private void replay(ChatContext ctx, SseSender sender) {
        try {
            ReplayData data = ctx.replay();
            sender.send("started", new ChatSseEvents.Started(
                    String.valueOf(ctx.assistantMessageId()), ctx.traceId(),
                    String.valueOf(ctx.sessionId()), ctx.quota()));

            if (data.status() == ChatMessageStatus.REVIEWING) {
                sendPending(ctx, sender);
                sender.send("done", new ChatSseEvents.Done(String.valueOf(ctx.assistantMessageId()), 0, 0));
            } else if (data.status() == ChatMessageStatus.OK) {
                if (!data.content().isEmpty()) {
                    sender.send("content", new ChatSseEvents.Content(data.content(), 1));
                }
                sender.send("citation", new ChatSseEvents.Citation(data.citations()));
                sender.send("done", new ChatSseEvents.Done(
                        String.valueOf(ctx.assistantMessageId()),
                        data.content().length(), data.citations().size()));
            } else if (data.status() == ChatMessageStatus.REFUSED) {
                sender.send("refusal", new ChatSseEvents.Refusal(
                        data.refusalReason(), data.content()));
                sender.send("done", new ChatSseEvents.Done(
                        String.valueOf(ctx.assistantMessageId()), 0, 0));
            }
        } catch (RuntimeException exc) {
            log.warn("重复 trace 回放失败 trace_id={}", ctx.traceId(), exc);
        } finally {
            sender.awaitDrainThenComplete();
        }
    }

    // ------------------------------------------------------------------ 错误映射

    private static SseFrame transportErrorFrame(Throwable throwable) {
        Status status = Status.fromThrowable(throwable);
        return new SseFrame("error", new ChatSseEvents.ErrorEvent(
                transportCode(status), transportMessage(status)));
    }

    private static ErrorInfo transportErrorInfo(Throwable throwable) {
        Status status = Status.fromThrowable(throwable);
        return ErrorInfo.newBuilder()
                .setCode(transportCode(status))
                .setMessage(transportMessage(status))
                .setRetryable(status.getCode() == Status.Code.UNAVAILABLE)
                .build();
    }

    private static String transportCode(Status status) {
        return switch (status.getCode()) {
            case UNAVAILABLE -> "RAG_UNAVAILABLE";
            case RESOURCE_EXHAUSTED -> ErrorCodes.fromGrpcStatus(status) == ErrorCodes.RAG_UNAVAILABLE
                    ? "RAG_UNAVAILABLE" : "RAG_ERROR";
            case DEADLINE_EXCEEDED -> "RAG_TIMEOUT";
            case UNAUTHENTICATED, PERMISSION_DENIED -> "RAG_AUTH_FAILED";
            default -> "RAG_ERROR";
        };
    }

    private static String transportMessage(Status status) {
        String description = status.getDescription();
        String message = description == null || description.isBlank()
                ? "RAG 调用失败" : description;
        return message.length() <= MAX_ERROR_MESSAGE_LEN
                ? message : message.substring(0, MAX_ERROR_MESSAGE_LEN);
    }

    private static void cancel(AtomicReference<RagChatCall> callRef, String reason) {
        RagChatCall call = callRef.get();
        if (call == null) {
            return;
        }
        try {
            call.cancel(reason);
        } catch (RuntimeException ignore) {
            // 已取消/已关闭。
        }
    }
}
