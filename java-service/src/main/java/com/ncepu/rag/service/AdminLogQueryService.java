package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.AuditLogView;
import com.ncepu.rag.dto.ChatLogView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.entity.AuditLog;
import com.ncepu.rag.entity.ChatMessage;
import com.ncepu.rag.entity.ChatMessageStatus;
import com.ncepu.rag.entity.ChatRole;
import com.ncepu.rag.entity.SysUser;
import com.ncepu.rag.mapper.AuditLogMapper;
import com.ncepu.rag.mapper.ChatMessageMapper;
import com.ncepu.rag.mapper.SysUserMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 管理端日志查询（P10：R-14 问答日志 / R-20 审计日志）。
 *
 * <p>两条都是只读分页，刻意放在一个新服务里：`ChatService` 管写入链路，
 * `AuditService` 管异步落库，读侧不应反过来依赖它们。
 *
 * <p><b>时间参数</b>：`from`/`to` 接受 `2026-12-08`（按当天 00:00:00 / 23:59:59.999 解释）
 * 或 ISO 日期时间 `2026-12-08T10:00`。这是 P11 标 ⚠️ 的那一项，P10 定为 ISO。
 */
@Service
public class AdminLogQueryService {

    private final ChatMessageMapper messageMapper;
    private final SysUserMapper userMapper;
    private final AuditLogMapper auditLogMapper;
    private final ObjectMapper objectMapper;

    public AdminLogQueryService(ChatMessageMapper messageMapper, SysUserMapper userMapper,
                                AuditLogMapper auditLogMapper, ObjectMapper objectMapper) {
        this.messageMapper = messageMapper;
        this.userMapper = userMapper;
        this.auditLogMapper = auditLogMapper;
        this.objectMapper = objectMapper;
    }

    /** R-14：以 ASSISTANT 行为主，回填同 trace 的提问与用户名。 */
    @Transactional(readOnly = true)
    public PageResult<ChatLogView> chatLogs(int page, int size, Boolean refused,
                                            Long userId, String from, String to) {
        validatePage(page, size);
        LocalDateTime fromAt = parseFrom(from);
        LocalDateTime toAt = parseTo(to);

        var query = Wrappers.<ChatMessage>query()
                .eq("role", ChatRole.ASSISTANT.name())
                .eq(userId != null, "user_id", userId)
                .ge(fromAt != null, "created_at", fromAt)
                .lt(toAt != null, "created_at", toAt);
        if (Boolean.TRUE.equals(refused)) {
            query.eq("status", ChatMessageStatus.REFUSED.name());
        } else if (Boolean.FALSE.equals(refused)) {
            query.ne("status", ChatMessageStatus.REFUSED.name());
        }

        long total = messageMapper.selectCount(query);
        if (total == 0) {
            return new PageResult<>(List.of(), 0, page, size);
        }

        List<ChatMessage> rows = messageMapper.selectList(Wrappers.<ChatMessage>query()
                .eq("role", ChatRole.ASSISTANT.name())
                .eq(userId != null, "user_id", userId)
                .ge(fromAt != null, "created_at", fromAt)
                .lt(toAt != null, "created_at", toAt)
                .eq(Boolean.TRUE.equals(refused), "status", ChatMessageStatus.REFUSED.name())
                .ne(Boolean.FALSE.equals(refused), "status", ChatMessageStatus.REFUSED.name())
                .orderByDesc("id")
                .last("LIMIT " + size + " OFFSET " + (long) (page - 1) * size));
        if (rows == null || rows.isEmpty()) {
            return new PageResult<>(List.of(), total, page, size);
        }

        Map<String, String> questions = loadQuestions(rows.stream()
                .map(ChatMessage::getTraceId).filter(t -> t != null && !t.isBlank()).toList());
        Map<Long, String> usernames = loadUsernames(rows.stream()
                .map(ChatMessage::getUserId).filter(id -> id != null).distinct().toList());

        List<ChatLogView> items = new ArrayList<>(rows.size());
        for (ChatMessage row : rows) {
            boolean isRefused = ChatMessageStatus.REFUSED.name().equals(row.getStatus());
            items.add(new ChatLogView(
                    String.valueOf(row.getId()),
                    row.getUserId(),
                    usernames.get(row.getUserId()),
                    row.getSessionId() == null ? null : String.valueOf(row.getSessionId()),
                    questions.get(row.getTraceId()),
                    row.getStatus(),
                    isRefused,
                    row.getLatencyMs(),
                    row.getTraceId(),
                    row.getCreatedAt()));
        }
        return new PageResult<>(items, total, page, size);
    }

