package com.ncepu.rag.client;

import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.grpc.ChatChunk;
import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.grpc.RagServiceGrpc;
import io.grpc.ClientCall;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P05 链路治理：Java → Python 的 trace 必须走 gRPC metadata，且字符集在入口收敛。
 *
 * <p>头名写错时 gRPC 不报错，只会让 Python 拦截器另生成一个号；非 ASCII 更隐蔽——
 * ASCII marshaller 会静默替换成 '?'。两种情况都会造成「同一请求两个 trace」。
 */
class TraceHeadersTest {

    private static final Metadata.Key<String> KEY =
            Metadata.Key.of("x-request-id", Metadata.ASCII_STRING_MARSHALLER);

    @Test
    @SuppressWarnings("unchecked")
    void onlyMemoryEnabledChatSendsGatewayToken() {
        var channel = mock(ManagedChannel.class);
        ClientCall<ChatRequest, ChatChunk> call = mock(ClientCall.class);
        when(channel.newCall(eq(RagServiceGrpc.getChatMethod()), any())).thenReturn(call);
        var props = mock(AppProperties.class, RETURNS_DEEP_STUBS);
        when(props.rag().timeouts().chatMs()).thenReturn(10_000L);
        String token = "test-only-memory-gateway-token-32-chars";
        var client = new RagServiceClient(channel, props, token);
        StreamObserver<ChatChunk> observer = mock(StreamObserver.class);
        var memoryKey = Metadata.Key.of("x-memory-gateway-token", Metadata.ASCII_STRING_MARSHALLER);

        var enabled = ChatRequest.newBuilder().setTraceId("trace-memory").setMemoryEnabled(true).build();
        client.stream(enabled, observer).close();
        client.stream(ChatRequest.getDefaultInstance(), observer).close();
        var unconfigured = new RagServiceClient(channel, props, "");
        unconfigured.stream(enabled, observer).close();

        var headers = ArgumentCaptor.forClass(Metadata.class);
        verify(call, times(3)).start(any(), headers.capture());
        assertThat(headers.getAllValues().get(0).get(KEY)).isEqualTo("trace-memory");
        assertThat(headers.getAllValues().get(0).get(memoryKey)).isEqualTo(token);
        assertThat(headers.getAllValues().get(1).get(memoryKey)).isNull();
        assertThat(headers.getAllValues().get(2).get(memoryKey)).isNull();
    }

    @Test
    @DisplayName("trace 走 x-request-id，与 03 §5.1 / P13 HMAC 的契约名一致")
    void usesContractHeaderName() {
        Metadata headers = RagServiceClient.traceHeaders("trace-A");

        assertThat(headers).isNotNull();
        assertThat(headers.get(KEY)).isEqualTo("trace-A");
    }

    @Test
    @DisplayName("空 trace 不挂头，交给 Python 侧兜底生成")
    void blankTraceIsNotAttached() {
        assertThat(RagServiceClient.traceHeaders(null)).isNull();
        assertThat(RagServiceClient.traceHeaders("")).isNull();
        assertThat(RagServiceClient.traceHeaders("   ")).isNull();
    }

    @Test
    @DisplayName("非 ASCII 不挂头：ASCII marshaller 会静默替换成 '?'")
    void nonAsciiTraceIsRejected() {
        assertThat(RagServiceClient.traceHeaders("中文")).isNull();
        assertThat(RagServiceClient.traceHeaders("café")).isNull();
        assertThat(RagServiceClient.traceHeaders("a b")).isNull();
    }

    @Test
    @DisplayName("Chat 的非法 trace 发送前换掉，保证 metadata 与消息体同值")
    void normalizesChatTrace() {
        ChatRequest valid = ChatRequest.newBuilder().setTraceId("trace-1").build();
        assertThat(RagServiceClient.withValidChatTrace(valid)).isSameAs(valid);

        ChatRequest blank = ChatRequest.newBuilder().build();
        assertThat(RagServiceClient.withValidChatTrace(blank)).isSameAs(blank);

        ChatRequest invalid = ChatRequest.newBuilder().setTraceId("中文").build();
        ChatRequest fixed = RagServiceClient.withValidChatTrace(invalid);

        assertThat(fixed).isNotSameAs(invalid);
        assertThat(TraceId.isValid(fixed.getTraceId())).isTrue();
        assertThat(fixed.getTraceId()).hasSize(32);
    }
}
