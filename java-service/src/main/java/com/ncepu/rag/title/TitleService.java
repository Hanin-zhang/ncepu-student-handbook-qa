package com.ncepu.rag.title;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ncepu.rag.config.TitleProperties;
import com.ncepu.rag.entity.ChatSession;
import com.ncepu.rag.mapper.ChatSessionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 会话标题生成（P11）。
 *
 * <p>链路：首问落库后投递异步任务 →
 * Level1 {@link TitleRules#suggest} 命中即写；否则 Level2 调轻量模型；
 * 模型失败/超时/结果不合规 → Level4 {@link TitleRules#fallback} 截断。
 *
 * <p>队列满时沿用首问事务写入的截断标题，避免请求线程等待模型。
 *
 * <p><b>熔断</b>：模型连续失败 3 次后停用 5 分钟，期间只走规则/截断，
 * 避免每个请求都等到超时。
 *
 * <p><b>不覆盖用户标题</b>：所有写入都带 {@code title_source='AUTO'} 与旧标题条件（CAS）。
 */
@Service
public class TitleService {

    private static final Logger log = LoggerFactory.getLogger(TitleService.class);

    /** 允许被自动覆盖的旧标题：空、默认值、首问原文。 */
    private static final String DEFAULT_TITLE = "新会话";
    private static final int FAILURE_THRESHOLD = 3;
    private static final long CIRCUIT_OPEN_MS = 5 * 60 * 1000L;

    private final TitleProperties props;
    private final ChatSessionMapper sessionMapper;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final ThreadPoolExecutor executor;

    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private final java.util.Set<Long> pending = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final AtomicInteger fallbacks = new AtomicInteger();
    private volatile long circuitOpenUntil = 0L;

    public TitleService(TitleProperties props, ChatSessionMapper sessionMapper, ObjectMapper objectMapper) {
        this.props = props;
        this.sessionMapper = sessionMapper;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(300))
                .build();
        this.executor = new ThreadPoolExecutor(
                props.concurrency(), props.concurrency(),
                0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(props.queueSize()),
                Thread.ofVirtual().name("title-gen-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
        log.info("标题服务就绪 enabled={} base={} model={} concurrency={} timeout={}ms",
                props.enabled(), props.baseUrl(), props.model(), props.concurrency(), props.timeoutMs());
    }

    /**
     * 首问落库后调用；幂等，重复投递只会有一个真正写入。
     *
     * @param sessionId 会话 id
     * @param question  首问原文
     */
    public void submit(long sessionId, String question) {
        if (!props.enabled() || question == null || question.isBlank()) {
            return;
        }
        if (!pending.add(sessionId)) return;
        try {
            executor.execute(() -> {
                try {
                    generate(sessionId, question);
                } finally {
                    pending.remove(sessionId);
                }
            });
        } catch (RejectedExecutionException exc) {
            int total = fallbacks.incrementAndGet();
            if (total % 100 == 1) log.warn("标题队列繁忙，累计使用本地标题 {} 次", total);
            pending.remove(sessionId);
        }
    }

    @jakarta.annotation.PreDestroy
    void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                log.warn("标题线程池关闭，未开始任务数={}", executor.shutdownNow().size());
            }
        } catch (InterruptedException ex) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        } finally {
            pending.clear();
        }
    }

    void generate(long sessionId, String question) {
        log.debug("标题任务开始 session_id={}", sessionId);
        try {
            ChatSession session = sessionMapper.selectById(sessionId);
            if (session == null || (session.getDeleted() != null && session.getDeleted() != 0)) {
                return;
            }
            if ("USER".equalsIgnoreCase(session.getTitleSource())) {
                return; // 用户手改过，永不覆盖
            }
            if (!overwritable(session.getTitle(), question)) {
                return;
            }

            String ruleTitle = TitleRules.suggest(question, props.maxChars());
            if (ruleTitle != null && writeIfAuto(sessionId, ruleTitle, session.getTitle(), question)) {
                log.info("标题生成 level=rule session_id={} title={}", sessionId, ruleTitle);
                return;
            }

            String llmTitle = callModel(question);
            if (llmTitle != null && writeIfAuto(sessionId, llmTitle, session.getTitle(), question)) {
                log.info("标题生成 level=llm session_id={} title={}", sessionId, llmTitle);
                return;
            }

            String fallback = TitleRules.fallback(question, props.maxChars());
            if (writeIfAuto(sessionId, fallback, session.getTitle(), question)) {
                log.info("标题生成 level=fallback session_id={} title={}", sessionId, fallback);
            }
        } catch (RuntimeException exc) {
            log.warn("标题生成异常 session_id={}: {}", sessionId, exc.toString());
        }
    }

    /** 只有「空 / 新会话 / 等于首问（或其前缀）」才允许被覆盖。 */
    static boolean overwritable(String current, String question) {
        if (current == null || current.isBlank() || DEFAULT_TITLE.equals(current.trim())) {
            return true;
        }
        String q = question == null ? "" : question.trim();
        if (current.trim().equals(q)) {
            return true;
        }
        // R-05 在标题缺失时会取首问前 50 个码点，这里把那种情况也视为可覆盖
        int cp = q.codePointCount(0, q.length());
        if (cp > 50) {
            return current.trim().equals(q.substring(0, q.offsetByCodePoints(0, 50)));
        }
        return false;
    }

    /**
     * CAS 写入：条件里带 title_source='AUTO' 与旧标题，避免并发任务互相覆盖。
     */
    private boolean writeIfAuto(long sessionId, String title, String expectedCurrent, String question) {
        var wrapper = Wrappers.<ChatSession>update()
                .eq("id", sessionId)
                .eq("title_source", "AUTO")
                .eq("deleted", 0)
                // 标题变更不应把会话顶到列表最前：显式保持 updated_at 不变
                .setSql("updated_at = updated_at")
                .set("title", title);
        if (expectedCurrent == null || expectedCurrent.isBlank()) {
            wrapper.and(q -> q.isNull("title").or().eq("title", ""));
        } else {
            wrapper.eq("title", expectedCurrent);
        }
        return sessionMapper.update(null, wrapper) > 0;
    }

    /**
     * Level 2：调 OpenAI 兼容接口。失败返回 null，不抛异常（由上层降级）。
     */
    String callModel(String question) {
        if (!circuitClosed()) {
            return null;
        }
        long started = System.nanoTime();
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("model", props.model());
            // 系统提示词由 titler 服务端维护。
            payload.put("messages", List.of(Map.of("role", "user", "content", question)));
            payload.put("stream", false);
            payload.put("temperature", 0);
            payload.put("max_tokens", 24);

            String body = objectMapper.writeValueAsString(payload);
            HttpResponse<String> response = null;
            // Ollama 的 OpenAI 兼容前缀是 /v1；有的网关直接挂 /chat/completions。
            // 先按 /v1 试，404 再退回根路径，配置写成哪种都能用。
            for (String endpoint : endpointCandidates(props.baseUrl())) {
                HttpRequest.Builder builder = HttpRequest.newBuilder()
                        .uri(URI.create(endpoint))
                        .timeout(Duration.ofMillis(props.timeoutMs()))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
                if (!props.apiKey().isBlank()) {
                    builder.header("Authorization", "Bearer " + props.apiKey());
                }
                HttpResponse<String> attempt = httpClient.send(
                        builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (attempt.statusCode() == 404 && endpoint.contains("/v1/")) {
                    continue;
                }
                response = attempt;
                break;
            }
            long elapsed = (System.nanoTime() - started) / 1_000_000L;
            if (response == null || response.statusCode() / 100 != 2) {
                recordFailure("HTTP " + (response == null ? "no-endpoint" : response.statusCode()));
                return null;
            }
            String content = extractContent(response.body());
            String title = TitleRules.validate(content, props.maxChars());
            if (title == null) {
                recordFailure("结果不合规: " + abbreviate(content));
                return null;
            }
            consecutiveFailures.set(0);
            log.info("标题模型调用成功 elapsed_ms={} title={}", elapsed, title);
            return title;
        } catch (Exception exc) {
            recordFailure(exc.getClass().getSimpleName() + ": " + exc.getMessage());
            return null;
        }
    }

    /** 兼容 OpenAI（choices[0].message.content）与 Ollama 原生（response）。 */
    private String extractContent(String body) throws Exception {
        JsonNode root = objectMapper.readTree(body);
        JsonNode choices = root.path("choices");
        if (choices.isArray() && !choices.isEmpty()) {
            return choices.get(0).path("message").path("content").asText("");
        }
        return root.path("response").asText("");
    }

    private boolean circuitClosed() {
        return System.currentTimeMillis() >= circuitOpenUntil;
    }

    private void recordFailure(String reason) {
        int failures = consecutiveFailures.incrementAndGet();
        log.warn("标题模型失败（{}/{}）：{}", failures, FAILURE_THRESHOLD, reason);
        if (failures >= FAILURE_THRESHOLD) {
            circuitOpenUntil = System.currentTimeMillis() + CIRCUIT_OPEN_MS;
            consecutiveFailures.set(0);
            log.warn("标题模型熔断 5 分钟，期间只走规则与截断");
        }
    }

    /** 供测试与运维观察。 */
    public boolean circuitOpen() {
        return !circuitClosed();
    }

    /** base 已带 /v1 就只用一个；否则 /v1 优先、根路径兜底。 */
    static List<String> endpointCandidates(String baseUrl) {
        String base = stripTrailingSlash(baseUrl.trim());
        if (base.endsWith("/v1")) {
            return List.of(base + "/chat/completions");
        }
        return List.of(base + "/v1/chat/completions", base + "/chat/completions");
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String abbreviate(String s) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= 40 ? t : t.substring(0, 40) + "…";
    }
}
