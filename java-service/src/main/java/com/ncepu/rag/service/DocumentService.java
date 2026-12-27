package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.dto.UploadResult;
import com.ncepu.rag.entity.DocChunkMeta;
import com.ncepu.rag.entity.DocDocument;
import com.ncepu.rag.entity.DocumentStatus;
import com.ncepu.rag.grpc.ChunkBrief;
import com.ncepu.rag.grpc.DocumentMeta;
import com.ncepu.rag.grpc.IngestResult;
import com.ncepu.rag.mapper.DocChunkMetaMapper;
import com.ncepu.rag.mapper.DocDocumentMapper;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * 文档上传闭环与状态机（P05）。
 *
 * <p>链路：落 {@code PENDING} → 扩展名白名单 → 第一遍流式算 SHA-256 →
 * {@code UPLOADING} → gRPC Client Streaming → {@code PROCESSING} →
 * {@code SUCCESS} + 批量落 {@code doc_chunk_meta} / {@code FAILED} + 原因。
 *
 * <p><b>事务边界</b>：绝不把整个流包进一个事务（02 §3.7.1 明确禁止跨数十秒的事务）。
 * 只有最后的「状态改 SUCCESS + 分块清单整体替换」走一个短事务；流本身在事务外。
 *
 * <p><b>为什么先算 SHA-256 再发</b>：整文件摘要要放在最后一块里，Python 收完才能比对。
 * 读取全程按块进行，不存在「整文件读进 byte[]」的路径（04 P05 验收②）。
 */
