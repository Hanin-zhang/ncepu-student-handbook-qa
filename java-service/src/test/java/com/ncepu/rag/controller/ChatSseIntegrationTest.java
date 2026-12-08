package com.ncepu.rag.controller;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ncepu.rag.client.RagChatCall;
import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.grpc.ChatChunk;
import com.ncepu.rag.grpc.ChatEventType;
import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.grpc.Citation;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.security.JwtService;
import com.ncepu.rag.service.ChatContext;
import com.ncepu.rag.service.ChatException;
import com.ncepu.rag.service.ChatService;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P09 SSE 真实端口用例。
 *
 * <p>为什么必须真实端口：MockMvc 不走 Tomcat 的异步派发，测不出
 * {@code ASYNC/ERROR} 放行、{@code text/event-stream} 是否真的写出去、
 * 以及 prepare 异常会不会被内容协商成 406。
 *
 * <p>不依赖 Python：{@link RagServiceClient} 用 mock 顶替，直接驱动 observer。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.hmac.key-id=k1",
        "app.hmac.secret=dummy-secret-for-test",
        "app.jwt.secret=0123456789abcdef0123456789abcdef",
        "app.rag.host=127.0.0.1",
        "app.rag.tls.ca-path=src/test/resources/tls/test-ca.crt",
        "app.cors.allowed-origins=http://localhost:5173",
        "app.sse.timeout-ms=5000",
        // 本用例不碰数据库：指向一个必然拒绝连接的端口，避免启动清理线程误连本机库。
        "JAVA_DB_URL=jdbc:mysql://127.0.0.1:1/student_rag?connectTimeout=200&socketTimeout=200&useSSL=false",
        "JAVA_DB_USER=none",
        "JAVA_DB_PASSWORD=none"
})
class ChatSseIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private ChatService chatService;

    @MockitoBean
    private RagServiceClient ragServiceClient;

    @Test
    @DisplayName("e2e_chat_stream：真实端口收到 started/content×2/citation/done，且触发收尾落库")
    void streamsFramesOverRealPort() throws Exception {
        ChatContext ctx = context();
        when(chatService.prepare(any(), any(), any())).thenReturn(ctx);
        when(ragServiceClient.stream(any(), any())).thenAnswer(invocation -> {
            StreamObserver<ChatChunk> observer = invocation.getArgument(1);
            observer.onNext(content("答", 1));
            observer.onNext(content("案", 2));
            observer.onNext(citation());
            observer.onNext(finished(4));
            observer.onCompleted();
            return new FakeCall();
        });

        HttpResponse<String> response = post(token(), "{\"sessionId\":\"7\",\"question\":\"q\"}",
                "text/event-stream", "trace-it");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElse(""))
                .startsWith("text/event-stream");
        String body = response.body();
        assertThat(count(body, "event:started")).isEqualTo(1);
        assertThat(count(body, "event:content")).isEqualTo(2);
        assertThat(count(body, "event:citation")).isEqualTo(1);
        assertThat(count(body, "event:done")).isEqualTo(1);
        assertThat(body.indexOf("event:started")).isLessThan(body.indexOf("event:content"));
        assertThat(body.lastIndexOf("event:done"))
                .isGreaterThan(body.lastIndexOf("event:citation"));

        verify(chatService, timeout(3000)).finish(eq(ctx), any());
    }

    @Test
    @DisplayName("prepare 失败：即使 Accept 只有 text/event-stream 也返回 JSON 404，而不是 406")
    void prepareErrorIsJsonNot406() throws Exception {
        when(chatService.prepare(any(), any(), any()))
                .thenThrow(new ChatException(1004, "会话不存在"));

        HttpResponse<String> response = post(token(), "{\"sessionId\":\"7\",\"question\":\"q\"}",
                "text/event-stream", "trace-err");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.headers().firstValue("Content-Type").orElse(""))
                .contains("application/json");
        assertThat(response.body()).contains("\"code\":1004");
        assertThat(response.body()).contains("trace-err");
    }

    @Test
    @DisplayName("test_chat_runs_on_virtual_thread：请求线程是虚拟线程")
    void requestThreadIsVirtual() throws Exception {
        when(chatService.prepare(any(), any(), any())).thenReturn(context());
        when(ragServiceClient.stream(any(), any())).thenAnswer(invocation -> {
            StreamObserver<ChatChunk> observer = invocation.getArgument(1);
            observer.onCompleted();
            return new FakeCall();
        });

        Logger logger = (Logger) LoggerFactory.getLogger(ChatController.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            post(token(), "{\"sessionId\":\"7\",\"question\":\"q\"}",
                    "text/event-stream", "trace-virtual");
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list)
                .anySatisfy(event -> assertThat(event.getFormattedMessage())
                        .contains("virtual=true"));
    }

    // ---------------------------------------------------------------- helpers

    private HttpResponse<String> post(String token, String body, String accept,
                                      String traceId) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(java.time.Duration.ofSeconds(5))
                .build();
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/chat"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", accept)
                .header("X-Trace-Id", traceId)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(java.time.Duration.ofSeconds(10))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String token() {
        return jwtService.issue(new AuthUser(1L, "u1", "u1", List.of("STUDENT")));
    }

    private ChatContext context() {
        return new ChatContext(1L, 7L, 9L, "trace-it", "q", null,
                ChatRequest.newBuilder().setQuestion("q").build(),
                System.nanoTime(), null);
    }

    private static int count(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static ChatChunk content(String text, int seq) {
        return ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_CONTENT)
                .setContent(text)
                .setSeq(seq)
                .setEmittedAtMs(System.currentTimeMillis())
                .build();
    }

    private static ChatChunk citation() {
        return ChatChunk.newBuilder()
                .setEventType(ChatEventType.CHAT_EVENT_CITATION)
                .addCitations(Citation.newBuilder()
                        .setDocId("doc-1")
                        .setSectionPath("A > B")
                        .setRank(1)
                        .setScore(0.9f)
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

    private static final class FakeCall implements RagChatCall {
        @Override
        public void cancel(String reason) {
            // no-op
        }

        @Override
        public void close() {
            // no-op
        }
    }
}
