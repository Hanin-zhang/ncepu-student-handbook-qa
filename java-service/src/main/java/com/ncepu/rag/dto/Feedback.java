package com.ncepu.rag.dto;

import java.time.LocalDateTime;
import java.util.List;

public final class Feedback {
    private Feedback() {}

    public enum Rating { HELPFUL, UNHELPFUL }
    public enum Reason { INCORRECT, CITATION, INCOMPLETE, UNRESOLVED, OTHER }

    public record Submission(Rating rating, Reason reason, String note, int version) {}
    public record Handling(int version, String note) {}

    // 学生消息列表只回显本人评价及处理状态，不返回管理备注。
    public record State(String messageId, Rating rating, Reason reason, String note,
                        int version, boolean handled) {}

    public record Item(String messageId, String username, String question, Rating rating,
                       Reason reason, String note, int version, LocalDateTime updatedAt,
                       LocalDateTime handledAt, String handler, String handlingNote) {}

    public record Detail(Item item, String answer, String modelId, List<ChatCitationView> citations) {}
}
