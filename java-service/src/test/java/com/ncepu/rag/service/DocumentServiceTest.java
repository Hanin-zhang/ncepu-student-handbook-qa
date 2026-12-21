package com.ncepu.rag.service;

import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.dto.UploadResult;
import com.ncepu.rag.entity.DocChunkMeta;
import com.ncepu.rag.entity.DocDocument;
import com.ncepu.rag.grpc.ChunkBrief;
import com.ncepu.rag.grpc.ErrorInfo;
import com.ncepu.rag.grpc.IngestResult;
import com.ncepu.rag.mapper.DocChunkMetaMapper;
import com.ncepu.rag.mapper.DocDocumentMapper;
import io.grpc.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P05 的服务层用例（不连 MySQL / 不连 Python）。
 *
 * <p>覆盖：扩展名白名单（不发 gRPC）、成功路径（摘要、状态、分块清单批量落库）、
 * 失败路径（gRPC FAILED_PRECONDITION / IngestResult.success=false）、参数校验。
 * 需要真实 MySQL 的 {@code test_chunk_meta_persist} 与端到端用例在验证阶段单独跑。
 */
class DocumentServiceTest {

    private DocDocumentMapper documentMapper;
    private DocChunkMetaMapper chunkMetaMapper;
    private RagServiceClient ragClient;
    private TransactionTemplate transactionTemplate;
    private DocumentService service;

    @BeforeEach
    void setUp() {
        documentMapper = mock(DocDocumentMapper.class);
        chunkMetaMapper = mock(DocChunkMetaMapper.class);
        ragClient = mock(RagServiceClient.class);
        transactionTemplate = mock(TransactionTemplate.class);

        // 让事务模板直接执行回调，避免为了单测起一个真 DataSource。
        doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());

