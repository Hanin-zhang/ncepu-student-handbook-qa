package com.ncepu.rag.service;

import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.AnswerReview.Decision;
import com.ncepu.rag.dto.MessageView;
import com.ncepu.rag.grpc.Citation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;

/** 显式指定已迁移的本机测试库。每个测试只清理自己创建的会话、消息和文档。 */
@EnabledIfEnvironmentVariable(named = "P25_MYSQL_DB", matches = "[A-Za-z0-9_]+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "app.hmac.key-id=k1", "app.hmac.secret=local-test",
        "app.jwt.secret=0123456789abcdef0123456789abcdef",
        "app.rag.host=127.0.0.1", "app.rag.tls.ca-path=src/test/resources/tls/test-ca.crt",
        "app.cors.allowed-origins=http://localhost:5173", "audit.async.enabled=false",
        "spring.datasource.url=jdbc:mysql://127.0.0.1:${P25_MYSQL_PORT:3306}/${P25_MYSQL_DB}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
        "spring.datasource.username=${P25_MYSQL_USER:rag_test}",
        "spring.datasource.password=${P25_MYSQL_PASSWORD:}"
})
class ReviewMySqlIT {
    @Autowired ReviewService reviews;
    @Autowired SessionService sessions;
    @Autowired JdbcTemplate db;

    private final String trace = UUID.randomUUID().toString();
    private final String doc = UUID.randomUUID().toString();
    private final Decision approve = new Decision(true, 1, "");
    private long session;
    private long message;

    @BeforeEach
    void prepare() {
        db.update("INSERT INTO doc_document(id,file_name,status,uploader_id) VALUES(?, 'review.md', 'SUCCESS', 1)", doc);
        db.update("INSERT INTO chat_session(user_id,title) VALUES(7,?)", trace);
        session = db.queryForObject("SELECT id FROM chat_session WHERE title=?", Long.class, trace);
        db.update("""
            INSERT INTO chat_message(session_id,user_id,role,content,status,trace_id,review_mode)
            VALUES(?,7,'USER','如何申请奖学金？','OK',?,0),(?,7,'ASSISTANT',NULL,'PENDING',?,1)
            """, session, trace, session, trace);
        message = db.queryForObject("SELECT id FROM chat_message WHERE trace_id=? AND role='ASSISTANT'", Long.class, trace);
        Citation citation = Citation.newBuilder().setDocId(doc).setTitle("手册").setChunkIndex(3).build();
        reviews.enqueue(message, "草稿正文", List.of(citation), 100);
    }

    @AfterEach
    void clear() {
        db.update("DELETE FROM audit_log WHERE action='ANSWER_REVIEW' AND trace_id=?", trace);
        db.update("DELETE FROM chat_citation WHERE message_id=?", message);
        db.update("DELETE FROM chat_review WHERE message_id=?", message);
        db.update("DELETE FROM chat_message WHERE trace_id=?", trace);
        db.update("DELETE FROM chat_session WHERE id=? AND title=?", session, trace);
        db.update("DELETE FROM doc_document WHERE id=?", doc);
    }

    private MessageView answer() {
        return sessions.answers(session, 7, List.of(message)).getFirst();
    }

    @Test
    void onlyOneReviewerCanPublishAndAudit() throws Exception {
        assertThat(answer().status()).isEqualTo("REVIEWING");
        assertThat(answer().content()).isNull();
        assertThat(answer().citations()).isEmpty();
        assertThat(reviews.detail(message).answer()).isEqualTo("草稿正文");
        assertThat(reviews.canReadChunk(Long.toString(message), doc, 3)).isTrue();
        assertThat(reviews.canReadChunk(Long.toString(message), doc, 4)).isFalse();
        assertThatThrownBy(() -> sessions.answers(session, 8, List.of(message))).isInstanceOf(ChatException.class);

        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts = List.of(8L, 9L).stream().map(uid -> pool.submit(() -> {
                start.await();
                try {
                    reviews.decide(message, uid, approve, trace);
                    return 0;
                } catch (ChatException ex) {
                    return ex.getCode();
                }
            })).toList();
            start.countDown();
            assertThat(List.of(attempts.getFirst().get(10, TimeUnit.SECONDS), attempts.getLast().get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(0, ErrorCodes.STATE_CONFLICT);
        }
        MessageView result = answer();
        assertThat(result.status()).isEqualTo("OK");
        assertThat(result.content()).isEqualTo("草稿正文");
        assertThat(result.citations()).singleElement().satisfies(c -> assertThat(c.docId()).isEqualTo(doc));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE trace_id=? AND action='ANSWER_REVIEW'",
                Integer.class, trace)).isEqualTo(1);
    }

    @Test
    void withdrawnSourceRollsBackAndRejectionKeepsReasonPrivate() {
        db.update("UPDATE doc_document SET status='DELETING' WHERE id=?", doc);
        assertThatThrownBy(() -> reviews.decide(message, 8, approve, trace)).isInstanceOf(ChatException.class);
        assertThat(reviews.detail(message).item().version()).isEqualTo(1);
        assertThatThrownBy(() -> reviews.decide(message, 8, new Decision(false, 1, "  "), trace))
                .isInstanceOf(ChatException.class);
        reviews.decide(message, 8, new Decision(false, 1, "内部意见"), trace);
        MessageView result = answer();
        assertThat(result.status()).isEqualTo("REFUSED");
        assertThat(result.content()).doesNotContain("草稿正文", "内部意见");
        assertThat(result.citations()).isEmpty();
        assertThat(reviews.detail(message).item().reason()).isEqualTo("内部意见");
    }

    @Test
    void deletedSessionCannotBeReviewed() {
        db.update("UPDATE chat_session SET deleted=1 WHERE id=?", session);
        assertThatThrownBy(() -> reviews.detail(message)).isInstanceOf(ChatException.class);
        assertThat(reviews.canReadChunk(Long.toString(message), doc, 3)).isFalse();
        assertThatThrownBy(() -> reviews.decide(message, 8, approve, trace)).isInstanceOf(ChatException.class);
    }
}
