package com.ncepu.rag.dto;

import java.time.LocalDateTime;
import java.util.List;

public final class AnswerReview {
    private AnswerReview() {}

    public enum Status { WAITING, APPROVED, REJECTED }

    public record Decision(Boolean approve, int version, String reason) {}
    public record Item(String messageId, String question, String modelId, String status, int version,
                       LocalDateTime createdAt, LocalDateTime reviewedAt, String reviewer, String reason) {}
    public record Draft(String content, String evidence) {}
    public record Detail(Item item, String answer, List<ChatCitationView> citations) {}
    public record Stats(long waiting, long approved, long rejected, Long averageSeconds) {}
    public record Queue(int mode, boolean configWarning, Stats stats, PageResult<Item> tasks) {}
}
