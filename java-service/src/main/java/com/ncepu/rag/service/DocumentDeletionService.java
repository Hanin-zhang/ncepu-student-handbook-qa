package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.DocumentDeleteResult;
import com.ncepu.rag.entity.DocDocument;
import com.ncepu.rag.entity.DocumentStatus;
import com.ncepu.rag.grpc.DeleteDocumentRequest;
import com.ncepu.rag.grpc.OperationResult;
import com.ncepu.rag.mapper.DocChunkMetaMapper;
import com.ncepu.rag.mapper.DocDocumentMapper;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.UUID;

import static com.ncepu.rag.entity.DocumentStatus.*;

/** 单次删除。按主键抢占，RPC 期间不持有数据库连接或行锁，只有当前操作能收尾。 */
@Service
public class DocumentDeletionService {
    private static final Logger log = LoggerFactory.getLogger(DocumentDeletionService.class);
    private final DocDocumentMapper documents;
    private final DocChunkMetaMapper chunks;
    private final RagServiceClient rag;
    private final AuditService audit;
    private final TransactionTemplate transactions;

    public DocumentDeletionService(DocDocumentMapper documents, DocChunkMetaMapper chunks,
                                   RagServiceClient rag, AuditService audit, TransactionTemplate transactions) {
        this.documents = documents;
        this.chunks = chunks;
        this.rag = rag;
        this.audit = audit;
        this.transactions = transactions;
    }

    public DocumentDeleteResult delete(String requestedId, long operator, String trace) {
        DocDocument doc = documents.selectById(requestedId);
        if (doc == null) {
            throw new ChatException(ErrorCodes.NOT_FOUND, "文档不存在");
        }
        // MySQL 的默认排序规则不区分大小写，文件路径和 Qdrant 则必须使用库中原始 ID。
        String id = doc.getId();
        DocumentStatus from = DocumentStatus.parse(doc.getStatus());
        if (from == DELETED) {
            return new DocumentDeleteResult(id, DELETED.name(), 0);
        }
        if (!from.canTransitionTo(DELETING)) {
            throw conflict();
        }

        String attempt = UUID.randomUUID().toString();
        // 单条 UPDATE 自提交。旧 attempt 也参与比较，避免重试时被另一轮失败后的同名状态误放行。
        int claimed = documents.update(null, Wrappers.<DocDocument>update()
                .eq("id", id).eq("status", from.name())
                .eq(doc.getDeleteAttemptId() != null, "delete_attempt_id", doc.getDeleteAttemptId())
                .isNull(doc.getDeleteAttemptId() == null, "delete_attempt_id")
                .set("status", DELETING.name()).set("error_message", null)
                .set("deleted_by", operator).set("delete_attempt_id", attempt)
                .setSql("updated_at = NOW(3)"));
        if (claimed != 1) {
            DocDocument current = documents.selectById(id);
            if (current != null && DELETED.name().equals(current.getStatus())) {
                return new DocumentDeleteResult(id, DELETED.name(), 0);
            }
            throw conflict();
        }

        boolean retry = from == DELETE_FAILED || from == CLEANUP_FAILED;
        OperationResult result;
        try {
            result = rag.deleteDocument(DeleteDocumentRequest.newBuilder()
                    .setDocumentId(id).setTraceId(trace).setOperatorId(Long.toString(operator)).build());
            if (!result.getSuccess() || result.hasError() || result.getAffectedChunks() < 0
                    || !trace.equals(result.getTraceId())) {
                throw new ChatException(ErrorCodes.DOC_DELETE_FAILED, failureReason(result));
            }
            transactions.executeWithoutResult(tx -> {
                int updated = documents.update(null, Wrappers.<DocDocument>update()
                        .eq("id", id).eq("status", DELETING.name()).eq("delete_attempt_id", attempt)
                        .set("status", DELETING.transitionTo(DELETED).name())
                        .set("chunk_count", 0).set("error_message", null).setSql("deleted_at = NOW(3)"));
                if (updated != 1) {
                    throw conflict();
                }
                chunks.deleteByDocId(id);
            });
        } catch (RuntimeException ex) {
            ChatException failure = classify(ex);
            log.warn("文档删除未完成 doc_id={} attempt={} trace_id={} code={} error={}",
                    id, attempt, trace, failure.getCode(), ex.toString());
            boolean stale;
            try {
                stale = markFailed(id, attempt, failure.getMessage()) == 0;
            } catch (RuntimeException dbError) {
                log.error("删除失败状态保存异常，等待超时扫描 doc_id={} attempt={}", id, attempt, dbError);
                throw failure;
            }
            // 扫描器已记录超时或新一次操作已开始，旧请求不得覆盖结果或重复记审计。
            if (stale) {
                throw conflict();
            }
            audit.record(AuditService.DOC_DELETE, operator, "DOCUMENT", id, "FAIL",
                    Map.of("attemptId", attempt, "retry", retry, "code", failure.getCode(),
                            "reason", failure.getMessage()), trace);
            throw failure;
        }
        audit.record(AuditService.DOC_DELETE, operator, "DOCUMENT", id, "SUCCESS",
                Map.of("attemptId", attempt, "retry", retry, "affectedChunks", result.getAffectedChunks()), trace);
        return new DocumentDeleteResult(id, DELETED.name(), result.getAffectedChunks());
    }