@Service
public class DocumentService {

    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);

    /**
     * P05 还没有认证（P08 才有 SecurityContext），但 {@code uploader_id} 是 NOT NULL。
     * 先用 0 占位并在上传记录里体现；P08 接入 JWT 后改为当前登录用户。
     */
    public static final long PLACEHOLDER_UPLOADER_ID = 0L;

    private static final String DEFAULT_FILE_NAME = "upload.md";
    private static final int HASH_BUFFER_BYTES = 64 * 1024;

    private final DocDocumentMapper documentMapper;
    private final DocChunkMetaMapper chunkMetaMapper;
    private final RagServiceClient ragClient;
    private final AppProperties props;
    private final TransactionTemplate transactionTemplate;

    public DocumentService(
            DocDocumentMapper documentMapper,
            DocChunkMetaMapper chunkMetaMapper,
            RagServiceClient ragClient,
            AppProperties props,
            TransactionTemplate transactionTemplate) {
        this.documentMapper = documentMapper;
        this.chunkMetaMapper = chunkMetaMapper;
        this.ragClient = ragClient;
        this.props = props;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 接收上传并同步走完入库（R-10）。
     *
     * @param title  文档标题，可空（默认取文件名去扩展名）
     * @param version 文档版本，可空（默认 v1）
     * @param source 来源说明，可空（默认取文件名）
     */
    public UploadResult upload(
            MultipartFile file,
            String title,
            String version,
            String source,
            long uploaderId,
            String traceId) {
        return upload(file, title, version, source, uploaderId, traceId, null);
    }

    UploadResult upload(MultipartFile file, String title, String version, String source, long uploaderId,
                        String traceId, Consumer<String> publishWebSource) {

        // trace 在入口就归一化：非 ASCII 会被 gRPC 的 ASCII marshaller 静默替换成 '?'，
        // Java 日志与原值一致、Python 收到的却是另一个号。这里换掉，全链路只用一个合法值。
        String effectiveTraceId = TraceId.normalizeOrNew(traceId);
        if (traceId != null && !traceId.isBlank() && !TraceId.isValid(traceId)) {
            log.warn("X-Trace-Id 不符合 {}，已改用 {}", TraceId.PATTERN, effectiveTraceId);
        }

        String fileName = safeFileName(file.getOriginalFilename());
        long size = file.getSize();

        // 参数性问题在建记录之前拦掉：这类请求不应该在 doc_document 里留下一条
        // 无法继续迁移的记录（PENDING 没有到 FAILED 的白名单迁移）。
        if (size <= 0) {
            return failure(ErrorCodes.PARAM_INVALID, "文件为空，无法入库", "", "", effectiveTraceId);
        }
        long maxBytes = props.upload().maxBytes();
        if (size > maxBytes) {
            return failure(
                    ErrorCodes.PARAM_INVALID,
                    "文件大小 " + size + " 字节超过上限 " + maxBytes + " 字节",
                    "",
                    "",
                    effectiveTraceId);
        }

        String extension = extensionOf(fileName);
        if (extension.isEmpty()) {
            return failure(ErrorCodes.PARAM_INVALID, "文件名缺少扩展名：" + fileName, "", "", effectiveTraceId);
        }

        DocDocument document = newDocument(fileName, title, version, source, size, uploaderId);
        if (publishWebSource != null) document.setId("web-" + document.getId().replace("-", ""));
        try {
            documentMapper.insert(document);
        } catch (RuntimeException exc) {
            log.error("创建 doc_document 失败 doc_id={}", document.getId(), exc);
            return failure(ErrorCodes.INTERNAL_ERROR, "创建文档记录失败（数据库不可用？）",
                    document.getId(), "", effectiveTraceId);
        }

        // ① 扩展名白名单：不通过时**不发任何 gRPC**，Python 全程收不到请求。
        //    记录仍留在库里（PENDING → UNSUPPORTED），后台能查到"曾有人传过 .doc"。
        if (!allowedExtensions().contains(extension)) {
            updateStatus(document, DocumentStatus.UNSUPPORTED,
                    "暂不支持该格式，请检查允许的文件类型");
            return new UploadResult(
                    ErrorCodes.DOC_UNSUPPORTED,
                    "暂不支持该格式（" + extension + "），请检查允许的文件类型",
                    document.getId(),
                    DocumentStatus.UNSUPPORTED.name(),
                    0,
                    effectiveTraceId);
        }

        updateStatus(document, DocumentStatus.UPLOADING, null);

        String sha256;
        try {
            sha256 = sha256Of(file);
        } catch (IOException | NoSuchAlgorithmException exc) {
            log.error("计算 SHA-256 失败 doc_id={}", document.getId(), exc);
            markFailed(document, "读取文件计算摘要失败：" + exc.getMessage());
            return failure(ErrorCodes.DOC_INGEST_FAILED, "读取文件计算摘要失败",
                    document.getId(), DocumentStatus.FAILED.name(), effectiveTraceId);
        }
        document.setSha256(sha256);
        // 摘要先落库：即使后续入库失败，排障时也能对照「客户端声明/本地计算的摘要」。
        documentMapper.update(null, Wrappers.<DocDocument>update()
                .eq("id", document.getId())
                .set("sha256", sha256));

        DocumentMeta meta = DocumentMeta.newBuilder()
                .setTitle(document.getTitle())
                .setVersion(document.getVersion())
                .setSource(document.getSource())
                .setPermission(document.getPermission())
                .setUploaderId(String.valueOf(uploaderId))
                .setMimeType(document.getMimeType())
                .setSizeBytes(size)
                .build();

        IngestResult result;
        try {
            result = ragClient.ingestDocument(
                    new RagServiceClient.IngestSpec(
                            document.getId(),
                            fileName,
                            meta,
                            sha256,
                            effectiveTraceId,
                            props.upload().chunkBytes()),
                    file::getInputStream,
                    // 最后一块发出后切 PROCESSING：Python 此刻已收全文件并开始解析。
                    () -> updateStatus(document, DocumentStatus.PROCESSING, null));
        } catch (StatusRuntimeException exc) {
            int code = ErrorCodes.fromGrpcStatus(exc.getStatus());
            log.warn("IngestDocument 失败 doc_id={} status={} code={}",
                    document.getId(), exc.getStatus().getCode(), code);
            if (DocumentStatus.PROCESSING.name().equals(document.getStatus())
                    && exc.getStatus().getCode() != io.grpc.Status.Code.FAILED_PRECONDITION) {
                return cleanupFailed(document, "入库中断，资源清理未确认，请手动清理", effectiveTraceId);
            }
            markFailed(document, "RAG 服务返回错误：" + exc.getStatus().getDescription());
            return failure(code, "文档入库失败：" + safeDescription(exc), document.getId(),
                    DocumentStatus.FAILED.name(), effectiveTraceId);
        } catch (RuntimeException exc) {
            log.error("IngestDocument 异常 doc_id={}", document.getId(), exc);
            if (DocumentStatus.PROCESSING.name().equals(document.getStatus())) {
                return cleanupFailed(document, "入库中断，资源清理未确认，请手动清理", effectiveTraceId);
            }
            markFailed(document, "RAG 调用失败：" + exc.getMessage());
            return failure(ErrorCodes.DOC_INGEST_FAILED, "文档入库失败（RAG 调用异常）",
                    document.getId(), DocumentStatus.FAILED.name(), effectiveTraceId);
        }

        if ("CLEANUP_FAILED".equals(result.getError().getCode())) {
            return cleanupFailed(document, result.getMessage(), effectiveTraceId);
        }
        if (!result.getSuccess()) {
            int code = mapIngestErrorCode(result.getError().getCode());
            String message = result.getMessage().isBlank()
                    ? "文档入库失败"
                    : result.getMessage();
            log.warn("IngestResult 失败 doc_id={} code={} message={}",
                    document.getId(), result.getError().getCode(), message);
            markFailed(document, message);
            return failure(code, message, document.getId(), DocumentStatus.FAILED.name(),
                    effectiveTraceId);
        }

        // ② 清单自洽：chunks.size() 必须等于 chunk_count，否则宁可按失败处理，
        //    也不能出现「文档 SUCCESS 但清单缺行」的半成品。
        if (result.getChunksCount() != result.getChunkCount() || result.getChunkCount() <= 0) {
            String message = "分块清单与 chunk_count 不一致："
                    + result.getChunksCount() + " != " + result.getChunkCount();
            log.error("{} doc_id={}", message, document.getId());
            return compensate(document, message, effectiveTraceId);
        }

        for (ChunkBrief brief : result.getChunksList()) {
            if (brief.getSectionPath().isBlank() || brief.getQdrantPointId().isBlank()) {
                String message = "分块清单存在空字段（section_path / qdrant_point_id）";
                log.error("{} doc_id={} chunk_index={}", message, document.getId(),
                        brief.getChunkIndex());
                return compensate(document, message, effectiveTraceId);
            }
        }

        try {
            persistSuccess(document, result, publishWebSource);
        } catch (RuntimeException exc) {
            log.error("落库成功状态失败 doc_id={}", document.getId(), exc);
            // 提交结果不明时先确认状态，避免补偿误删已提交的文档。
            DocDocument saved = documentMapper.selectById(document.getId());
            if (saved != null && DocumentStatus.SUCCESS.name().equals(saved.getStatus())) {
                return failure(ErrorCodes.DOC_INGEST_FAILED, "入库状态已变化，请刷新核对",
                        document.getId(), saved.getStatus(), effectiveTraceId);
            }
            if (exc instanceof ChatException conflict && conflict.getCode() == ErrorCodes.STATE_CONFLICT) {
                var cleanup = compensate(document, conflict.getMessage(), effectiveTraceId);
                if (!DocumentStatus.FAILED.name().equals(cleanup.status())) return cleanup;
                return failure(conflict.getCode(), conflict.getMessage(), document.getId(), cleanup.status(), effectiveTraceId);
            }
            return compensate(document, "保存入库结果失败", effectiveTraceId);
        }

        return new UploadResult(
                0,
                "入库成功，共 " + result.getChunkCount() + " 个分块"
                        + (result.getParseWarning().isBlank() ? "" : "。注意：" + result.getParseWarning()),
                document.getId(),
                DocumentStatus.SUCCESS.name(),
                result.getChunkCount(),
                effectiveTraceId);
    }

    // ------------------------------------------------------------------ 入库结果落库

    private UploadResult cleanupFailed(DocDocument doc, String message, String trace) {
        updateStatus(doc, DocumentStatus.CLEANUP_FAILED, truncate(message, 500));
        return failure(ErrorCodes.DOC_INGEST_FAILED, message, doc.getId(), doc.getStatus(), trace);
    }

    // 每次上传独立 UUID。仅补偿本次上传，不触碰其他版本或同名文档。
    private UploadResult compensate(DocDocument doc, String reason, String trace) {
        boolean cleaned = false;
        try {
            var response = ragClient.deleteDocument(com.ncepu.rag.grpc.DeleteDocumentRequest.newBuilder()
                    .setDocumentId(doc.getId()).setOperatorId(String.valueOf(doc.getUploaderId()))
                    .setTraceId(trace).build());
            cleaned = response != null && response.getSuccess() && !response.hasError()
                    && trace.equals(response.getTraceId());
        } catch (RuntimeException ex) {
            log.warn("入库补偿失败 doc_id={} trace_id={}", doc.getId(), trace, ex);
        }
        if (!cleaned) return cleanupFailed(doc, reason + "，资源清理未确认，请手动清理", trace);
        markFailed(doc, reason);
        return failure(ErrorCodes.DOC_INGEST_FAILED, reason, doc.getId(), doc.getStatus(), trace);
    }

    private void persistSuccess(DocDocument document, IngestResult result,
                                Consumer<String> publishWebSource) {
        DocumentStatus current = DocumentStatus.parse(document.getStatus());
        // PROCESSING 的更新发生在最后一块发出后的回调里，正常情况下一定先于本方法；
        // 但回调允许失败（只记日志），所以这里把 UPLOADING 沿白名单推到 SUCCESS，
        // 而不是假设一个"应该已经发生"的状态。
        if (current == DocumentStatus.UPLOADING) {
            current = current.transitionTo(DocumentStatus.PROCESSING);
        }
        current.transitionTo(DocumentStatus.SUCCESS);

        List<DocChunkMeta> rows = new ArrayList<>(result.getChunksCount());
        for (ChunkBrief brief : result.getChunksList()) {
            DocChunkMeta row = new DocChunkMeta();
            row.setDocId(document.getId());
            row.setChunkIndex(brief.getChunkIndex());
            row.setSectionPath(truncate(brief.getSectionPath(), 512));
            row.setClause(truncate(brief.getClause(), 128));
            row.setQdrantPointId(truncate(brief.getQdrantPointId(), 64));
            row.setTokenCount(brief.getTokenCount());
            rows.add(row);
        }

        transactionTemplate.executeWithoutResult(status -> {
            // 用字符串列名而不是 Lambda：单测里没有 MyBatis 的 TableInfo 缓存，
            // Lambda wrapper 会抛「can not find lambda cache」。状态更新只有几列，
            // 字符串方式换来的是「服务层可以脱离 Spring 上下文做单元测试」。
            documentMapper.update(null, Wrappers.<DocDocument>update()
                    .eq("id", document.getId())
                    .set("status", DocumentStatus.SUCCESS.name())
                    .set("chunk_count", result.getChunkCount())
                    .set("sha256", document.getSha256())
                    .set("size_bytes", document.getSizeBytes())
                    .set("error_message", null));

            // 重传/重切：先整篇清掉旧清单，再写新的。ON DUPLICATE KEY UPDATE 兜底。
            chunkMetaMapper.deleteByDocId(document.getId());
            if (!rows.isEmpty()) {
                chunkMetaMapper.upsertBatch(rows);
            }
            // 同一个短事务发布新版本。提交前，聊天服务只会把旧版 ID 交给检索层。
            if (publishWebSource != null) publishWebSource.accept(document.getId());
        });

        document.setStatus(DocumentStatus.SUCCESS.name());
        document.setChunkCount(result.getChunkCount());
        log.info("文档入库成功 doc_id={} chunks={} trace_id={}",
                document.getId(), result.getChunkCount(), result.getTraceId());
    }

    // ------------------------------------------------------------------ 状态与错误

    private synchronized void updateStatus(
            DocDocument document, DocumentStatus target, String errorMessage) {
        DocumentStatus current = DocumentStatus.parse(document.getStatus());
        if (current == target) {
            return; // 幂等：PROCESSING 回调可能重入，不应因为「已经是目标状态」而失败
        }
        current.transitionTo(target);
        documentMapper.update(null, Wrappers.<DocDocument>update()
                .eq("id", document.getId())
                .set("status", target.name())
                .set("error_message", errorMessage));
        document.setStatus(target.name());
        document.setErrorMessage(errorMessage);
    }

    /** 失败收尾：只在当前状态允许迁到 FAILED 时才写，避免把 PENDING 强推成 FAILED。 */
    private void markFailed(DocDocument document, String reason) {
        try {
            DocumentStatus current = DocumentStatus.parse(document.getStatus());
            if (!current.canTransitionTo(DocumentStatus.FAILED)) {
                log.warn("状态 {} 不允许迁移到 FAILED，保留原状态 doc_id={}",
                        current, document.getId());
                return;
            }
            updateStatus(document, DocumentStatus.FAILED, truncate(reason, 500));
        } catch (RuntimeException exc) {
            // 失败路径里再抛异常会覆盖真正的失败原因；记日志即可。
            log.error("写 FAILED 状态失败 doc_id={}", document.getId(), exc);
        }
    }

    private static int mapIngestErrorCode(String code) {
        return switch (code == null ? "" : code) {
            case "UNSUPPORTED_FORMAT" -> ErrorCodes.DOC_UNSUPPORTED;
            case "EMPTY_DOCUMENT", "FILE_STORE_ERROR", "INGEST_FAILED" ->
                    ErrorCodes.DOC_INGEST_FAILED;
            default -> ErrorCodes.DOC_INGEST_FAILED;
        };
    }

    private static UploadResult failure(
            int code, String message, String docId, String status, String traceId) {
        return new UploadResult(code, message, docId, status, 0, traceId);
    }

    // ------------------------------------------------------------------ 元数据与校验

    private DocDocument newDocument(
            String fileName, String title, String version, String source, long size, long uploaderId) {
        DocDocument document = new DocDocument();
        document.setId(UUID.randomUUID().toString());
        document.setFileName(truncate(fileName, 255));
        document.setTitle(truncate(
                (title == null || title.isBlank()) ? stripExtension(fileName) : title.trim(), 255));
        document.setVersion(truncate(
                (version == null || version.isBlank()) ? "v1" : version.trim(), 32));
        document.setSource(truncate(
                (source == null || source.isBlank()) ? fileName : source.trim(), 255));
        document.setPermission("ALL"); // 一期仅占位，不参与检索过滤（UD-07）
        document.setMimeType(mimeTypeOf(extensionOf(fileName)));
        document.setSizeBytes(size);
        document.setStatus(DocumentStatus.PENDING.name());
        document.setUploaderId(uploaderId);
        return document;
    }

    private Set<String> allowedExtensions() {
        return java.util.Arrays.stream(props.upload().allowedExt().split(","))
                .map(String::trim)
                .map(s -> s.startsWith(".") ? s.substring(1) : s)
                .filter(s -> !s.isEmpty())
                .map(s -> s.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    private static String safeFileName(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_FILE_NAME;
        }
        try {
            // 只取最后一段，挡掉 "../evil.md" 这类路径穿越；Python 侧还会再校验一次。
            String name = Path.of(raw).getFileName().toString();
            return name.isBlank() ? DEFAULT_FILE_NAME : name;
        } catch (RuntimeException exc) {
            return DEFAULT_FILE_NAME;
        }
    }

    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static String mimeTypeOf(String extension) {
        return switch (extension) {
            case "md" -> "text/markdown";
            case "txt" -> "text/plain";
            case "pdf" -> "application/pdf";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            default -> "application/octet-stream";
        };
    }

    private static String safeDescription(StatusRuntimeException exc) {
        String description = exc.getStatus().getDescription();
        return description == null || description.isBlank()
                ? exc.getStatus().getCode().name()
                : description;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    /**
     * 流式计算整文件 SHA-256。
     *
     * <p>**不要改成 {@code file.getBytes()}**：04 P05 验收②要求代码中不存在整文件读入
     * {@code byte[]} 的路径，尤其是 Java 在 {@code -Xmx256m} 下上传上限文件时不能 OOM。
     */
    private static String sha256Of(MultipartFile file)
            throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[HASH_BUFFER_BYTES];
        try (InputStream in = file.getInputStream()) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
