package com.ncepu.rag.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ncepu.rag.client.RagChatCall;
import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.ChatReq;
import com.ncepu.rag.grpc.ChatChunk;
import com.ncepu.rag.grpc.ChatEventType;
import com.ncepu.rag.grpc.ErrorInfo;
import com.ncepu.rag.grpc.RefusalInfo;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.security.JwtService;
import com.ncepu.rag.service.ChatContext;
import com.ncepu.rag.service.ChatOutcome;
import com.ncepu.rag.service.ChatService;
import com.ncepu.rag.service.DailyQuotaService;
import com.ncepu.rag.service.SessionService;
import com.ncepu.rag.title.TitleService;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 显式指定本机测试端口才运行。使用独立 p17_test 库，先按 P17 实现说明建表。 */
@EnabledIfEnvironmentVariable(named = "P17_MYSQL_PORT", matches = "[0-9]+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "app.hmac.key-id=k1", "app.hmac.secret=local-test",
        "app.jwt.secret=0123456789abcdef0123456789abcdef",
        "app.rag.host=127.0.0.1", "app.rag.tls.ca-path=src/test/resources/tls/test-ca.crt",
        "app.cors.allowed-origins=http://localhost:5173",
        "app.daily-quota.limit=2", "app.daily-quota.enabled=true",
        "app.daily-quota.timezone=Asia/Shanghai", "app.daily-quota.admin-exempt=true",
        "spring.datasource.url=jdbc:mysql://127.0.0.1:${P17_MYSQL_PORT}/${P17_MYSQL_DB:p17_test}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
        "spring.datasource.username=${P17_MYSQL_USER:rag_test}",
        "spring.datasource.password=${P17_MYSQL_PASSWORD:}"
})
class DailyQuotaMySqlIT {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired JwtService jwt;
    @Autowired ChatService chat;
    @Autowired SessionService sessions;
    @Autowired TransactionTemplate transactions;
    @Autowired DailyQuotaService quota;
    @Autowired ChatPendingSweeper sweeper;
    @Autowired ObjectMapper json;
    @MockitoBean RagServiceClient rag;
    @MockitoBean TitleService title;

    private final HttpClient http = HttpClient.newHttpClient();
    private final long uid = ThreadLocalRandom.current().nextLong(1000000, 1000000000000L);
    private final AuthUser user = new AuthUser(uid, "test", "test", List.of("STUDENT"));
    private final ChatReq req = new ChatReq(String.valueOf(uid), "q");

    private String[] clients;
    private final java.util.concurrent.atomic.AtomicInteger nextClient = new java.util.concurrent.atomic.AtomicInteger();

    @BeforeEach
    void setUp() {
        clients = new String[] { jwt.issue(user), jwt.issue(user), jwt.issue(user) };
        db.update("INSERT INTO chat_session(id,user_id,title) VALUES (?,?,'新会话'),(?,?,'新会话')",
                uid, uid, uid + 1, uid);
        when(rag.stream(any(), any())).thenAnswer(call -> {
            StreamObserver<ChatChunk> observer = call.getArgument(1);
            observer.onNext(ChatChunk.newBuilder().setEventType(ChatEventType.CHAT_EVENT_CONTENT)
                    .setContent("answer").build());
            observer.onCompleted();
            return mock(RagChatCall.class);
        });
    }

