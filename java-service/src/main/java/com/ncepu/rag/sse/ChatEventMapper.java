package com.ncepu.rag.sse;

import com.ncepu.rag.dto.ChatCitationView;
import com.ncepu.rag.dto.ChatSseEvents;
import com.ncepu.rag.grpc.ChatChunk;
import com.ncepu.rag.grpc.ChatEventType;
import com.ncepu.rag.grpc.Citation;
import com.ncepu.rag.grpc.RefusalInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * gRPC {@link ChatChunk} → SSE 帧的纯函数映射（P09）。
 *
 * <p>抽出来是为了让 {@code test_sse_event_mapping} 不依赖 Servlet 容器：
 * 帧全集、字段、拒答原因去前缀都在这里逐条断言。
 *
 * <p>{@code FINISHED} 不映射——{@code done} 必须等 gRPC 真正 onCompleted 后才发，
 * 否则可能截断尾帧。
 */
public final class ChatEventMapper {

    private static final String REFUSAL_PREFIX = "REFUSAL_REASON_";

    private ChatEventMapper() {
    }

    public static Optional<SseFrame> map(ChatChunk chunk) {
        if (chunk == null) {
            return Optional.empty();
        }
        ChatEventType type = chunk.getEventType();
        return switch (type) {
            case CHAT_EVENT_CONTENT -> Optional.of(new SseFrame("content",
                    new ChatSseEvents.Content(chunk.getContent(), chunk.getSeq())));
            case CHAT_EVENT_CITATION -> Optional.of(new SseFrame("citation",
                    new ChatSseEvents.Citation(toViews(chunk.getCitationsList()))));
            case CHAT_EVENT_REFUSAL -> Optional.of(new SseFrame("refusal",
                    new ChatSseEvents.Refusal(
                            refusalReason(chunk.getRefusal()),
                            chunk.getRefusal().getMessage())));
            case CHAT_EVENT_ERROR -> Optional.of(new SseFrame("error",
                    new ChatSseEvents.ErrorEvent(
                            chunk.getError().getCode(),
                            chunk.getError().getMessage())));
            // FINISHED 不映射：done 必须等 gRPC 真正 onCompleted 后再发。
            // RETRIEVAL_TRACE 是二期预留（一期不发送）；UNRECOGNIZED 是 protobuf
            // 生成枚举的兜底值，同样忽略。
            case CHAT_EVENT_FINISHED, CHAT_EVENT_RETRIEVAL_TRACE,
                 CHAT_EVENT_UNSPECIFIED, UNRECOGNIZED -> Optional.empty();
        };
    }

    /**
     * 拒答原因：SSE 与 DB 都使用**去前缀**的取值，前端不该看到 proto 枚举名。
     * {@code REFUSAL_REASON_UNSPECIFIED} → {@code UNSPECIFIED}（防御旧数据）。
     */
    public static String refusalReason(RefusalInfo info) {
        if (info == null) {
            return "UNSPECIFIED";
        }
        String name = info.getReason().name();
        return name.startsWith(REFUSAL_PREFIX) ? name.substring(REFUSAL_PREFIX.length()) : name;
    }

    public static List<ChatCitationView> toViews(List<Citation> citations) {
        if (citations == null || citations.isEmpty()) {
            return List.of();
        }
        List<ChatCitationView> views = new ArrayList<>(citations.size());
        for (int i = 0; i < citations.size(); i++) {
            views.add(toView(citations.get(i), i + 1));
        }
        return views;
    }

    public static ChatCitationView toView(Citation citation, int fallbackRank) {
        int rank = citation.getRank() > 0 ? citation.getRank() : fallbackRank;
        return new ChatCitationView(
                citation.getDocId(),
                citation.getTitle(),
                citation.getSectionPath(),
                citation.getClause(),
                citation.getSource(),
                citation.getVersion(),
                citation.getChunkIndex(),
                citation.getScore(),
                citation.getSnippet(),
                rank);
    }
}