        service = new DocumentService(
                documentMapper, chunkMetaMapper, ragClient, props(), transactionTemplate);
    }

    @Test
    @DisplayName("test_document_ext_whitelist: .doc 置 UNSUPPORTED 且不发 gRPC")
    void unsupportedExtensionNeverCallsGrpc() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "handbook.doc", "application/octet-stream", "docx".getBytes());

        UploadResult result = service.upload(file, null, null, null, 0L, null);

        assertThat(result.code()).isEqualTo(ErrorCodes.DOC_UNSUPPORTED);
        assertThat(result.status()).isEqualTo("UNSUPPORTED");
        verify(documentMapper).insert(any(DocDocument.class));
        verify(ragClient, never()).ingestDocument(any(), any(), any());
    }

    @Test
    @DisplayName("test_document_upload_sha256: 发送给 Python 的摘要等于本地流式计算结果")
    void sha256MatchesStreamingDigest() throws Exception {
        byte[] content = ("# 学生手册\n\n## 学籍管理\n\n第二十三条 学生申请转专业应当符合规定。\n")
                .getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile(
                "file", "handbook.md", "text/markdown", content);

        when(ragClient.ingestDocument(any(), any(), any())).thenAnswer(invocation -> {
            Runnable onSent = invocation.getArgument(2);
            if (onSent != null) {
                onSent.run();
            }
            return successResult(content.length);
        });

        UploadResult result = service.upload(file, "华电学生手册", "v1", "教务处", 7L, "trace-1");

        ArgumentCaptor<RagServiceClient.IngestSpec> spec =
                ArgumentCaptor.forClass(RagServiceClient.IngestSpec.class);
        verify(ragClient).ingestDocument(spec.capture(), any(), any());

        String expected = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(content));
        assertThat(spec.getValue().sha256()).isEqualTo(expected);
        assertThat(spec.getValue().meta().getTitle()).isEqualTo("华电学生手册");
        assertThat(spec.getValue().meta().getSizeBytes()).isEqualTo(content.length);

        assertThat(result.code()).isZero();
        assertThat(result.status()).isEqualTo("SUCCESS");
        assertThat(result.chunkCount()).isEqualTo(2);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<DocChunkMeta>> rows = ArgumentCaptor.forClass(List.class);
        verify(chunkMetaMapper).deleteByDocId(anyString());
        verify(chunkMetaMapper).upsertBatch(rows.capture());
        assertThat(rows.getValue()).hasSize(2);
        assertThat(rows.getValue().get(0).getSectionPath()).isEqualTo("学籍管理 > 转专业");
        assertThat(rows.getValue().get(1).getQdrantPointId()).isNotBlank();

        verify(documentMapper, atLeastOnce()).update(isNull(), any());
    }

    @Test
    @DisplayName("test_ingest_sha256_mismatch（Java 侧映射）：FAILED_PRECONDITION → 2002 / FAILED")
    void grpcFailedPreconditionMapsTo2002() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "handbook.md", "text/markdown", "hello".getBytes());
        when(ragClient.ingestDocument(any(), any(), any()))
                .thenThrow(Status.FAILED_PRECONDITION.withDescription("sha mismatch")
                        .asRuntimeException());

        UploadResult result = service.upload(file, null, null, null, 0L, null);

        assertThat(result.code()).isEqualTo(ErrorCodes.DOC_INGEST_FAILED);
        assertThat(result.status()).isEqualTo("FAILED");
    }

    @Test
    @DisplayName("IngestResult.success=false（空文档）→ 2002 / FAILED，且不写分块清单")
    void ingestFailureResultMapsTo2002() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "empty.md", "text/markdown", "no heading".getBytes());

        when(ragClient.ingestDocument(any(), any(), any())).thenAnswer(invocation -> {
            Runnable onSent = invocation.getArgument(2);
            if (onSent != null) {
                onSent.run();
            }
            return IngestResult.newBuilder()
                    .setSuccess(false)
                    .setMessage("没有任何 H1~H3 标题")
                    .setError(ErrorInfo.newBuilder()
                            .setCode("EMPTY_DOCUMENT")
                            .setMessage("没有任何 H1~H3 标题")
                            .setRetryable(false))
                    .build();
        });

        UploadResult result = service.upload(file, null, null, null, 0L, null);

        assertThat(result.code()).isEqualTo(ErrorCodes.DOC_INGEST_FAILED);
        assertThat(result.status()).isEqualTo("FAILED");
        verify(chunkMetaMapper, never()).upsertBatch(any());
    }

    @Test
    @DisplayName("非法 X-Trace-Id 在入口换成合法值，metadata 与消息体不会分叉")
    void normalizesIllegalTraceId() {
        byte[] content = "# 标题\n\n## 小节\n\n内容\n".getBytes(StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile(
                "file", "handbook.md", "text/markdown", content);
        when(ragClient.ingestDocument(any(), any(), any())).thenAnswer(invocation -> {
            Runnable onSent = invocation.getArgument(2);
            if (onSent != null) {
                onSent.run();
            }
            return successResult(content.length);
        });

        UploadResult result = service.upload(file, null, null, null, 0L, "中文");

        ArgumentCaptor<RagServiceClient.IngestSpec> spec =
                ArgumentCaptor.forClass(RagServiceClient.IngestSpec.class);
        verify(ragClient).ingestDocument(spec.capture(), any(), any());

        assertThat(spec.getValue().traceId()).isNotEqualTo("中文");
        assertThat(TraceId.isValid(spec.getValue().traceId())).isTrue();
        assertThat(result.traceId()).isEqualTo(spec.getValue().traceId());
    }

    @Test
    @DisplayName("空文件 / 超上限：在落库前拦掉，不产生 PENDING 记录")
    void parameterErrorsDoNotCreateRecords() {
        MockMultipartFile empty = new MockMultipartFile(
                "file", "empty.md", "text/markdown", new byte[0]);
        MockMultipartFile tooBig = new MockMultipartFile(
                "file", "big.md", "text/markdown", new byte[1024 * 1024 + 1]);

        assertThat(service.upload(empty, null, null, null, 0L, null).code())
                .isEqualTo(ErrorCodes.PARAM_INVALID);
        assertThat(service.upload(tooBig, null, null, null, 0L, null).code())
                .isEqualTo(ErrorCodes.PARAM_INVALID);

        verify(documentMapper, never()).insert(any(DocDocument.class));
    }

    @Test
    void officeUploadsCarryStandardMime() {
        for (String ext : List.of("pdf", "docx")) {
            String mime = ext.equals("pdf") ? "application/pdf"
                    : "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            doAnswer(call -> {
                RagServiceClient.IngestSpec spec = call.getArgument(0);
                assertThat(spec.meta().getMimeType()).isEqualTo(mime);
                return successResult(2);
            }).when(ragClient).ingestDocument(any(), any(), any());
            var file = new MockMultipartFile("file", "sample." + ext, "application/octet-stream", new byte[]{1,2});
            assertThat(service.upload(file, null, null, null, 3L, null).status()).isEqualTo("SUCCESS");
        }
    }

    @Test
    void failureAfterVectorWriteCompensatesOnce() {
        when(ragClient.ingestDocument(any(), any(), any())).thenReturn(successResult(1));
        when(chunkMetaMapper.upsertBatch(any())).thenThrow(new IllegalStateException("模拟分块写入失败"));
        when(ragClient.deleteDocument(any())).thenReturn(com.ncepu.rag.grpc.OperationResult.newBuilder()
                .setSuccess(true).setTraceId("test-p19").build());
        var file = new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[]{1});
        UploadResult result = service.upload(file, null, null, null, 3L, "test-p19");
        assertThat(result.status()).isEqualTo("FAILED");
        verify(ragClient).deleteDocument(org.mockito.ArgumentMatchers.argThat(req ->
                req.getDocumentId().equals(result.docId()) && req.getOperatorId().equals("3")));
    }

    @Test
    void failedCompensationRequiresManualCleanup() {
        when(ragClient.ingestDocument(any(), any(), any())).thenReturn(
                successResult(1).toBuilder().setChunkCount(0).build());
        when(ragClient.deleteDocument(any())).thenThrow(Status.UNAVAILABLE.asRuntimeException());
        var file = new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[]{1});
        var result = service.upload(file, null, null, null, 3L, "test-p19");
        assertThat(result.status()).isEqualTo("CLEANUP_FAILED");
        assertThat(result.code()).isNotZero();
        verify(ragClient).deleteDocument(any());
    }

    private static IngestResult successResult(int ignoredSize) {
        return IngestResult.newBuilder()
                .setSuccess(true)
                .setDocumentId("doc-1")
                .setMessage("ok")
                .setChunkCount(2)
                .addChunks(ChunkBrief.newBuilder()
                        .setChunkIndex(0)
                        .setSectionPath("学籍管理 > 转专业")
                        .setClause("第二十三条")
                        .setQdrantPointId("point-0")
                        .setTokenCount(40))
                .addChunks(ChunkBrief.newBuilder()
                        .setChunkIndex(1)
                        .setSectionPath("学籍管理 > 转专业")
                        .setClause("第二十四条")
                        .setQdrantPointId("point-1")
                        .setTokenCount(35))
                .build();
    }

    private static AppProperties props() {
        return new AppProperties(
                new AppProperties.Hmac("k1", "secret", 60),
                new AppProperties.Rag(
                        "127.0.0.1",
                        50051,
                        new AppProperties.Rag.Tls(true, "/tmp/ca.pem", null),
                        new AppProperties.Rag.Timeouts(180_000, 300_000, 10_000)),
                new AppProperties.Jwt("jwt-secret", 7200, false),
                new AppProperties.Sse(180_000, 15_000),
                new AppProperties.Chat(500, 10, AppProperties.SearchMode.VECTOR),
                new AppProperties.Cors("http://localhost:5173"),
                new AppProperties.Upload(1024 * 1024, "md,txt,pdf,docx", 524_288),
                new AppProperties.DailyQuota(true, 30, java.time.ZoneId.of("Asia/Shanghai"), true));
    }
}