    @Test
    void cursorBoundarySurvivesPinInsertDeletionAndActivity() {
        var base = java.time.LocalDateTime.of(2025, 1, 1, 12, 0);
        for (int i = 2; i < 107; i++) {
            db.update("INSERT INTO chat_session(id,user_id,title,updated_at) VALUES (?,?,?,?)",
                    uid + i, uid, "s" + i, base);
        }
        db.update("UPDATE chat_session SET updated_at=? WHERE user_id=?", base, uid);
        db.update("UPDATE chat_session SET pinned_at=?, updated_at=updated_at WHERE user_id=? AND id<?",
                base, uid, uid + 43);
        var first = sessions.window(uid, null, 40);
        assertThat(first.pinnedItems()).hasSize(40);
        assertThat(first.items()).isEmpty();
        var seen = new java.util.HashSet<String>();
        first.pinnedItems().forEach(r -> seen.add(r.sessionId()));
        sessions.pin(uid + 3, uid, false);
        var next = sessions.window(uid, first.nextCursor(), 20);
        assertThat(next.pinnedItems()).hasSize(3);
        assertThat(next.items()).hasSize(17);
        next.pinnedItems().forEach(r -> seen.add(r.sessionId()));
        next.items().forEach(r -> seen.add(r.sessionId()));
        assertThat(next.items().getLast().sessionId()).isEqualTo("" + (uid + 90));
        sessions.softDelete(uid + 90, uid);
        assertThat(sessions.touch(uid + 96, "active", false)).isFalse();
        sessions.pin(uid + 95, uid, true);
        sessions.create(uid, null);
        String cursor = next.nextCursor();
        int pages = 0;
        while (cursor != null) {
            var page = sessions.window(uid, cursor, 20);
            assertThat(++pages).isLessThan(6);
            assertThat(page.pinnedItems()).isEmpty();
            assertThat(page.items()).hasSizeLessThanOrEqualTo(20);
            page.items().forEach(r -> seen.add(r.sessionId()));
            cursor = page.nextCursor();
        }
        assertThat(seen).hasSize(107);
        assertThat(sessions.window(uid + 1, null, 40).items()).isEmpty();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sessions.pin(uid, uid + 1, true)).isInstanceOf(RuntimeException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sessions.window(uid, "invalid", 20)).isInstanceOf(RuntimeException.class);
        assertThat(sessions.window(uid, null, 40).pinnedItems().getFirst().sessionId()).isEqualTo("" + (uid + 95));
    }

    @Test
    void firstPageAndExactMultipleHaveNoEmptyTail() throws Exception {
        for (int i = 2; i < 80; i++) {
            db.update("INSERT INTO chat_session(id,user_id,title) VALUES (?,?,?)", uid+i, uid, "x"+i);
        }
        db.update("UPDATE chat_session SET updated_at='2025-02-01 11:11:11.123' WHERE user_id=?", uid);
        String url = "http://127.0.0.1:" + port + "/api/sessions/window";
        String cursor = null;
        var seen = new java.util.HashSet<String>();
        for (int expected : new int[]{40, 20, 20}) {
            var request = HttpRequest.newBuilder(URI.create(url + (cursor == null ? "" : "?cursor=" + cursor)))
                    .header("Authorization", "Bearer " + clients[0]).build();
            var body = http.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(body.statusCode()).isEqualTo(200);
            var page = json.readTree(body.body()).get("data");
            assertThat(page.get("items").size()).isEqualTo(expected);
            for (var row : page.get("items")) {
                assertThat(seen.add(row.get("sessionId").asText())).isTrue();
            }
            cursor = page.path("nextCursor").asText(null);
            assertThat(page.get("hasMore").asBoolean()).isEqualTo(seen.size() < 80);
            if (seen.size() == 40) {
                sessions.softDelete(uid + 40, uid);
                sessions.create(uid, null);
                sessions.pin(uid + 41, uid, true);
            }
        }
        assertThat(cursor).isNull();
        assertThat(seen).hasSize(80);
    }

    @Test
    void concurrentFirstUseAndLastSlotAcrossSessions() throws Exception {
        assertThat(get(user).body()).contains("\"remainingCount\":2");
        var responses = race(12, false);
        assertThat(responses).filteredOn(r -> r.statusCode() == 200).hasSize(2);
        assertThat(responses).filteredOn(r -> r.statusCode() != 200).hasSize(10).allSatisfy(r -> {
            assertThat(r.statusCode()).isEqualTo(429);
            assertThat(r.headers().firstValue("Content-Type").orElse("")).contains("application/json");
            assertThat(r.body()).contains("\"code\":4002", "\"remainingCount\":0", "\"usedCount\":2",
                    "\"resetAt\"").doesNotContain("event:");
        });
        verify(rag, times(2)).stream(any(), any());
        assertThat(db.queryForObject("SELECT COUNT(*) FROM chat_message WHERE user_id=?", Integer.class, uid))
                .isEqualTo(4);
        assertThat(quota.current(user).usedCount()).isEqualTo(2);
        assertThat(get(new AuthUser(uid + 1, "other", "other", user.roles())).body())
                .contains("\"remainingCount\":2");
    }

    @Test
    void rollbackAndDeletionDoNotCorruptCounter() throws Exception {
        assertThat(post(uid + 1, TraceId.newId()).statusCode()).isEqualTo(200);
        sessions.softDelete(uid + 1, uid);
        assertThat(post(uid + 1, TraceId.newId()).statusCode()).isEqualTo(404);
        assertThat(quota.current(user).usedCount()).isOne();
        transactions.executeWithoutResult(tx -> {
            chat.prepare(user, req, TraceId.newId());
            assertThat(quota.current(user).remainingCount()).isZero();
            tx.setRollbackOnly();
        });
        assertThat(quota.current(user).usedCount()).isOne();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM chat_message WHERE session_id=?", Integer.class, uid))
                .isZero();
    }

    @RepeatedTest(5)
    void sameTraceOnlyChargedOnceIncludingReplayAtLimit() throws Exception {
        var first = chat.prepare(user, req, TraceId.newId());
        chat.finish(first, new ChatOutcome("", List.of(), RefusalInfo.getDefaultInstance(), null));
        var responses = race(6, true);
        assertThat(responses).anyMatch(r -> r.statusCode() == 200)
                .allMatch(r -> r.statusCode() == 200 || r.statusCode() == 409);
        assertThat(post(uid, "same-" + uid).body()).contains("event:content", "answer");
        assertThat(post(uid + 1, "same-" + uid).statusCode()).isEqualTo(409);
        verify(rag, times(1)).stream(any(), any());
        assertThat(quota.current(user).remainingCount()).isZero();
    }

    @Test
    void systemErrorRefundsBeforeEofAndDisconnectStaysCharged() throws Exception {
        doAnswer(call -> {
            StreamObserver<ChatChunk> observer = call.getArgument(1);
            observer.onError(Status.UNAVAILABLE.asRuntimeException());
            return mock(RagChatCall.class);
        }).when(rag).stream(any(), any());
        assertThat(post(uid, TraceId.newId()).body()).contains("event:error");
        assertThat(json.readTree(get(user).body()).at("/data/usedCount").asInt(-1)).isZero();
        ChatContext stopped = chat.prepare(user, req, TraceId.newId());
        chat.finish(stopped, failure("CLIENT_DISCONNECTED"));
        chat.finish(stopped, failure("RAG_TIMEOUT"));
        ChatContext timedOut = chat.prepare(user, req, TraceId.newId());
        chat.finish(timedOut, failure("SSE_TIMEOUT"));
        chat.finish(timedOut, failure("SSE_TIMEOUT"));
        assertThat(quota.current(user).usedCount()).isOne();
    }

    @Test
    void stalePendingRefundsOriginalDayOnlyOnce() {
        ChatContext lost = chat.prepare(user, req, TraceId.newId());
        LocalDate yesterday = LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(1);
        db.update("UPDATE user_daily_quota SET quota_date=? WHERE user_id=?", yesterday, uid);
        db.update("UPDATE chat_message SET quota_date=?, created_at=DATE_SUB(NOW(), INTERVAL 1 DAY) WHERE id=?",
                yesterday, lost.assistantMessageId());
        chat.prepare(user, req, TraceId.newId());
        sweeper.sweep();
        sweeper.sweep();
        chat.finish(lost, failure("RAG_TIMEOUT"));
        assertThat(quota.current(user).usedCount()).isOne();
        assertThat(db.queryForObject("SELECT used_count FROM user_daily_quota WHERE user_id=? AND quota_date=?",
                Integer.class, uid, yesterday)).isZero();
        assertThat(db.queryForObject("SELECT status FROM chat_message WHERE id=?", String.class,
                lost.assistantMessageId())).isEqualTo("ERROR");
    }

    @Test
    void exemptAdminAndUnauthorizedRequests() throws Exception {
        assertThat(get(null).statusCode()).isEqualTo(401);
        var admin = new AuthUser(uid, "admin", "admin", List.of("ADMIN"));
        assertThat(get(admin).body()).contains("\"enabled\":false");
        chat.prepare(admin, req, TraceId.newId());
        assertThat(quota.current(user).usedCount()).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM user_daily_quota WHERE user_id=?", Integer.class, uid))
                .isZero();
    }

    private List<HttpResponse<String>> race(int count, boolean sameTrace) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var gate = new CountDownLatch(1);
            var tasks = new ArrayList<Future<HttpResponse<String>>>();
            for (int i = 0; i < count; i++) {
                long session = sameTrace ? uid : uid + i % 2;
                tasks.add(executor.submit(() -> {
                    gate.await();
                    return post(session, sameTrace ? "same-" + uid : TraceId.newId());
                }));
            }
            gate.countDown();
            var responses = new ArrayList<HttpResponse<String>>();
            for (var task : tasks) responses.add(task.get(30, TimeUnit.SECONDS));
            return responses;
        }
    }

    private ChatOutcome failure(String code) {
        return new ChatOutcome("", List.of(), null, ErrorInfo.newBuilder().setCode(code).build());
    }

    private HttpResponse<String> get(AuthUser caller) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/chat/quota"));
        if (caller != null) builder.header("Authorization", "Bearer " + (caller == user ? clients[0] : jwt.issue(caller)));
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(long session, String trace) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/chat"))
                .header("Authorization", "Bearer " + clients[nextClient.getAndIncrement() % clients.length]).header("X-Trace-Id", trace)
                .header("Accept", "text/event-stream").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                        new ChatReq(String.valueOf(session), "q")))).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
