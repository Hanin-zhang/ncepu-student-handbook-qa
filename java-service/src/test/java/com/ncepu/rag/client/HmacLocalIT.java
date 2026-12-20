package com.ncepu.rag.client;

import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.grpc.ChatChunk;
import com.ncepu.rag.grpc.HealthRequest;
import com.ncepu.rag.grpc.RagServiceGrpc;
import io.grpc.stub.StreamObserver;
import com.ncepu.rag.grpc.DeleteDocumentRequest;
import com.ncepu.rag.grpc.DocumentMeta;
import com.ncepu.rag.grpc.RetrievalOptions;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.ByteArrayInputStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 由 scripts/verify_p16.py 启动独立 TLS 测试服务，不需要 MySQL 或云端 API。 */
@EnabledIfEnvironmentVariable(named = "P16_TEST_PORT", matches = "[0-9]+")
class HmacLocalIT {
    private AppProperties properties(String secret) {
        var props = mock(AppProperties.class);
        var tls = new AppProperties.Rag.Tls(true, System.getenv("P16_TEST_CA"), "");
        var timeouts = new AppProperties.Rag.Timeouts(10000, 10000, 5000);
        when(props.rag()).thenReturn(new AppProperties.Rag("127.0.0.1",
                Integer.parseInt(System.getenv("P16_TEST_PORT")), tls, timeouts));
        when(props.hmac()).thenReturn(new AppProperties.Hmac("k1", secret, 60));
        return props;
    }

    @Test
    void signedCallsOverTls() throws Exception {
        var props = properties(System.getenv("HMAC_SECRET"));
        ManagedChannel channel = new GrpcClientConfig().ragManagedChannel(props);
        try {
            var client = new RagServiceClient(channel, props, "");
            assertThat(client.health(null, true).getTraceId()).hasSize(32);
            String text = "# 学生手册\n\n## 转专业\n\n第五条 转专业须按学院通知申请。\n";
            byte[] data = text.getBytes(UTF_8);
            var meta = DocumentMeta.newBuilder().setTitle("学生手册").setPermission("ALL")
                    .setSource("fixture").setVersion("v1").setSizeBytes(data.length).build();
            var spec = new RagServiceClient.IngestSpec("p16-demo", "handbook.md", meta,
                    HmacSigner.sha256(text), "trace-upload", 17);
            var result = client.ingestDocument(spec, () -> new ByteArrayInputStream(data), null);
            assertThat(result.getSuccess()).as(result.getMessage()).isTrue();
            assertThat(result.getChunkCount()).isPositive();
            for (int i = 0; i < 200; i++) {
                var req = ChatRequest.newBuilder().setTraceId("p16-" + i).setQuestion("转专业条件是什么？")
                        .setUserId("8").setSessionId("9").addUserRoles("STUDENT")
                        .setRetrieval(RetrievalOptions.newBuilder().setTopK(3).setScoreThreshold(0.1f))
                        .build();
                var frames = client.chat(req);
                boolean finished = false;
                int citations = 0;
                while (frames.hasNext()) {
                    var frame = frames.next();
                    assertThat(frame.getTraceId()).isEqualTo(req.getTraceId());
                    assertThat(frame.hasError()).isFalse();
                    finished = frame.getFinished();
                    citations += frame.getCitationsCount();
                }
                assertThat(finished).isTrue();
                assertThat(citations).isPositive();
            }
            // SSE 转发实际使用的是可取消异步入口。
            CompletableFuture<ChatChunk> done = new CompletableFuture<>();
            var asyncRequest = ChatRequest.newBuilder().setQuestion("转专业条件是什么？").build();
            try (var call = client.stream(asyncRequest, new StreamObserver<>() {
                private ChatChunk last;
                public void onNext(ChatChunk chunk) { last = chunk; }
                public void onError(Throwable error) { done.completeExceptionally(error); }
                public void onCompleted() { done.complete(last); }
            })) {
                var last = done.get(10, TimeUnit.SECONDS);
                assertThat(last.getFinished()).isTrue();
                assertThat(last.getTraceId()).hasSize(32);
            }
            var deletion = DeleteDocumentRequest.newBuilder().setDocumentId("p16-demo").setOperatorId("8").build();
            var removed = client.deleteDocument(deletion);
            assertThat(removed.getSuccess()).isTrue();
            assertThat(removed.getAffectedChunks()).isEqualTo(result.getChunkCount());
            var repeated = client.deleteDocument(deletion);
            assertThat(repeated.getSuccess()).isTrue();
            assertThat(repeated.getAffectedChunks()).isZero();
            var after = client.chat(asyncRequest);
            boolean finishedAfterDelete = false;
            while (after.hasNext()) {
                var frame = after.next();
                assertThat(frame.hasError()).isFalse();
                assertThat(frame.getCitationsCount()).isZero();
                finishedAfterDelete = frame.getFinished();
            }
            assertThat(finishedAfterDelete).isTrue();
        } finally {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void missingSignatureRejectedOverTls() throws Exception {
        var props = properties("unused");
        var tls = io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts.forClient()
                .trustManager(new java.io.File(props.rag().tls().caPath())).build();
        var channel = io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder
                .forAddress(props.rag().host(), props.rag().port()).sslContext(tls).build();
        try {
            var stub = RagServiceGrpc.newBlockingStub(channel).withDeadlineAfter(5, TimeUnit.SECONDS);
            var error = assertThrows(StatusRuntimeException.class,
                    () -> stub.healthCheck(HealthRequest.getDefaultInstance()));
            assertThat(error.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED);
            assertThat(ErrorCodes.fromThrowable(error)).isEqualTo(3004);
        } finally {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void badKeyMapsTo3004() throws Exception {
        var props = properties("wrong-test-key");
        var channel = new GrpcClientConfig().ragManagedChannel(props);
        try {
            var client = new RagServiceClient(channel, props, "");
            var error = assertThrows(StatusRuntimeException.class, () -> client.health("wrong-key"));
            assertThat(ErrorCodes.fromThrowable(error)).isEqualTo(3004);
        } finally {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}
