package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.SessionCreateReq;
import com.ncepu.rag.dto.ChatCitationView;
import com.ncepu.rag.dto.MessageView;
import com.ncepu.rag.dto.Feedback;
import com.ncepu.rag.mapper.FeedbackMapper;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.dto.SessionCreatedResp;
import com.ncepu.rag.dto.SessionMemoryResp;
import com.ncepu.rag.dto.SessionModelResp;
import com.ncepu.rag.dto.SessionTitleResp;
import com.ncepu.rag.dto.SessionView;
import com.ncepu.rag.dto.SessionWindow;
import com.ncepu.rag.dto.SessionSummary;
import java.util.Base64;
import java.nio.charset.StandardCharsets;
import com.ncepu.rag.entity.ChatCitation;
import com.ncepu.rag.entity.ChatMessage;
import com.ncepu.rag.entity.ChatMessageStatus;
import com.ncepu.rag.entity.ChatRole;
import com.ncepu.rag.entity.ChatSession;
import com.ncepu.rag.mapper.ChatCitationMapper;
import com.ncepu.rag.mapper.ChatMessageMapper;
import com.ncepu.rag.mapper.ChatSessionMapper;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
    private final ChatMessageMapper messageMapper;
    private final ChatCitationMapper citationMapper;
    private final FeedbackMapper feedbackMapper;
    private final com.ncepu.rag.config.ModelCatalog modelCatalog;
    private final boolean memoryAvailable;

    public SessionService(ChatSessionMapper sessionMapper,
                          ChatMessageMapper messageMapper,
                          ChatCitationMapper citationMapper,
                          FeedbackMapper feedbackMapper,
                          com.ncepu.rag.config.ModelCatalog modelCatalog,
                          @Value("${MEMORY_GATEWAY_TOKEN:}") String memoryGatewayToken) {
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.citationMapper = citationMapper;
        this.feedbackMapper = feedbackMapper;
        this.modelCatalog = modelCatalog;
        this.memoryAvailable = !memoryGatewayToken.isEmpty();
    }

    /** R-05：新建会话，返回字符串形式的 sessionId。 */
    public SessionCreatedResp create(long userId, SessionCreateReq request) {
        SessionCreateReq req = request == null ? new SessionCreateReq(null, null, null) : request;
        boolean memoryEnabled = Boolean.TRUE.equals(req.memoryEnabled());
        requireAvailableMemory(memoryEnabled);

        ChatSession row = new ChatSession();
        row.setUserId(userId);
        String title = normalizeTitle(req.title());
        row.setTitle(title);
        // 用户在建会话时就指定了标题 → 视为 USER，后续不再自动生成
        row.setTitleSource(req.title() == null || req.title().isBlank() ? "AUTO" : "USER");
        String modelId = normalizeModelId(req.modelId());
        // P10：清单加载成功时按白名单校验；清单为空（配置缺失）时退化为不校验
        if (modelId != null && !modelCatalog.contains(modelId)) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "模型不存在或未启用：" + modelId);
        }
        row.setModelId(modelId);
        row.setMemoryEnabled(memoryEnabled);
        row.setDeleted(0);

        row.setUpdatedAt(LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
        sessionMapper.insert(row);
        if (row.getId() == null) {
            throw new ChatException(ErrorCodes.INTERNAL_ERROR, "会话创建失败：未返回主键");
        }
        return new SessionCreatedResp(String.valueOf(row.getId()), memoryEnabled, SessionSummary.of(row));
    }

    /**
     * R-04：我的会话列表，按最近活跃倒序。
     *
     * <p>分页用手工 LIMIT/OFFSET（项目未引入分页插件，与 P07 一致）。
     * {@code messageCount} 用一次 GROUP BY 批量取，避免每个会话查一次。
     */
    public PageResult<SessionView> list(long userId, int page, int size) {
        validatePage(page, size);

        long total = sessionMapper.selectCount(Wrappers.<ChatSession>query()
                .eq("user_id", userId)
                .eq("deleted", 0));
        if (total == 0) {
            return new PageResult<>(List.of(), 0, page, size);
        }

        List<ChatSession> rows = sessionMapper.selectList(Wrappers.<ChatSession>query()
                .eq("user_id", userId)
                .eq("deleted", 0)
                .orderByDesc("updated_at")
                .orderByDesc("id")
                .last("LIMIT " + size + " OFFSET " + (long) (page - 1) * size));
        if (rows == null || rows.isEmpty()) {
            return new PageResult<>(List.of(), total, page, size);
        }

        Map<Long, Long> counts = countMessages(rows.stream().map(ChatSession::getId).toList());
        List<SessionView> items = new ArrayList<>(rows.size());
        for (ChatSession row : rows) {
            items.add(new SessionView(
                    String.valueOf(row.getId()),
                    row.getTitle(),
                    row.getModelId(),
                    row.getUpdatedAt(),
                    counts.getOrDefault(row.getId(), 0L),
                    row.getTitleSource(),
                    Boolean.TRUE.equals(row.getMemoryEnabled())));
        }
        return new PageResult<>(items, total, page, size);
    }

    // 边界取返回页最后一条的快照。即使该记录移动、删除，下一页也不依赖重新查询它。
    private record Cursor(boolean pinned, LocalDateTime time, long id) {
        static Cursor decode(String raw) {
            if (raw == null || raw.isEmpty()) return null;
            try {
                if (raw.length() > 96) throw new IllegalArgumentException();
                String[] parts = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.US_ASCII)
                        .split("[|]", -1);
                if (parts.length != 3 || !List.of("P", "N").contains(parts[0]))
                    throw new IllegalArgumentException();
                long id = Long.parseLong(parts[2]);
                LocalDateTime time = LocalDateTime.parse(parts[1]);
                if (id <= 0 || time.getYear() < 1000 || time.getYear() > 9999) throw new IllegalArgumentException();
                return new Cursor(parts[0].equals("P"), time, id);
            } catch (IllegalArgumentException | java.time.DateTimeException bad) {
                throw new ChatException(ErrorCodes.PARAM_INVALID, "会话游标无效，请刷新列表");
            }
        }

        static String encode(SessionSummary row) {
            String boundary = (row.pinnedAt() == null ? "N|" + row.updatedAt() : "P|" + row.pinnedAt())
                    + "|" + row.sessionId();
            return Base64.getUrlEncoder().withoutPadding().encodeToString(boundary.getBytes(StandardCharsets.US_ASCII));
        }
    }

    // 同一页跨置顶与普通两个分组时使用相同快照。
    @org.springframework.transaction.annotation.Transactional(readOnly = true,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public SessionWindow window(long userId, String raw, int size) {
        validatePage(1, size);
        Cursor cursor = Cursor.decode(raw);
        List<SessionSummary> pinned = new ArrayList<>(), normal = new ArrayList<>();
        if (cursor == null || cursor.pinned()) {
            pinned.addAll(slice(userId, true, cursor, size + 1));
        }
        if (pinned.size() <= size) {
            normal.addAll(slice(userId, false, cursor, size + 1 - pinned.size()));
        }
        boolean more = pinned.size() + normal.size() > size;
        if (more) (normal.isEmpty() ? pinned : normal).removeLast();
        var lastGroup = normal.isEmpty() ? pinned : normal;
        return new SessionWindow(pinned, normal, more ? Cursor.encode(lastGroup.getLast()) : null, more);
    }

    private List<SessionSummary> slice(long userId, boolean pinned, Cursor cursor, int count) {
        String key = pinned ? "pinned_at" : "updated_at";
        var query = Wrappers.<ChatSession>query()
                .select("id", "title", "model_id", "updated_at", "title_source", "memory_enabled", "pinned_at")
                .eq("user_id", userId).eq("deleted", 0);
        if (pinned) query.isNotNull("pinned_at");
        else query.isNull("pinned_at");
        if (cursor != null && cursor.pinned() == pinned) {
            query.and(q -> q.lt(key, cursor.time())
                    .or(inner -> inner.eq(key, cursor.time()).lt("id", cursor.id())));
        }
        return sessionMapper.selectList(query.orderByDesc(key, "id").last("LIMIT " + count))
                .stream().map(SessionSummary::of).toList();
    }

    public SessionSummary pin(long id, long userId, Boolean pinned) {
        if (pinned == null) throw new ChatException(ErrorCodes.PARAM_INVALID, "请指定是否置顶");
        requireOwned(id, userId);
        var update = Wrappers.<ChatSession>update().eq("id", id).eq("user_id", userId)
                .eq("deleted", 0).setSql("updated_at = updated_at");
        if (pinned) update.isNull("pinned_at").setSql("pinned_at = CURRENT_TIMESTAMP(3)");
        else update.isNotNull("pinned_at").set("pinned_at", null);
        sessionMapper.update(null, update);
        return SessionSummary.of(requireOwned(id, userId));
    }

    public SessionMemoryResp getMemory(long sessionId, long userId) {
        ChatSession session = requireOwned(sessionId, userId);
        return new SessionMemoryResp(String.valueOf(sessionId), Boolean.TRUE.equals(session.getMemoryEnabled()));
    }

    public SessionMemoryResp updateMemory(long sessionId, long userId, Boolean enabled) {
        requireOwned(sessionId, userId);
        if (enabled == null) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "请指定 memoryEnabled");
        }
        requireAvailableMemory(enabled);
        sessionMapper.update(null, Wrappers.<ChatSession>update()
                .eq("id", sessionId)
                .eq("user_id", userId)
                .eq("deleted", 0)
                .setSql("updated_at = updated_at")
                .set("memory_enabled", enabled));
        return getMemory(sessionId, userId);
    }

    /**
     * 切换当前会话使用的模型：只更新 {@code chat_session.model_id}，不新建会话、不改标题。
     *
     * <p>历史消息各自的 {@code model_id} 不变，后续提问使用新模型。
     * 与改标题一致，不刷新 {@code updated_at}，避免切模型把会话顶到列表最前。
     */
    public SessionModelResp updateModel(long sessionId, long userId, String rawModelId) {
        requireOwned(sessionId, userId);
        String modelId = normalizeModelId(rawModelId);
        if (modelId == null) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "请指定模型");
        }
        if (!modelCatalog.contains(modelId)) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "模型不存在或未启用：" + modelId);
        }
        sessionMapper.update(null, Wrappers.<ChatSession>update()
                .eq("id", sessionId)
                .eq("user_id", userId)
                .eq("deleted", 0)
                .setSql("updated_at = updated_at")
                .set("model_id", modelId));
        return new SessionModelResp(String.valueOf(sessionId), modelId);
    }

    private void requireAvailableMemory(boolean enabled) {
        if (enabled && !memoryAvailable) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "服务暂未配置长期记忆");
        }
    }

    /**
     * R-26：用户手动改标题。改完置 {@code title_source='USER'}，自动生成永不覆盖。
     *
     * <p>不刷新 {@code updated_at}：改标题不应该把会话顶到列表最前面。
     */
    public SessionTitleResp updateTitle(long sessionId, long userId, String rawTitle) {
        requireOwned(sessionId, userId);
        String title = rawTitle == null ? "" : rawTitle.trim();
        if (title.isEmpty()) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "标题不能为空");
        }
        if (title.contains("\n") || title.contains("\r")) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "标题不能包含换行");
        }
        int length = title.codePointCount(0, title.length());
        if (length > MAX_TITLE_LEN) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "标题最多 " + MAX_TITLE_LEN + " 个字符");
        }
        sessionMapper.update(null, Wrappers.<ChatSession>update()
                .eq("id", sessionId)
                .eq("user_id", userId)
                .eq("deleted", 0)
                .setSql("updated_at = updated_at")
                .set("title", title)
                .set("title_source", "USER"));
        return new SessionTitleResp(String.valueOf(sessionId), title, "USER");
    }

    /**
     * R-06：会话内消息分页（含引用回显）。
     *
     * <p>先按 id 倒序取一页，再反转成正序返回：这样「翻到第 2 页」拿到的是更早的消息，
     * 但页内始终按时间正序展示，前端不用二次排序。
     */
    public PageResult<MessageView> messages(long sessionId, long userId, int page, int size) {
        validatePage(page, size);
        requireOwned(sessionId, userId);

        long total = messageMapper.selectCount(Wrappers.<ChatMessage>query()
                .eq("session_id", sessionId));
        if (total == 0) {
            return new PageResult<>(List.of(), 0, page, size);
        }

        List<ChatMessage> rows = messageMapper.selectList(Wrappers.<ChatMessage>query()
                .eq("session_id", sessionId)
                .orderByDesc("id")
                .last("LIMIT " + size + " OFFSET " + (long) (page - 1) * size));
        if (rows == null || rows.isEmpty()) {
            return new PageResult<>(List.of(), total, page, size);
        }
        // MyBatis 返回可变列表，但测试/未来实现可能给不可变列表：先拷贝再反转
        rows = new ArrayList<>(rows);
        Collections.reverse(rows);
        return new PageResult<>(views(rows, userId), total, page, size);
    }

    public List<MessageView> answers(long sessionId, long userId, List<Long> ids) {
        if (ids.isEmpty() || ids.size() > 50)
            throw new ChatException(ErrorCodes.PARAM_INVALID, "一次只能查询 1 至 50 条消息");
        requireOwned(sessionId, userId);
        var rows = messageMapper.selectList(Wrappers.<ChatMessage>query()
                .eq("session_id", sessionId).eq("user_id", userId)
                .eq("role", "ASSISTANT").in("id", ids));
        return views(rows, userId);
    }

    private List<MessageView> views(List<ChatMessage> rows, long userId) {
        // 轮询待审消息时无须读取引用或反馈。只为已发布的回答加载这些内容。
        List<Long> answers = rows.stream().filter(r -> ChatRole.ASSISTANT.name().equals(r.getRole())
                        && ChatMessageStatus.OK.name().equals(r.getStatus()))
                .map(ChatMessage::getId).toList();
        Map<Long, List<ChatCitationView>> citations = loadCitations(answers);
        Map<String, Feedback.State> feedback = new HashMap<>();
        if (!answers.isEmpty()) {
            feedbackMapper.states(userId, answers).forEach(f -> feedback.put(f.messageId(), f));
        }

        List<MessageView> items = new ArrayList<>(rows.size());
        for (ChatMessage row : rows) {
            items.add(new MessageView(
                    String.valueOf(row.getId()),
                    row.getRole(),
                    row.getContent(),
                    row.getStatus(),
                    row.getRefusalReason(),
                    row.getModelId(),
                    row.getLatencyMs(),
                    row.getCreatedAt(),
                    citations.getOrDefault(row.getId(), List.of()),
                    feedback.get(String.valueOf(row.getId()))));
        }
        return items;
    }

    /**
     * R-07：逻辑删除会话（{@code deleted=1}）。
     *
     * <p>行保留，历史消息不级联删除：P10 的问答日志/审计仍需要它们。
     * 重复删除第二次会因 {@code deleted=1} 被判 1004，符合「已删除即不存在」的口径。
     */
    public void softDelete(long sessionId, long userId) {
        requireOwned(sessionId, userId);
        sessionMapper.update(null, Wrappers.<ChatSession>update()
                .eq("id", sessionId)
                .eq("user_id", userId)
                .eq("deleted", 0)
                .set("deleted", 1));
    }

    private Map<Long, Long> countMessages(List<Long> sessionIds) {
        if (sessionIds.isEmpty()) {
            return Map.of();
        }
        List<Map<String, Object>> rows = messageMapper.selectMaps(Wrappers.<ChatMessage>query()
                .select("session_id AS sid", "COUNT(*) AS cnt")
                .in("session_id", sessionIds)
                .groupBy("session_id"));
        Map<Long, Long> counts = new HashMap<>();
        if (rows == null) {
            return counts;
        }
        for (Map<String, Object> row : rows) {
            Long sid = toLong(pick(row, "sid", "SID", "session_id", "SESSION_ID"));
            Long cnt = toLong(pick(row, "cnt", "CNT", "count(*)", "COUNT(*)"));
            if (sid != null && cnt != null) {
                counts.put(sid, cnt);
            }
        }
        return counts;
    }

    Map<Long, List<ChatCitationView>> loadCitations(List<Long> messageIds) {
        if (messageIds.isEmpty()) {
            return Map.of();
        }
        List<ChatCitation> rows = citationMapper.selectList(Wrappers.<ChatCitation>query()
                .in("message_id", messageIds)
                .orderByAsc("rank_no", "id"));
        Map<Long, List<ChatCitationView>> grouped = new HashMap<>();
        if (rows == null) {
            return grouped;
        }
        for (ChatCitation row : rows) {
            grouped.computeIfAbsent(row.getMessageId(), k -> new ArrayList<>())
                    .add(new ChatCitationView(
                            row.getDocId(), row.getTitle(), row.getSectionPath(), row.getClause(),
                            row.getSource(), row.getVersion(), row.getChunkIndex(),
                            row.getScore() == null ? null : row.getScore().floatValue(),
                            row.getSnippet(), row.getRankNo()));
        }
        return grouped;
    }

    private void validatePage(int page, int size) {
        if (page < 1) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "page 必须从 1 开始");
        }
        if (size < 1 || size > 100) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "size 必须在 1~100 之间");
        }
    }

    private static Object pick(Map<String, Object> row, String... keys) {
        for (String key : keys) {
            if (row.containsKey(key)) {
                return row.get(key);
            }
        }
        return null;
    }

    private static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException exc) {
            return null;
        }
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
    public boolean touch(long sessionId, String question, boolean autoTitleNeeded) {
        LocalDateTime now = LocalDateTime.now();
        if (autoTitleNeeded) {
            // 首问在消息事务内抢占默认标题。并发输家只更新活跃时间。
            String provisional = truncateCodePoints(question.trim(), TITLE_FROM_QUESTION_LEN);
            int claimed = sessionMapper.update(null, Wrappers.<ChatSession>update()
                    .eq("id", sessionId).eq("deleted", 0).eq("title_source", "AUTO")
                    .and(q -> q.isNull("title").or().eq("title", "").or().eq("title", DEFAULT_TITLE))
                    .set("updated_at", now).set("title", provisional));
            if (claimed == 1) return true;
        }
        sessionMapper.update(null, Wrappers.<ChatSession>update()
                .eq("id", sessionId).eq("deleted", 0).set("updated_at", now));
        return false;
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
