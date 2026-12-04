package com.ncepu.rag.client;

import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.grpc.ChatRequest;
import io.grpc.Metadata;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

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
