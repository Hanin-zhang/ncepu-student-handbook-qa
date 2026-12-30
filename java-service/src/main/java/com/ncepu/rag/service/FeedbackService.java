package com.ncepu.rag.service;

import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.Feedback.*;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.mapper.ChatMessageMapper;
import com.ncepu.rag.mapper.FeedbackMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

@Service
public class FeedbackService {
    private final FeedbackMapper mapper;
    private final ChatMessageMapper messages;
    private final SessionService sessions;
    private final TransactionTemplate tx;
    private final WritePool writes = new WritePool("feedback-writer", 2, 128);

    public FeedbackService(FeedbackMapper mapper, ChatMessageMapper messages, SessionService sessions,
                           TransactionTemplate tx) {
        this.mapper = mapper;
        this.messages = messages;
        this.sessions = sessions;
        this.tx = tx;
    }

    @PreDestroy void stop() { writes.close(); }

    public CompletableFuture<State> submit(long id, long user, Submission input) {
        if (input.rating() == null || input.version() < 0) throw invalid("请选择评价");
        String note = clean(input.note());
        if (input.rating() == Rating.HELPFUL && (input.reason() != null || note != null))
            throw invalid("有帮助无需填写原因");
        if (input.rating() == Rating.UNHELPFUL && input.reason() == null)
            throw invalid("请选择没帮助的原因");
        if (input.reason() == Reason.OTHER && note == null) throw invalid("请补充具体原因");
        Submission body = new Submission(input.rating(), input.reason(), note, input.version());
        return writes.submitConfirmed(() -> tx.execute(status -> save(id, user, body)));
    }

    private State save(long id, long user, Submission body) {
        if (mapper.lockAnswer(id, user) == null)
            throw new ChatException(ErrorCodes.NOT_FOUND, "回答不存在或暂时无法评价");
        State old = mapper.states(user, List.of(id)).stream().findFirst().orElse(null);
        if (old == null) {
            if (body.version() != 0) throw conflict();
            if (mapper.insert(id, user, body) != 1) throw conflict();
        } else {
            // 相同内容重放不改变版本、时间和处理结果。
            if (old.rating() == body.rating() && old.reason() == body.reason()
                    && Objects.equals(old.note(), body.note())) return old;
            if (old.handled() || mapper.revise(id, user, body) != 1) throw conflict();
        }
        return new State(Long.toString(id), body.rating(), body.reason(), body.note(), body.version() + 1, false);
    }

    @Transactional(readOnly = true)
    public PageResult<Item> list(int page, int size, Rating rating, Reason reason, Boolean handled) {
        if (page < 1 || size < 1 || size > 100) throw invalid("分页参数无效");
        long total = mapper.count(rating, reason, handled);
        long offset = (page - 1L) * size;
        return new PageResult<>(offset >= total ? List.of() : mapper.page(rating, reason, handled, size, offset),
                total, page, size);
    }

    @Transactional(readOnly = true)
    public Detail detail(long id) {
        Item item = mapper.find(id);
        if (item == null) throw new ChatException(ErrorCodes.NOT_FOUND, "反馈不存在");
        var answer = messages.selectById(id);
        return new Detail(item, answer.getContent(), answer.getModelId(),
                sessions.loadCitations(List.of(id)).getOrDefault(id, List.of()));
    }

    public CompletableFuture<Void> handle(long id, long admin, Handling input) {
        if (input.version() < 1) throw invalid("反馈版本无效");
        Handling body = new Handling(input.version(), clean(input.note()));
        return writes.submitConfirmed(() -> {
            if (mapper.handle(id, admin, body) != 1) throw conflict();
            return null;
        });
    }

    private static String clean(String value) {
        if (value == null || value.isBlank()) return null;
        String note = value.strip();
        if (note.length() > 500) throw invalid("说明请控制在 500 字以内");
        return note;
    }

    private static ChatException invalid(String message) {
        return new ChatException(ErrorCodes.PARAM_INVALID, message);
    }

    private static ChatException conflict() {
        return new ChatException(ErrorCodes.STATE_CONFLICT, "反馈已变更或已处理，请刷新后查看");
    }
}
