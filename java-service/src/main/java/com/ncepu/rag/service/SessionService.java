package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.SessionCreateReq;
import com.ncepu.rag.dto.SessionCreatedResp;
import com.ncepu.rag.entity.ChatSession;
import com.ncepu.rag.mapper.ChatSessionMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 会话创建与归属校验（P09，R-05 / FR-35 / FR-37）。
 *
 * <p>P09 只交付「新建会话 + 归属校验」；会话列表 R-04、消息分页 R-06、删除 R-07
 * 在 P10。这里先把归属校验收敛成一个方法，P10 的列表/详情/删除直接复用，
 * 避免每个入口各写一遍 {@code user_id} 比较。
 *
 * <p><b>模型选择</b>：{@code modelId} 是会话级、内部 id，P09 只做长度校验。
 * 白名单在 Python 的 {@code config/models.yaml}，P10 的 {@code GET /api/chat/models}
 * 上线后再在写入侧补校验。
 */
@Service
public class SessionService {

    private static final int MAX_TITLE_LEN = 128;
    private static final int MAX_MODEL_ID_LEN = 64;
    private static final int TITLE_FROM_QUESTION_LEN = 50;
    private static final String DEFAULT_TITLE = "新会话";

    private final ChatSessionMapper sessionMapper;

    public SessionService(ChatSessionMapper sessionMapper) {
        this.sessionMapper = sessionMapper;
    }

    /** R-05：新建会话，返回字符串形式的 sessionId。 */
    public SessionCreatedResp create(long userId, SessionCreateReq request) {
        SessionCreateReq req = request == null ? new SessionCreateReq(null, null) : request;

        ChatSession row = new ChatSession();
        row.setUserId(userId);
        row.setTitle(normalizeTitle(req.title()));
        row.setModelId(normalizeModelId(req.modelId()));
        row.setDeleted(0);

        sessionMapper.insert(row);
        if (row.getId() == null) {
            throw new ChatException(ErrorCodes.INTERNAL_ERROR, "会话创建失败：未返回主键");
        }
        return new SessionCreatedResp(String.valueOf(row.getId()));
    }

    /**
     * 归属校验：会话不存在/已删除 → 1004；存在但属于别人 → 1003。
     *
     * <p>两者分开报，是为了让前端能区分「会话被删了」与「不是你的会话」；
     * P11 的 R-06 文档也是这个口径。
     */
    public ChatSession requireOwned(long sessionId, long userId) {
        ChatSession session = sessionMapper.selectById(sessionId);
        if (session == null || (session.getDeleted() != null && session.getDeleted() != 0)) {
            throw new ChatException(ErrorCodes.NOT_FOUND, "会话不存在：id=" + sessionId);
        }
        if (session.getUserId() == null || session.getUserId() != userId) {
            throw new ChatException(ErrorCodes.FORBIDDEN, "无权访问该会话");
        }
        return session;
    }

    /**
     * 提问时刷新会话活跃时间；标题为空则取首问前 {@value #TITLE_FROM_QUESTION_LEN} 个码点。
     *
     * <p>用字符串列名而不是 Lambda，便于服务层脱离 Spring 上下文做单测
     * （与 P05 的状态更新同一理由）。
     */
    public void touch(long sessionId, String question, boolean titleMissing) {
        var wrapper = Wrappers.<ChatSession>update()
                .eq("id", sessionId)
                .set("updated_at", LocalDateTime.now());
        if (titleMissing) {
            wrapper.set("title", truncateCodePoints(question == null ? "" : question.trim(),
                    TITLE_FROM_QUESTION_LEN));
        }
        sessionMapper.update(null, wrapper);
    }

    // ------------------------------------------------------------------ 内部

    private String normalizeTitle(String raw) {
        String title = raw == null ? "" : raw.trim();
        if (title.isEmpty()) {
            return DEFAULT_TITLE;
        }
        return truncateCodePoints(title, MAX_TITLE_LEN);
    }

    private String normalizeModelId(String raw) {
        String modelId = raw == null ? "" : raw.trim();
        if (modelId.isEmpty()) {
            return null;
        }
        if (modelId.codePointCount(0, modelId.length()) > MAX_MODEL_ID_LEN) {
            throw new ChatException(ErrorCodes.PARAM_INVALID,
                    "modelId 长度不能超过 " + MAX_MODEL_ID_LEN);
        }
        return modelId;
    }

    /** 按码点截断，避免把 emoji/代理对切成半个字符。 */
    static String truncateCodePoints(String text, int maxCodePoints) {
        if (text == null) {
            return null;
        }
        int count = text.codePointCount(0, text.length());
        if (count <= maxCodePoints) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, maxCodePoints));
    }
}
