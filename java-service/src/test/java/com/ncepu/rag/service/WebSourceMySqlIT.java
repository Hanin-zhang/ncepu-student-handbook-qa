package com.ncepu.rag.service;

import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.UploadResult;
import com.ncepu.rag.grpc.ChunkBrief;
import com.ncepu.rag.grpc.IngestResult;
import com.ncepu.rag.grpc.OperationResult;
import com.ncepu.rag.mapper.WebSourceMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 使用单独的本机测试库，需先执行 db-migrate.sh --local。没有外网和模型依赖。 */
@EnabledIfEnvironmentVariable(named = "P24_MYSQL_DB", matches = "[A-Za-z0-9_]+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "app.hmac.key-id=k1", "app.hmac.secret=local-test",
        "app.jwt.secret=0123456789abcdef0123456789abcdef",
        "app.rag.host=127.0.0.1", "app.rag.tls.ca-path=src/test/resources/tls/test-ca.crt",
        "app.cors.allowed-origins=http://localhost:5173",
        "spring.datasource.url=jdbc:mysql://127.0.0.1:${P24_MYSQL_PORT:3306}/${P24_MYSQL_DB}?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
        "spring.datasource.username=${P24_MYSQL_USER:rag_test}",
        "spring.datasource.password=${P24_MYSQL_PASSWORD:}"
})
class WebSourceMySqlIT {
    @Autowired WebImportService imports;
    @Autowired WebSourceMapper sources;
    @Autowired JdbcTemplate db;
    @MockitoBean PolicyFetcher fetcher;
    @MockitoBean RagServiceClient rag;

    private final String id = UUID.randomUUID().toString();
    private final String url = "https://www.ncepu.edu.cn/" + id + ".htm";

    @BeforeEach
    void configure() {
        when(rag.ingestDocument(any(), any(), any())).thenAnswer(call -> {
            RagServiceClient.IngestSpec spec = call.getArgument(0);
            call.<Runnable>getArgument(2).run();
            return IngestResult.newBuilder().setSuccess(true).setChunkCount(1).setTraceId(spec.traceId())
                    .setDocumentId(spec.documentId()).addChunks(ChunkBrief.newBuilder()
                            .setQdrantPointId(UUID.randomUUID().toString()).setSectionPath("注册规定")
                            .setChunkIndex(0).setTokenCount(100)).build();
        });
        when(rag.deleteDocument(any())).thenAnswer(call -> OperationResult.newBuilder().setSuccess(true)
                .setTraceId(call.<com.ncepu.rag.grpc.DeleteDocumentRequest>getArgument(0).getTraceId()).build());
    }

    private WebImportService.Preview preview(String time) {
        String html = "<article><h1>注册规定</h1><p>第一条 本校学生在新学期报到注册时，应携带有效证件办理注册手续。</p>"
                + "<p>第二条 学生办理注册手续的时间为开学后" + time + "。测试批次 " + id + "</p></article>";
        when(fetcher.fetch(url)).thenReturn(new PolicyFetcher.Page(url, url, html));
        return imports.preview(url, 1);
    }

    private UploadResult publish(WebImportService.Preview p) {
        var request = new WebImportService.Confirmation(p.token(), p.title(), null, p.publisher(), p.replacing(), false);
        return imports.confirm(request, 1, TraceId.newId());
    }

    @Test
    void sameUrlSwitchesOnlyOnSuccessfulPublish() {
        var initial = preview("三日内");
        var first = imports.confirm(new WebImportService.Confirmation(initial.token(), "自定义标题", "秋季版",
                initial.publisher(), false, false), 1, TraceId.newId());
        assertThat(first.success()).isTrue();
        assertThat(sources.activeIds()).contains(first.docId());
        var same = preview("三日内");
        assertThat(same.unchanged()).isTrue();
        assertThat(same.title()).isEqualTo("自定义标题");
        assertThat(same.version()).isEqualTo("秋季版");
        assertThatThrownBy(() -> publish(same)).isInstanceOf(ChatException.class);
        var stale = preview("五日内");
        var replacement = preview("七日内");
        assertThat(replacement.revision()).isEqualTo(2);
        assertThat(replacement.version()).isEqualTo("v2");
        var second = publish(replacement);
        assertThat(second.success()).isTrue();
        assertThat(sources.activeIds()).contains(second.docId()).doesNotContain(first.docId());
        assertThat(sources.link(first.docId())).isEqualTo(url);
        assertThatThrownBy(() -> publish(stale)).isInstanceOf(ChatException.class).hasMessageContaining("版本");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM doc_web_source WHERE canonical_url=? AND active=1",
                Integer.class, url)).isEqualTo(1);
    }

    @Test
    void concurrentDeletionDuringEmbeddingDoesNotPublishUnexpectedRevision() {
        var first = publish(preview("三日内"));
        var next = preview("七日内");
        doAnswer(call -> {
            db.update("UPDATE doc_document SET status='DELETING' WHERE id=?", first.docId());
            call.<Runnable>getArgument(2).run();
            return IngestResult.newBuilder().setSuccess(true).setChunkCount(1)
                    .addChunks(ChunkBrief.newBuilder().setQdrantPointId(UUID.randomUUID().toString())
                            .setSectionPath("注册规定").setChunkIndex(0).setTokenCount(10)).build();
        }).when(rag).ingestDocument(any(), any(), any());
        var failed = publish(next);
        assertThat(failed.code()).isEqualTo(com.ncepu.rag.common.ErrorCodes.STATE_CONFLICT);
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(sources.link(failed.docId())).isNull();
        assertThat(sources.activeIds()).doesNotContain(first.docId(), failed.docId());
        assertThat(db.queryForObject("SELECT COUNT(*) FROM doc_chunk_meta WHERE doc_id=?",
                Integer.class, failed.docId())).isZero();
        verify(rag).deleteDocument(argThat(req -> req.getDocumentId().equals(failed.docId())));
    }
}
