package com.ncepu.rag.title;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ncepu.rag.config.TitleProperties;
import com.ncepu.rag.entity.ChatSession;
import com.ncepu.rag.mapper.ChatSessionMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** P11：标题生成三级降级、CAS 写入与熔断。 */
class TitleServiceTest {

    private HttpServer server;
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicReference<String> reply = new AtomicReference<>("{\"choices\":[{\"message\":{\"content\":\"图书馆开放时间\"}}]}");
    private final AtomicInteger status = new AtomicInteger(200);

    private ChatSessionMapper mapper;
    private TitleService service;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            hits.incrementAndGet();
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = reply.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();

        mapper = mock(ChatSessionMapper.class);
        when(mapper.update(isNull(), any())).thenReturn(1);
        var props = new TitleProperties(true,
                "http://127.0.0.1:" + server.getAddress().getPort(),
                "titler", "", 1, 10, 0, 16);
        service = new TitleService(props, mapper, new ObjectMapper());
    }

    @Test
    @DisplayName("标题请求只包含一条用户首问，系统提示词由模型服务端提供")
    void sendsOnlyOriginalQuestion() throws Exception {
        var json = new ObjectMapper();
        when(mapper.selectById(1L)).thenReturn(session("新会话", "AUTO"));
        String question = "告诉我学校有都有哪些奖学金项，以及排名多少有机会能得";
        service.generate(1L, question);

        var payload = json.readTree(requestBody.get());
        assertThat(payload.path("temperature").asDouble(-1)).isZero();
        assertThat(payload.path("max_tokens").asInt()).isEqualTo(24);
        var messages = payload.path("messages");
        assertThat(messages.size()).isOne();
        assertThat(messages.get(0).path("role").asText()).isEqualTo("user");
        assertThat(messages.get(0).path("content").asText()).isEqualTo(question);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private ChatSession session(String title, String source) {
        ChatSession s = new ChatSession();
        s.setId(1L);
        s.setUserId(7L);
        s.setTitle(title);
        s.setTitleSource(source);
        s.setDeleted(0);
        return s;
    }

    @SuppressWarnings("unchecked")
    private UpdateWrapper<ChatSession> captureWrapper() {
        ArgumentCaptor<Wrapper<ChatSession>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        return (UpdateWrapper<ChatSession>) captor.getValue();
    }

    @Test
    @DisplayName("用户手改过标题 → 直接跳过，不调模型不写库")
    void skipsUserTitle() {
        when(mapper.selectById(1L)).thenReturn(session("我的标题", "USER"));

        service.generate(1L, "转专业需要什么条件");

        assertThat(hits.get()).isZero();
        verify(mapper, never()).update(any(), any());
    }

    @Test
    @DisplayName("Level1 命中 → 不调模型，直接 CAS 写规则标题")
    void ruleHitSkipsModel() {
        when(mapper.selectById(1L)).thenReturn(session("新会话", "AUTO"));

        service.generate(1L, "请问转专业需要什么条件？");

        assertThat(hits.get()).isZero();
        assertThat(captureWrapper().getParamNameValuePairs().values()).contains("转专业条件");
    }

    @Test
    @DisplayName("Level1 未命中 → 调模型；结果合规则写模型标题")
    void llmTitleWritten() {
        when(mapper.selectById(1L)).thenReturn(session("新会话", "AUTO"));

        service.generate(1L, "今天天气怎么样");

        assertThat(hits.get()).isEqualTo(1);
        assertThat(captureWrapper().getParamNameValuePairs().values()).contains("图书馆开放时间");
    }

    @Test
    @DisplayName("模型返回空内容 → 降级为截断标题（内容本身不再审查）")
    void emptyModelOutputFallsBack() {
        reply.set("{\"choices\":[{\"message\":{\"content\":\"   \"}}]}");
        when(mapper.selectById(1L)).thenReturn(session("新会话", "AUTO"));

        service.generate(1L, "今天天气怎么样");

        assertThat(captureWrapper().getParamNameValuePairs().values())
                .contains(TitleRules.fallback("今天天气怎么样", 16));
    }

    @Test
    @DisplayName("连续失败 3 次 → 熔断，之后不再发起请求")
    void circuitBreakerOpens() {
        status.set(500);
        when(mapper.selectById(1L)).thenReturn(session("新会话", "AUTO"));

        for (int i = 0; i < 3; i++) {
            service.generate(1L, "今天天气怎么样" + i);
        }
        int afterBreak = hits.get();
        assertThat(service.circuitOpen()).isTrue();

        service.generate(1L, "熔断后的问题");
        assertThat(hits.get()).isEqualTo(afterBreak);
    }

    @Test
    @DisplayName("端口候选：base 带 /v1 只用一条，不带 /v1 时 /v1 优先、根路径兜底")
    void endpointCandidatesRespectV1() {
        assertThat(TitleService.endpointCandidates("http://h:11434/v1/"))
                .containsExactly("http://h:11434/v1/chat/completions");
        assertThat(TitleService.endpointCandidates("http://h:11434"))
                .containsExactly("http://h:11434/v1/chat/completions", "http://h:11434/chat/completions");
    }

    @Test
    void deduplicatesWhileGenerating() throws Exception {
        var started = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        when(mapper.selectById(1L)).thenAnswer(call -> {
            started.countDown();
            release.await(3, java.util.concurrent.TimeUnit.SECONDS);
            return session("新会话", "AUTO");
        });
        service.submit(1L, "转专业需要什么条件？");
        assertThat(started.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        for (int i = 0; i < 100; i++) service.submit(1L, "第二个问题");
        release.countDown();
        service.shutdown();
        verify(mapper).selectById(1L);
    }
}