    /** R-20：审计日志，按时间倒序；{@code detail} 解析成对象返回。 */
    @Transactional(readOnly = true)
    public PageResult<AuditLogView> auditLogs(int page, int size, String action,
                                              Long userId, String from, String to) {
        validatePage(page, size);
        String actionFilter = action == null || action.isBlank()
                ? null : action.trim().toUpperCase(Locale.ROOT);
        LocalDateTime fromAt = parseFrom(from);
        LocalDateTime toAt = parseTo(to);

        long total = auditLogMapper.selectCount(Wrappers.<AuditLog>query()
                .eq(actionFilter != null, "action", actionFilter)
                .eq(userId != null, "user_id", userId)
                .ge(fromAt != null, "created_at", fromAt)
                .lt(toAt != null, "created_at", toAt));
        if (total == 0) {
            return new PageResult<>(List.of(), 0, page, size);
        }

        List<AuditLog> rows = auditLogMapper.selectList(Wrappers.<AuditLog>query()
                .eq(actionFilter != null, "action", actionFilter)
                .eq(userId != null, "user_id", userId)
                .ge(fromAt != null, "created_at", fromAt)
                .lt(toAt != null, "created_at", toAt)
                .orderByDesc("id")
                .last("LIMIT " + size + " OFFSET " + (long) (page - 1) * size));
        if (rows == null || rows.isEmpty()) {
            return new PageResult<>(List.of(), total, page, size);
        }

        List<AuditLogView> items = new ArrayList<>(rows.size());
        for (AuditLog row : rows) {
            items.add(new AuditLogView(
                    String.valueOf(row.getId()),
                    row.getAction(),
                    row.getResult(),
                    row.getUserId(),
                    row.getResourceType(),
                    row.getResourceId(),
                    parseDetail(row.getDetail()),
                    row.getIp(),
                    row.getUserAgent(),
                    row.getTraceId(),
                    row.getCreatedAt()));
        }
        return new PageResult<>(items, total, page, size);
    }

    // ------------------------------------------------------------------ 辅助

    private Map<String, String> loadQuestions(List<String> traceIds) {
        if (traceIds.isEmpty()) {
            return Map.of();
        }
        List<ChatMessage> users = messageMapper.selectList(Wrappers.<ChatMessage>query()
                .eq("role", ChatRole.USER.name())
                .in("trace_id", traceIds));
        Map<String, String> questions = new HashMap<>();
        if (users != null) {
            for (ChatMessage user : users) {
                questions.putIfAbsent(user.getTraceId(), user.getContent());
            }
        }
        return questions;
    }

    private Map<Long, String> loadUsernames(List<Long> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        List<SysUser> users = userMapper.selectBatchIds(userIds);
        Map<Long, String> names = new HashMap<>();
        if (users != null) {
            for (SysUser user : users) {
                names.put(user.getId(), user.getUsername());
            }
        }
        return names;
    }

    /** detail 是写入时序列化的 JSON；解析失败说明历史脏数据，退化为原字符串而不是让接口 500。 */
    Object parseDetail(String detail) {
        if (detail == null || detail.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(detail, Object.class);
        } catch (Exception exc) {
            return detail;
        }
    }

    /** 日期（当天起点）或 ISO 日期时间；空 → null。 */
    LocalDateTime parseFrom(String raw) {
        String value = blankToNull(raw);
        if (value == null) {
            return null;
        }
        try {
            return LocalDate.parse(value).atStartOfDay();
        } catch (DateTimeParseException ignored) {
            // 继续尝试日期时间
        }
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException exc) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "from 格式非法，应为 yyyy-MM-dd 或 ISO 日期时间");
        }
    }

    /** 日期按当天 23:59:59.999 解释（配合查询用 {@code <} 实现闭区间）。 */
    LocalDateTime parseTo(String raw) {
        String value = blankToNull(raw);
        if (value == null) {
            return null;
        }
        try {
            return LocalDate.parse(value).atTime(LocalTime.MAX);
        } catch (DateTimeParseException ignored) {
            // 继续尝试日期时间
        }
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException exc) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "to 格式非法，应为 yyyy-MM-dd 或 ISO 日期时间");
        }
    }

    private void validatePage(int page, int size) {
        if (page < 1) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "page 必须从 1 开始");
        }
        if (size < 1 || size > 100) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "size 必须在 1~100 之间");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