    private int markFailed(String id, String attempt, String reason) {
        return documents.update(null, Wrappers.<DocDocument>update()
                .eq("id", id).eq("status", DELETING.name())
                .eq(attempt != null, "delete_attempt_id", attempt).isNull(attempt == null, "delete_attempt_id")
                .set("status", DELETING.transitionTo(DELETE_FAILED).name()).set("error_message", reason));
    }

    /** 非锁定读获取候选，逐个按主键和操作 ID 更新。不发起 RPC。 */
    public void expireStale(long seconds) {
        var stale = documents.selectList(Wrappers.<DocDocument>query()
                .select("id", "delete_attempt_id", "deleted_by")
                .eq("status", DELETING.name())
                .apply("updated_at < DATE_SUB(NOW(3), INTERVAL {0} SECOND)", seconds)
                .orderByAsc("updated_at").last("LIMIT 100"));
        for (DocDocument doc : stale) {
            String attempt = doc.getDeleteAttemptId();
            if (markFailed(doc.getId(), attempt, "删除超时，清理结果未确认，请手动重试") == 1) {
                audit.record(AuditService.DOC_DELETE, doc.getDeletedBy(), "DOCUMENT", doc.getId(), "FAIL",
                        Map.of("attemptId", attempt == null ? "legacy" : attempt, "reason", "STALE_DELETING"),
                        TraceId.newId());
            }
        }
    }

    private static ChatException conflict() {
        return new ChatException(ErrorCodes.STATE_CONFLICT, "文档状态已变化或正在处理中，请刷新后查看");
    }

    private static String failureReason(OperationResult result) {
        return switch (result.getError().getCode()) {
            case "VECTOR_DELETE_FAILED" -> "向量清理未完成，请检查向量服务后重试";
            case "FILE_DELETE_FAILED" -> "原文件清理未完成，请检查文件权限后重试";
            default -> "未能确认删除结果，请刷新后重试";
        };
    }

    private static ChatException classify(RuntimeException ex) {
        if (ex instanceof ChatException business) {
            return business;
        }
        if (ex instanceof StatusRuntimeException rpc) {
            return switch (rpc.getStatus().getCode()) {
                case DEADLINE_EXCEEDED -> new ChatException(ErrorCodes.RAG_TIMEOUT, "删除超时，结果未确认，请刷新后重试");
                case UNAVAILABLE, RESOURCE_EXHAUSTED -> new ChatException(ErrorCodes.RAG_UNAVAILABLE,
                        "删除服务繁忙或不可用，请稍后手动重试");
                case ALREADY_EXISTS -> new ChatException(ErrorCodes.STATE_CONFLICT, "上次清理仍在进行，请稍后重试");
                case UNAUTHENTICATED, PERMISSION_DENIED -> new ChatException(ErrorCodes.RAG_AUTH_FAILED,
                        "删除服务认证失败，请检查服务配置");
                default -> new ChatException(ErrorCodes.DOC_DELETE_FAILED, "删除服务未完成清理，请手动重试");
            };
        }
        return new ChatException(ErrorCodes.DOC_DELETE_FAILED, "删除结果未能保存，请刷新后手动重试");
    }
}
