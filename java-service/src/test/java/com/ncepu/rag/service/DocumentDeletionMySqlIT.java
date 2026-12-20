package com.ncepu.rag.service;

import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.grpc.DeleteDocumentRequest;
import com.ncepu.rag.grpc.ErrorInfo;
import com.ncepu.rag.grpc.OperationResult;
import com.ncepu.rag.mapper.DocChunkMetaMapper;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.security.JwtService;
import io.grpc.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** 仅在明确配置的独立本地 p18_test 库执行。真实 HTTP、JWT、MySQL，RPC 注入可控故障。 */
@EnabledIfEnvironmentVariable(named = "P18_MYSQL_PORT", matches = "[0-9]+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "audit.async.enabled=false",
        "app.hmac.key-id=k1", "app.hmac.secret=local-test",
        "app.jwt.secret=0123456789abcdef0123456789abcdef",
        "app.rag.host=127.0.0.1", "app.rag.tls.ca-path=src/test/resources/tls/test-ca.crt",
        "app.cors.allowed-origins=http://localhost:5173",
        "spring.datasource.url=jdbc:mysql://127.0.0.1:${P18_MYSQL_PORT}/p18_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
        "spring.datasource.username=${P18_MYSQL_USER:rag_test}",
        "spring.datasource.password=${P18_MYSQL_PASSWORD:}"
})
class DocumentDeletionMySqlIT {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired JwtService jwt;
    @Autowired DocumentQueryService queries;
    @Autowired DocumentDeletionService service;
    @MockitoBean RagServiceClient rag;
    @MockitoSpyBean DocChunkMetaMapper chunks;
    private final HttpClient http = HttpClient.newHttpClient();

    private String create(String status) {
        String id = UUID.randomUUID().toString();
        db.update("INSERT INTO doc_document(id,file_name,status,chunk_count,uploader_id) VALUES (?,'a.md',?,1,9)",
                id, status);
        db.update("INSERT INTO doc_chunk_meta(doc_id,chunk_index) VALUES (?,0)", id);
        return id;
    }

    private HttpResponse<String> delete(String id, String role) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/admin/documents/" + id))
                .timeout(Duration.ofSeconds(10)).header("X-Trace-Id", TraceId.newId()).DELETE();
        if (role != null) {
            request.header("Authorization", "Bearer " + jwt.issue(new AuthUser(8L, "tester", "tester", List.of(role))));
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private OperationResult ok(DeleteDocumentRequest request, int count) {
        return OperationResult.newBuilder().setSuccess(true).setTraceId(request.getTraceId())
                .setAffectedChunks(count).build();
    }

    private int audits(String id, String result) {
        return db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action='DOC_DELETE' AND resource_id=?"
                + " AND user_id=8 AND result=?", Integer.class, id, result);
    }

    @Test
    void permissionsAndUploadFailuresCannotStartDeletion() throws Exception {
        String id = create("SUCCESS");
        assertThat(delete(id, null).statusCode()).isEqualTo(401);
        assertThat(delete(id, "STUDENT").statusCode()).isEqualTo(403);
        assertThat(delete(UUID.randomUUID().toString(), "ADMIN").statusCode()).isEqualTo(404);
        for (String state : List.of("PROCESSING", "UPLOADING", "FAILED", "UNSUPPORTED", "PENDING")) {
            assertThat(delete(create(state), "ADMIN").statusCode()).isEqualTo(409);
        }
        verify(rag, never()).deleteDocument(any());
    }

    @Test
    void cleanupAfterIngestFailureNeedsAdminAndCanOnlyRunOnce() throws Exception {
        String id = create("CLEANUP_FAILED");
        assertThat(delete(id, "STUDENT").statusCode()).isEqualTo(403);
        when(rag.deleteDocument(any())).thenAnswer(call -> ok(call.getArgument(0), 1));
        assertThat(delete(id, "ADMIN").statusCode()).isEqualTo(200);
        assertThat(delete(id, "ADMIN").statusCode()).isEqualTo(200);
        assertThat(queries.detail(id).status()).isEqualTo("DELETED");
        verify(rag).deleteDocument(any());
    }

