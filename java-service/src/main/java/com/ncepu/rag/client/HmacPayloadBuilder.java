package com.ncepu.rag.client;

import com.ncepu.rag.grpc.ChatRequest;
import com.ncepu.rag.grpc.DeleteDocumentRequest;
import com.ncepu.rag.grpc.HealthRequest;

import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;

/** 与 python-rag/app/common/hmac_auth.py 同步。长度按 UTF-8 字节计，列表保留请求顺序。 */
final class HmacPayloadBuilder {
    private final StringBuilder fields = new StringBuilder();

    private HmacPayloadBuilder put(String name, Object value) {
        String text = value.toString();
        fields.append(name).append('=').append(text.getBytes(UTF_8).length)
                .append(':').append(text).append('\n');
        return this;
    }

    private String digest() {
        return HmacSigner.sha256(fields.toString());
    }

    static String preview(com.ncepu.rag.grpc.PreviewRequest request) {
        var payload = new HmacPayloadBuilder().put("document_id", request.getDocumentId())
                .put("original", request.getOriginal() ? 1 : 0);
        if (request.hasChunkIndex()) payload.put("chunk_index", request.getChunkIndex());
        return payload.digest();
    }

    static String health(HealthRequest request) {
        return new HmacPayloadBuilder().put("deep", request.getDeep() ? 1 : 0).digest();
    }

    static String delete(DeleteDocumentRequest request) {
        return new HmacPayloadBuilder().put("document_id", request.getDocumentId())
                .put("operator_id", request.getOperatorId()).digest();
    }

    static String ingest(RagServiceClient.IngestSpec spec) {
        var meta = spec.meta();
        return new HmacPayloadBuilder().put("document_id", spec.documentId()).put("file_name", spec.fileName())
                .put("size_bytes", meta.getSizeBytes()).put("sha256", spec.sha256())
                .put("title", meta.getTitle()).put("version", meta.getVersion()).put("source", meta.getSource())
                .put("permission", meta.getPermission()).put("uploader_id", meta.getUploaderId())
                .put("mime_type", meta.getMimeType()).digest();
    }

    static String chat(ChatRequest request) {
        var words = new HmacPayloadBuilder();
        for (var w : request.getBannedWordsList()) {
            words.put("scope", w.getScope()).put("word", w.getWord()).put("match_type", w.getMatchType());
        }
        var payload = new HmacPayloadBuilder()
                .put("user_id", request.getUserId()).put("session_id", request.getSessionId())
                .put("model_id", request.getModelId()).put("question", request.getQuestion())
                .put("banned_words_version", request.getBannedWordsVersion()).put("banned_words_digest", words.digest())
                .put("memory_enabled", request.getMemoryEnabled() ? 1 : 0)
                .put("history_count", request.getHistoryCount());
        for (var turn : request.getHistoryList()) {
            payload.put("role", turn.getRole()).put("content", turn.getContent());
        }
        payload.put("roles_count", request.getUserRolesCount());
        for (var role : request.getUserRolesList()) {
            payload.put("user_role", role);
        }
        payload.put("has_retrieval", request.hasRetrieval() ? 1 : 0);
        if (request.hasRetrieval()) {
            var r = request.getRetrieval();
            payload.put("top_k", r.getTopK())
                    .put("score_threshold", HexFormat.of().toHexDigits(Float.floatToIntBits(r.getScoreThreshold())))
                    .put("mode", r.getModeValue());
        }
        if (!request.getSessionSummary().isEmpty() || !request.getSummarySubject().isEmpty()) {
            payload.put("session_summary", request.getSessionSummary())
                    .put("summary_subject", request.getSummarySubject());
        }
        return payload.digest();
    }
}
