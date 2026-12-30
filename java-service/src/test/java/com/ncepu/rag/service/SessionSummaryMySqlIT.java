package com.ncepu.rag.service;

import com.ncepu.rag.client.GrpcClientConfig;
import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.config.AppProperties;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.ncepu.rag.dto.ChatReq;
import com.ncepu.rag.mapper.ChatMessageMapper;
import com.ncepu.rag.mapper.ChatSessionMapper;
import com.ncepu.rag.mapper.SessionSummaryMapper;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.title.TitleService;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** 仅供隔离库 summary_test 和本机 TLS Python 联调。使用默认 6 轮 / 2000 tokens，结束回滚。 */
@EnabledIfEnvironmentVariable(named = "SUMMARY_TEST_MYSQL_PORT", matches = "[0-9]+")
class SessionSummaryMySqlIT {
    @Test
    void checkpointSurvivesReopenAndRejectsStaleUpdates() throws Exception {
        String url = "jdbc:mysql://127.0.0.1:" + System.getenv("SUMMARY_TEST_MYSQL_PORT")
                + "/summary_test?useSSL=false&allowPublicKeyRetrieval=true";
        var source = new UnpooledDataSource("com.mysql.cj.jdbc.Driver", url,
                System.getenv("SUMMARY_TEST_USER"), System.getenv("SUMMARY_TEST_PASSWORD"));
        var config = new MybatisConfiguration();
        config.setEnvironment(new Environment("test", new JdbcTransactionFactory(), source));
        config.addMapper(ChatMessageMapper.class);
        config.addMapper(ChatSessionMapper.class);
        config.addMapper(SessionSummaryMapper.class);
        var props = mock(AppProperties.class);
        when(props.chat()).thenReturn(new AppProperties.Chat(500, 10, AppProperties.SearchMode.VECTOR));
        when(props.hmac()).thenReturn(new AppProperties.Hmac("test", System.getenv("SUMMARY_TEST_SECRET"), 60));
        when(props.rag()).thenReturn(new AppProperties.Rag("127.0.0.1",
                Integer.parseInt(System.getenv("SUMMARY_TEST_GRPC_PORT")),
                new AppProperties.Rag.Tls(true, System.getenv("SUMMARY_TEST_CERT"), "localhost"),
                new AppProperties.Rag.Timeouts(60000, 30000, 10000)));
        var channel = new GrpcClientConfig().ragManagedChannel(props);
        var rag = new RagServiceClient(channel, props, "");
        var words = mock(BannedWordService.class);
        when(words.enabledSnapshot()).thenReturn(new BannedWordSnapshot(List.of(), 0));
        long sid = ThreadLocalRandom.current().nextLong(1000000, 100000000000L);
        try (var sql = new MybatisSqlSessionFactoryBuilder().build(config).openSession()) {
            var db = sql.getMapper(SessionSummaryMapper.class);
            var messages = sql.getMapper(ChatMessageMapper.class);
            var sessions = new SessionService(sql.getMapper(ChatSessionMapper.class), messages, null, null, null, "");
            var chat = new ChatService(sessions, messages, null, words, TestTransactions.template(), props,
                    mock(AuditService.class), mock(TitleService.class), mock(DailyQuotaService.class),
                    mock(com.ncepu.rag.mapper.WebSourceMapper.class), mock(ReviewService.class), db);
            var user = new AuthUser(42L, "test", "test", List.of("STUDENT"));
            try (var stmt = sql.getConnection().createStatement()) {
                stmt.executeUpdate("INSERT INTO chat_session(id,user_id) VALUES (" + sid + ",42)");
            }
            for (int i = 0; i < 7; i++) {
                String q = i == 0 ? "我是本科生，想咨询转专业的申请条件。" : "那材料呢？";
                String a = i == 0 ? "历史答复。".repeat(600) : "请查阅手册。";
                var turn = chat.prepare(user, new ChatReq(Long.toString(sid), q), "summary-" + sid + "-" + i);
                assertThat(turn.grpcRequest().getHistoryCount()).isEqualTo(i * 2);
                chat.finish(turn, new ChatOutcome(a, List.of(), null, null));
            }
            var stale = db.ready().stream().filter(j -> j.sessionId() == sid).findFirst().orElseThrow();
            assertThat(db.claim(stale)).isOne();
            assertThat(db.claim(stale)).isZero();
            db.enqueue(sid, 42);
            assertThat(db.finish(stale, 1, "旧任务", "", false)).isZero();
            new SessionSummaryService(db, rag, words).poll();
            sql.clearCache();
            var saved = db.load(sid, 42);
            assertThat(saved.throughId()).isPositive();
            assertThat(saved.subject()).isEqualTo("本科生转专业");
            assertThat(db.load(sid, 43)).isNull();
            var ask = chat.prepare(user, new ChatReq(Long.toString(sid), "那什么时候申请？"),
                    "reopen-" + sid).grpcRequest();
            assertThat(ask.getHistoryCount()).isEqualTo(12);
            assertThat(ask.getHistory(0).getContent()).isEqualTo("那材料呢？");
            assertThat(ask.getSessionSummary()).isEqualTo(saved.text());
            assertThat(ask.getMemoryEnabled()).isFalse();
            var answer = new StringBuilder();
            var clauses = new java.util.ArrayList<String>();
            rag.chat(ask).forEachRemaining(frame -> {
                answer.append(frame.getContent());
                frame.getCitationsList().forEach(c -> clauses.add(c.getClause()));
            });
            System.out.println("summary=" + saved.text() + " answer=" + answer + " citations=" + clauses);
            assertThat(answer.toString()).contains("大学一年级结束时");
            assertThat(clauses).contains("第二十三条");
            sql.rollback(true);
        } finally {
            channel.shutdownNow();
        }
    }
}
