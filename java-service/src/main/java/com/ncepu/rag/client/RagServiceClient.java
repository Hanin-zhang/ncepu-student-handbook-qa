package com.ncepu.rag.client;

import com.google.protobuf.ByteString;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.grpc.ChatChunk;
import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.grpc.DeleteDocumentRequest;
import com.ncepu.rag.grpc.OperationResult;
import com.ncepu.rag.grpc.DocumentChunk;
import com.ncepu.rag.grpc.DocumentMeta;
import com.ncepu.rag.grpc.HealthRequest;
import com.ncepu.rag.grpc.HealthResponse;
import com.ncepu.rag.grpc.IngestResult;
import com.ncepu.rag.grpc.RagServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.Context;
import io.grpc.stub.AbstractStub;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.StreamObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * rag-service 客户端门面（P02：HealthCheck + Chat；P05：IngestDocument）。
 *
 * <p>为什么包一层而不是让业务直接拿 Stub：deadline 必须统一设置。
 * gRPC 不设 deadline 时，对端进程卡死会让调用线程无限期挂住——P09 的 SSE 转发
 * 一旦挂住就是「无限 loading」。把 deadline 收在门面里，业务代码不可能忘。
 *
 * <p>P05 的 {@link #ingestDocument} 用**异步 Stub + 闩锁**实现同步语义：
 * Client Streaming 没有 blocking 版本，而上传接口本身要求「推完所有块、拿到结果
 * 才返回 HTTP」，所以在这个门面里把异步流收敛成一个同步方法，业务层不必碰
 * StreamObserver。
 */
@Component
public class RagServiceClient implements ChatStreamer {

    private static final Logger log = LoggerFactory.getLogger(RagServiceClient.class);

    /**
     * gRPC metadata 里的追踪号头，与 03 §5.1 / P13 HMAC 的 {@code x-request-id} 同名。
     *
     * <p>消息体里的 {@code trace_id} 是业务字段，metadata 才是传输层的关联键：
     * Python 在收到消息（上传为首帧）时校验 trace 与已签名的请求头一致。
     * 两处都由同一个变量派生，见 {@link #withTrace}。
     */
    static final Metadata.Key<String> TRACE_HEADER =
            Metadata.Key.of("x-request-id", Metadata.ASCII_STRING_MARSHALLER);
    static final Metadata.Key<String> MEMORY_GATEWAY_HEADER =
            Metadata.Key.of("x-memory-gateway-token", Metadata.ASCII_STRING_MARSHALLER);

    private final RagServiceGrpc.RagServiceBlockingStub blockingStub;
    private final RagServiceGrpc.RagServiceStub asyncStub;
    private final long unaryTimeoutMs;
    private final long chatTimeoutMs;
    private final long ingestTimeoutMs;
    private final String memoryGatewayToken;

    public RagServiceClient(ManagedChannel channel, AppProperties props,
                            @Value("${MEMORY_GATEWAY_TOKEN:}") String memoryGatewayToken) {
        if (!memoryGatewayToken.isEmpty() && !memoryGatewayToken.matches("[!-~]{32,}")) {
            throw new IllegalArgumentException("MEMORY_GATEWAY_TOKEN 必须是至少 32 位的可见 ASCII 字符");
        }
        this.blockingStub = RagServiceGrpc.newBlockingStub(channel);
        this.asyncStub = RagServiceGrpc.newStub(channel);
        this.unaryTimeoutMs = props.rag().timeouts().unaryMs();
        this.chatTimeoutMs = props.rag().timeouts().chatMs();
        this.ingestTimeoutMs = props.rag().timeouts().ingestMs();
        this.memoryGatewayToken = memoryGatewayToken;
    }

    /**
     * 构造只含追踪号的 metadata。调用前应已完成归一化，非法值直接拒绝。
     *
     * <p>单独抽出来是为了让单测能直接断言头名——头名写错时 gRPC 不会报错，
     * 只会静默地让服务端另生成一个号，这正是 P05 里 trace 断链的成因。
     *
     * <p>字符集必须在这里再挡一次：{@code ASCII_STRING_MARSHALLER} 对非 ASCII
     * 是**静默替换成 '?'**，不会抛异常。正常入口（{@code DocumentService} /
     * {@link #withValidChatTrace}）已经归一化过，这里是防御未来新增的调用方。
     */
    static Metadata traceHeaders(String traceId) {
        if (!TraceId.isValid(traceId)) {
            throw new IllegalArgumentException("签名前必须归一化 trace_id");
        }
        Metadata headers = new Metadata();
        headers.put(TRACE_HEADER, traceId);
        return headers;
    }

    /**
     * 把 trace 挂到**单次调用**上；返回新 stub，不改原 stub。
     *
     * <p>不用 Channel 级拦截器读 MDC：trace 在本项目里是显式参数，从参数挂头
     * 没有隐式依赖，也便于单测。P13 的 HMAC 拦截器位于 Channel 层，会看到这里
     * 已经附好的头（per-call 拦截器在链路外层），签名不需要再推导一次。
     */
    private static <T extends AbstractStub<T>> T withTrace(T stub, String traceId) {
        return stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(traceHeaders(traceId)));
    }

    private <T extends AbstractStub<T>> T withChatHeaders(T stub, ChatRequest request) {
        stub = stub.withOption(HmacClientInterceptor.DIGEST, HmacPayloadBuilder.chat(request));
        Metadata headers = traceHeaders(request.getTraceId());
        if (request.getMemoryEnabled() && !memoryGatewayToken.isEmpty()) {
            headers.put(MEMORY_GATEWAY_HEADER, memoryGatewayToken);
        }
        return stub.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    /** 健康检查（同步，短超时）。所有 RPC 均在 Java 侧确定最终 trace。 */
    public HealthResponse health(String traceId) {
        return health(traceId, false);
    }

    /**
     * @param deep true 时请求 Python 做依赖级探测（Qdrant / LLM）。
     *             P10 阶段 Python 仍返回空依赖列表（P05 遗留，见 rag_service.py 注释）。
     */
    public HealthResponse health(String traceId, boolean deep) {
        String trace = TraceId.normalizeOrNew(traceId);
        HealthRequest req = HealthRequest.newBuilder().setDeep(deep).setTraceId(trace).build();
        return withTrace(blockingStub, trace)
                .withOption(HmacClientInterceptor.DIGEST, HmacPayloadBuilder.health(req))
                .withDeadlineAfter(unaryTimeoutMs, TimeUnit.MILLISECONDS)
                .healthCheck(req);
    }

    public com.ncepu.rag.grpc.SessionSummary summarizeSession(ChatRequest request) {
        return withChatHeaders(blockingStub, request)
                .withDeadlineAfter(chatTimeoutMs, TimeUnit.MILLISECONDS)
                .summarizeSession(request);
    }

    public byte[] preview(String id, boolean original, String trace) {
        var req = com.ncepu.rag.grpc.PreviewRequest.newBuilder().setDocumentId(id)
                .setOriginal(original).setTraceId(trace).build();
        return readPreview(req);
    }

    public String chunkText(String id, int index, String trace) {
        var req = com.ncepu.rag.grpc.PreviewRequest.newBuilder().setDocumentId(id)
                .setChunkIndex(index).setTraceId(trace).build();
        return new String(readPreview(req), java.nio.charset.StandardCharsets.UTF_8);
    }

    private byte[] readPreview(com.ncepu.rag.grpc.PreviewRequest req) {
        var parts = withTrace(blockingStub, req.getTraceId())
                .withOption(HmacClientInterceptor.DIGEST, HmacPayloadBuilder.preview(req))
                .withDeadlineAfter(unaryTimeoutMs, TimeUnit.MILLISECONDS).previewDocument(req);
        var output = new java.io.ByteArrayOutputStream();
        while (parts.hasNext()) {
            var bytes = parts.next().getData();
            if (output.size() + bytes.size() > 12 * 1024 * 1024)
                throw Status.RESOURCE_EXHAUSTED.asRuntimeException();
            output.writeBytes(bytes.toByteArray());
        }
        if (output.size() == 0) throw Status.NOT_FOUND.asRuntimeException();
        return output.toByteArray();
    }

    /** 单次带签名的删除 RPC，超时由管理员核对后手动重试。 */
    public OperationResult deleteDocument(DeleteDocumentRequest request) {
        String trace = TraceId.normalizeOrNew(request.getTraceId());
        var normalized = request.toBuilder().setTraceId(trace).build();
        return withTrace(blockingStub, trace)
                .withOption(HmacClientInterceptor.DIGEST, HmacPayloadBuilder.delete(normalized))
                .withDeadlineAfter(unaryTimeoutMs, TimeUnit.MILLISECONDS)
                .deleteDocument(normalized);
    }

    /**
     * 同步遍历 Chat 的流式返回。P02 的冒烟与集成测试用它；
     * P09 的 SSE 转发会用下面的异步版本，避免占用调用线程。
     */
    public Iterator<ChatChunk> chat(ChatRequest request) {
        ChatRequest normalized = withValidChatTrace(request);
        return withChatHeaders(blockingStub, normalized)
                .withDeadlineAfter(chatTimeoutMs, TimeUnit.MILLISECONDS)
                .chat(normalized);
    }

    /** 异步流式调用：返回即开始接收，帧通过 observer 回调。 */
    public void chatAsync(ChatRequest request, StreamObserver<ChatChunk> observer) {
        ChatRequest normalized = withValidChatTrace(request);
        withChatHeaders(asyncStub, normalized)
                .withDeadlineAfter(chatTimeoutMs, TimeUnit.MILLISECONDS)
                .chat(normalized, observer);
    }

    /**
     * 可取消的异步流（P09，SSE-4）。
     *
     * <p>用 {@link Context.CancellableContext} 保留取消能力。trace 和
     * HMAC 摘要通过 stub 按调用注入，签名由 Channel 统一完成。
     * 取消子 Context 会连带取消在其中发起的 RPC。
     *
     * <p><b>close() 也带取消语义</b>（等价于 {@code cancel(null)}），所以调用方只能在
     * 流终态之后 close；提前 close 等于自己取消调用。
     */
    @Override
    public RagChatCall stream(ChatRequest request, StreamObserver<ChatChunk> observer) {
        ChatRequest normalized = withValidChatTrace(request);
        Context.CancellableContext callContext = Context.current().withCancellation();
        AtomicBoolean closed = new AtomicBoolean(false);

        try {
            callContext.run(() -> withChatHeaders(asyncStub, normalized)
                    .withDeadlineAfter(chatTimeoutMs, TimeUnit.MILLISECONDS)
                    .chat(normalized, observer));
        } catch (RuntimeException exc) {
            // 同步失败也必须释放 Context，避免监听器泄漏。
            callContext.close();
            throw exc;
        }

        return new RagChatCall() {
            @Override
            public void cancel(String reason) {
                callContext.cancel(new CancellationException(
                        reason == null || reason.isBlank() ? "chat cancelled" : reason));
            }

            @Override
            public void close() {
                if (closed.compareAndSet(false, true)) {
                    callContext.close();
                }
            }
        };
    }

    /**
     * Chat 的 trace 在消息体里。非法值会让「metadata 挂的号」和「业务字段的号」分叉，
     * 所以空值和非法值一律在签名前换成新号。
     */
    static ChatRequest withValidChatTrace(ChatRequest request) {
        String traceId = request.getTraceId();
        if (TraceId.isValid(traceId)) {
            return request;
        }
        String replacement = TraceId.newId();
        log.warn("ChatRequest.trace_id 不符合 {}，已改用 {}", TraceId.PATTERN, replacement);
        return request.toBuilder().setTraceId(replacement).build();
    }

    // ------------------------------------------------------------------ 入库

    /**
     * 一次 IngestDocument 调用的入参。
     *
     * @param documentId 业务主键（Java 生成的 UUID），同时是 Python 落盘目录名
     * @param fileName   原始文件名，Python 据此选解析器并校验扩展名
     * @param meta       文档元数据，只在首帧携带
     * @param sha256     整文件摘要（十六进制小写），在签名头和最后一块中各发送一次
     * @param traceId    全链路追踪号，可空
     * @param chunkBytes 单块大小，来自 {@code UPLOAD_CHUNK_BYTES}
     */
    public record IngestSpec(
            String documentId,
            String fileName,
            DocumentMeta meta,
            String sha256,
            String traceId,
            long chunkBytes) {
    }

    /**
     * 可重复打开的上传文件流。
     *
     * <p>不能用 {@code Supplier<InputStream>}：{@code MultipartFile.getInputStream()}
     * 声明了 {@code IOException}，而 {@link java.util.function.Supplier#get()} 不允许受检异常，
     * 方法引用会在编译期报「Unhandled exception type IOException」。
     */
    @FunctionalInterface
    public interface InputStreamSupplier {
        InputStream get() throws IOException;
    }

    /**
     * 分块流式上传并等待 Python 的最终结果（同步语义）。
     *
     * <p>调用方负责提供**可重复打开**的文件流：Java 侧要先跑一遍算 SHA-256，
     * 再跑一遍分块发送（03 §3.9.7），两次都要从文件开头读。
     *
     * @param onAllChunksSent 最后一块发出后的回调（DocumentService 用它把状态切到
     *                        PROCESSING）。回调异常只记日志，不影响上传本身。
     * @throws StatusRuntimeException 服务端以 gRPC 错误结束（如摘要不符）
     */
    public IngestResult ingestDocument(
            IngestSpec spec,
            InputStreamSupplier streamSupplier,
            Runnable onAllChunksSent) {

        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<IngestResult> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        String trace = TraceId.normalizeOrNew(spec.traceId());
        Metadata headers = traceHeaders(trace);
        headers.put(Metadata.Key.of("x-file-sha256", Metadata.ASCII_STRING_MARSHALLER), spec.sha256());
        StreamObserver<DocumentChunk> requests = asyncStub
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                .withOption(HmacClientInterceptor.DIGEST, HmacPayloadBuilder.ingest(spec))
                .withDeadlineAfter(ingestTimeoutMs, TimeUnit.MILLISECONDS)
                .ingestDocument(new StreamObserver<>() {
                    @Override
                    public void onNext(IngestResult value) {
                        result.set(value);
                    }

                    @Override
                    public void onError(Throwable throwable) {
                        failure.set(throwable);
                        done.countDown();
                    }

                    @Override
                    public void onCompleted() {
                        done.countDown();
                    }
                });

        try {
            sendChunks(spec, trace, streamSupplier, requests);
            if (onAllChunksSent != null) {
                try {
                    onAllChunksSent.run();
                } catch (RuntimeException exc) {
                    // 状态位更新失败不应把一次已经传完的上传判死；最终状态会再写一次。
                    log.warn("更新 PROCESSING 状态失败，继续等待入库结果：{}", exc.toString());
                }
            }
            requests.onCompleted();
        } catch (IOException exc) {
            requests.onError(Status.INTERNAL
                    .withDescription("读取上传文件失败：" + exc.getMessage())
                    .asRuntimeException());
            throw new IllegalStateException("读取上传文件失败", exc);
        }

        try {
            boolean finished = done.await(ingestTimeoutMs + 5_000, TimeUnit.MILLISECONDS);
            if (!finished) {
                requests.onError(Status.DEADLINE_EXCEEDED
                        .withDescription("等待 IngestDocument 结果超时")
                        .asRuntimeException());
                throw new StatusRuntimeException(Status.DEADLINE_EXCEEDED
                        .withDescription("等待 IngestDocument 结果超时"));
            }
        } catch (InterruptedException exc) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 IngestDocument 结果被中断", exc);
        }

        Throwable error = failure.get();
        if (error instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (error != null) {
            throw new IllegalStateException("IngestDocument 失败", error);
        }

        IngestResult value = result.get();
        if (value == null) {
            throw new IllegalStateException("IngestDocument 未返回 IngestResult");
        }
        return value;
    }

    /**
     * 边读边发，块大小由 {@code UPLOAD_CHUNK_BYTES} 控制。
     *
     * <p>用「预读下一块」判断最后一块，而不是先读整个文件：整文件读入 {@code byte[]}
     * 是 P05 明确要避免的路径（04 P05 验收②）。内存占用 = 两个块缓冲，
     * 与文件大小无关。
     */
    private void sendChunks(
            IngestSpec spec, String trace,
            InputStreamSupplier streamSupplier,
            StreamObserver<DocumentChunk> requests) throws IOException {

        int bufferSize = (int) Math.max(1, Math.min(spec.chunkBytes(), 8L * 1024 * 1024));

        try (InputStream in = streamSupplier.get()) {
            if (in == null) {
                throw new IOException("上传文件流为空");
            }

            byte[] current = new byte[bufferSize];
            byte[] next = new byte[bufferSize];

            int currentLen = in.readNBytes(current, 0, current.length);
            int seq = 1;
            boolean firstFrame = true;

            while (true) {
                int nextLen = currentLen <= 0 ? -1 : in.readNBytes(next, 0, next.length);
                boolean last = nextLen <= 0;

                DocumentChunk.Builder builder = DocumentChunk.newBuilder()
                        .setDocumentId(spec.documentId())
                        .setFileName(spec.fileName())
                        .setContent(ByteString.copyFrom(current, 0, Math.max(currentLen, 0)))
                        .setSeq(seq++)
                        .setIsLast(last);
                builder.setTraceId(trace);
                if (firstFrame) {
                    builder.setMeta(spec.meta());
                    firstFrame = false;
                }
                if (last) {
                    builder.setSha256(spec.sha256());
                }

                requests.onNext(builder.build());

                if (last) {
                    return;
                }

                byte[] swap = current;
                current = next;
                next = swap;
                currentLen = nextLen;
            }
        }
    }
}