    @Test
    void previewRequiresAdminAndSuccessfulIngest() throws Exception {
        String id = create("SUCCESS");
        String failed = create("FAILED");
        for (String role : List.of("STUDENT", "ADMIN")) {
            var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                    + "/api/admin/documents/" + (role.equals("ADMIN") ? failed : id) + "/preview"))
                    .header("Authorization", "Bearer " + jwt.issue(new AuthUser(8L, "tester", "tester", List.of(role))))
                    .GET().build();
            var res = http.send(req, HttpResponse.BodyHandlers.ofString());
            assertThat(res.statusCode()).isEqualTo(role.equals("ADMIN") ? 409 : 403);
        }
        verify(rag, never()).preview(anyString(), anyBoolean(), anyString());
    }

    @Test
    void concurrentAndRepeatedDeletesAffectOnlyOneDocument() throws Exception {
        String id = create("SUCCESS");
        String other = create("SUCCESS");
        long total = queries.list(1, 20, null).total();
        long deleted = queries.list(1, 20, "DELETED").total();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(rag.deleteDocument(any())).thenAnswer(call -> {
            DeleteDocumentRequest request = call.getArgument(0);
            assertThat(request.getOperatorId()).isEqualTo("8");
            if (id.equals(request.getDocumentId())) {
                started.countDown();
                assertThat(release.await(8, TimeUnit.SECONDS)).isTrue();
            }
            return ok(request, 1);
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> delete(id.toUpperCase(), "ADMIN"));
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(queries.detail(id).status()).isEqualTo("DELETING");
                assertThat(delete(id, "ADMIN").statusCode()).isEqualTo(409);
                assertThat(delete(other, "ADMIN").statusCode()).isEqualTo(200);
            } finally {
                release.countDown();
            }
            assertThat(first.get().body()).contains("\"affectedChunks\":1", "\"status\":\"DELETED\"");
        }
        assertThat(delete(id, "ADMIN").body()).contains("\"affectedChunks\":0");
        verify(rag, times(2)).deleteDocument(any());
        assertThat(queries.detail(id).chunks()).isEmpty();
        assertThat(queries.detail(id).chunkCount()).isZero();
        assertThat(queries.list(1, 20, null).total()).isEqualTo(total - 2);
        assertThat(queries.list(1, 20, null).items()).noneMatch(d -> "DELETED".equals(d.status()));
        assertThat(queries.list(1, 20, "DELETED").total()).isEqualTo(deleted + 2);
        assertThat(audits(id, "SUCCESS")).isOne();
        assertThat(db.queryForObject("SELECT deleted_by FROM doc_document WHERE id=? AND deleted_at IS NOT NULL",
                Long.class, id)).isEqualTo(8L);
    }

    @Test
    void partialFailureAndManualRetry() throws Exception {
        String id = create("SUCCESS");
        when(rag.deleteDocument(any())).thenAnswer(call -> OperationResult.newBuilder()
                .setTraceId(call.<DeleteDocumentRequest>getArgument(0).getTraceId())
                .setError(ErrorInfo.newBuilder().setCode("FILE_DELETE_FAILED")).build())
                .thenAnswer(call -> ok(call.getArgument(0), 0));
        var failure = delete(id, "ADMIN");
        assertThat(failure.statusCode()).isEqualTo(500);
        assertThat(failure.body()).contains("\"code\":2003");
        assertThat(queries.detail(id).status()).isEqualTo("DELETE_FAILED");
        assertThat(queries.detail(id).chunks()).hasSize(1);
        verify(rag).deleteDocument(any());
        assertThat(delete(id, "ADMIN").body()).contains("\"affectedChunks\":0");
        assertThat(queries.detail(id).chunks()).isEmpty();
        assertThat(audits(id, "FAIL")).isOne();
        assertThat(audits(id, "SUCCESS")).isOne();
    }

    @Test
    void databaseFailureRollsBackSuccessAndKeepsManualRetryPossible() throws Exception {
        String id = create("SUCCESS");
        when(rag.deleteDocument(any())).thenAnswer(call -> ok(call.getArgument(0), 1))
                .thenAnswer(call -> ok(call.getArgument(0), 0));
        doThrow(new IllegalStateException("test write failure")).when(chunks).deleteByDocId(id);
        assertThat(delete(id, "ADMIN").statusCode()).isEqualTo(500);
        assertThat(queries.detail(id).status()).isEqualTo("DELETE_FAILED");
        assertThat(queries.detail(id).chunks()).hasSize(1);
        assertThat(audits(id, "SUCCESS")).isZero();
        reset(chunks);
        assertThat(delete(id, "ADMIN").statusCode()).isEqualTo(200);
        assertThat(queries.detail(id).chunks()).isEmpty();
    }

    @Test
    void rpcTimeoutAndQueueFullDoNotRetry() throws Exception {
        when(rag.deleteDocument(any())).thenThrow(Status.DEADLINE_EXCEEDED.asRuntimeException())
                .thenThrow(Status.RESOURCE_EXHAUSTED.asRuntimeException());
        String id = create("SUCCESS");
        assertThat(delete(id, "ADMIN").statusCode()).isEqualTo(504);
        assertThat(queries.detail(id).status()).isEqualTo("DELETE_FAILED");
        assertThat(delete(id, "ADMIN").statusCode()).isEqualTo(503);
        verify(rag, times(2)).deleteDocument(any());
        assertThat(audits(id, "FAIL")).isEqualTo(2);
    }

    @Test
    void staleLegacyRecordWithoutAttemptCanBeRecovered() {
        String id = create("DELETING");
        db.update("UPDATE doc_document SET updated_at=DATE_SUB(NOW(), INTERVAL 10 MINUTE) WHERE id=?", id);
        service.expireStale(300);
        assertThat(queries.detail(id).status()).isEqualTo("DELETE_FAILED");
        verify(rag, never()).deleteDocument(any());
    }

    @Test
    void sweeperCannotTriggerDeletionAndLateSuccessCannotWin() throws Exception {
        String id = create("SUCCESS");
        when(rag.deleteDocument(any())).thenAnswer(call -> {
            service.expireStale(300);
            assertThat(queries.detail(id).status()).isEqualTo("DELETING");
            db.update("UPDATE doc_document SET updated_at=DATE_SUB(NOW(), INTERVAL 10 MINUTE) WHERE id=?", id);
            service.expireStale(300);
            assertThat(queries.detail(id).status()).isEqualTo("DELETE_FAILED");
            db.update("UPDATE doc_document SET status='DELETING',delete_attempt_id=UUID() WHERE id=?", id);
            return ok(call.getArgument(0), 1);
        });
        assertThat(delete(id, "ADMIN").statusCode()).isEqualTo(409);
        assertThat(queries.detail(id).status()).isEqualTo("DELETING");
        assertThat(queries.detail(id).chunks()).hasSize(1);
        assertThat(audits(id, "FAIL")).isOne();
        verify(rag).deleteDocument(any());
        assertThat(audits(id, "SUCCESS")).isZero();
    }
}
