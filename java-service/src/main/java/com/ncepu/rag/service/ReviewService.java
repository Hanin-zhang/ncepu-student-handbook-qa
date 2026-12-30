package com.ncepu.rag.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.config.ReviewPolicy;
import com.ncepu.rag.dto.AnswerReview.*;
import com.ncepu.rag.dto.ChatCitationView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.grpc.Citation;
import com.ncepu.rag.mapper.ChatCitationMapper;
import com.ncepu.rag.mapper.ReviewMapper;
import com.ncepu.rag.sse.ChatEventMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

@Service
public class ReviewService {
    private final ReviewMapper reviews;
    private final ChatCitationMapper citations;
    private final ObjectMapper json;
    private final ReviewPolicy policy;
    private final TransactionTemplate tx;
    private final AuditService audit;

    public ReviewService(ReviewMapper reviews, ChatCitationMapper citations, ObjectMapper json,
                         ReviewPolicy policy, TransactionTemplate tx, AuditService audit) {
        this.reviews = reviews;
        this.citations = citations;
        this.json = json;
        this.policy = policy;
        this.tx = tx;
        this.audit = audit;
    }

    public boolean required() { return policy.mode() == 1; }

    public void enqueue(long id, String answer, List<Citation> sources, int latency) {
        if (answer == null || answer.isBlank()) throw new IllegalStateException("未生成可审核的回答");
        // 与历史回显共用同一种引用。原文按 docId 和 chunkIndex 在展开时查询。
        var evidence = ChatEventMapper.toViews(sources);
        String snapshot;
        try {
            snapshot = json.writeValueAsString(evidence);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("无法保存审核依据", ex);
        }
        tx.executeWithoutResult(t -> {
            if (reviews.markWaiting(id, latency) != 1 || reviews.insert(id, answer, snapshot) != 1)
                throw conflict();
        });
    }

    @Transactional(readOnly = true)
    public Queue list(Status status, int page, int size) {
        if (page < 1 || size < 1 || size > 100)
            throw new ChatException(ErrorCodes.PARAM_INVALID, "分页参数无效");
        long offset = (long) (page - 1) * size;
        long total = reviews.count(status);
        List<Item> items = offset >= total ? List.of() : status == Status.WAITING
                ? reviews.waiting(status, size, offset) : reviews.completed(status, size, offset);
        return new Queue(policy.mode(), policy.invalid(), reviews.stats(), new PageResult<>(items, total, page, size));
    }

    @Transactional(readOnly = true)
    public Detail detail(long id) {
        Item item = reviews.item(id);
        if (item == null) throw new ChatException(ErrorCodes.NOT_FOUND, "审核任务不存在");
        Draft draft = reviews.draft(id);
        return new Detail(item, draft.content(), evidence(draft));
    }

    public void decide(long id, long reviewer, Decision decision, String trace) {
        String note = decision.reason() == null ? "" : decision.reason().strip();
        if (decision.approve() == null || decision.version() < 1 || note.length() > 512
                || (!decision.approve() && note.isBlank()))
            throw new ChatException(ErrorCodes.PARAM_INVALID, "请确认审核结果，驳回时需填写原因，意见最多 512 字");
        Status result = decision.approve() ? Status.APPROVED : Status.REJECTED;
        tx.executeWithoutResult(t -> {
            if (reviews.decide(id, decision.version(), result, reviewer, note) != 1) throw conflict();
            if (!decision.approve()) {
                if (reviews.publish(id, "REFUSED", "本次回答未通过人工审核，请换个问法或联系相关部门。",
                        "REVIEW_REJECTED") != 1) throw conflict();
                reviews.enqueueSummary(id);
                return;
            }
            Draft draft = reviews.draft(id);
            var refs = evidence(draft);
            // 按固定顺序锁定引用来源，防止已撤下的依据在发布时被重新引用。
            for (String doc : refs.stream().map(ChatCitationView::docId).distinct().sorted().toList()) {
                if (reviews.availableSource(doc) == null)
                    throw new ChatException(ErrorCodes.STATE_CONFLICT, "引用文档已撤下或被替换，请驳回并重新提问");
            }
            if (reviews.publish(id, "OK", draft.content(), null) != 1) throw conflict();
            if (!refs.isEmpty()) citations.insert(ChatService.toCitationRows(id, refs));
            reviews.enqueueSummary(id);
        });
        audit.record(AuditService.ANSWER_REVIEW, reviewer, "CHAT_MESSAGE", Long.toString(id),
                "SUCCESS", Map.of("decision", result.name()), trace);
    }

    @Transactional(readOnly = true)
    public boolean canReadChunk(String task, String docId, int index) {
        if (task == null || !task.matches("[1-9][0-9]{0,18}")) return false;
        long id;
        try { id = Long.parseLong(task); }
        catch (NumberFormatException ex) { return false; }
        return reviews.item(id) != null && evidence(reviews.draft(id)).stream()
                .anyMatch(c -> c.docId().equals(docId) && c.chunkIndex() == index);
    }

    private List<ChatCitationView> evidence(Draft draft) {
        try {
            return json.readValue(draft.evidence(), new TypeReference<List<ChatCitationView>>() {});
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("读取审核快照失败", ex);
        }
    }

    private static ChatException conflict() {
        return new ChatException(ErrorCodes.STATE_CONFLICT, "任务已处理或会话已变化，请刷新审核列表");
    }
}
