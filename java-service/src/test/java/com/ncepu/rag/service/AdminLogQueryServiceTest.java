package com.ncepu.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ncepu.rag.dto.AuditLogView;
import com.ncepu.rag.dto.ChatLogView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.entity.AuditLog;
import com.ncepu.rag.entity.ChatMessage;
import com.ncepu.rag.entity.SysUser;
import com.ncepu.rag.mapper.AuditLogMapper;
import com.ncepu.rag.mapper.ChatMessageMapper;
import com.ncepu.rag.mapper.SysUserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** P10：R-14 问答日志 / R-20 审计日志。 */
class AdminLogQueryServiceTest {

    private ChatMessageMapper messageMapper;
    private SysUserMapper userMapper;
    private AuditLogMapper auditLogMapper;
    private AdminLogQueryService service;

    @BeforeEach
    void setUp() {
        messageMapper = mock(ChatMessageMapper.class);
        userMapper = mock(SysUserMapper.class);
        auditLogMapper = mock(AuditLogMapper.class);
        service = new AdminLogQueryService(messageMapper, userMapper, auditLogMapper,
                new ObjectMapper());
    }

    @Test
    @DisplayName("R-14：ASSISTANT 行回填同 trace 的提问与用户名，refused 是状态的布尔投影")
    void chatLogsJoinQuestionAndUser() {
        when(messageMapper.selectCount(any())).thenReturn(2L);
        ChatMessage refused = assistant(11L, 7L, 3L, "REFUSED", "t-1", 88);
        ChatMessage ok = assistant(12L, 8L, 3L, "OK", "t-2", 120);
        when(messageMapper.selectList(any())).thenReturn(List.of(ok, refused));
        when(messageMapper.selectList(any())).thenReturn(List.of(ok, refused));
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(user(7L, "alice"), user(8L, "bob")));

        // 第二次 selectList 是"取提问"，需要按调用顺序返回不同结果
        when(messageMapper.selectList(any()))
                .thenReturn(List.of(ok, refused))                       // 第 1 次：日志页
                .thenReturn(List.of(question("t-1", "转专业条件"), question("t-2", "宿舍规定")));

        PageResult<ChatLogView> page = service.chatLogs(1, 20, null, null, null, null);

        assertThat(page.items()).hasSize(2);
        // 列表按 id 倒序：ok(t-2) 在前、refused(t-1) 在后
        assertThat(page.items().get(0).question()).isEqualTo("宿舍规定");
        assertThat(page.items().get(0).username()).isEqualTo("bob");
        assertThat(page.items().get(0).refused()).isFalse();
        assertThat(page.items().get(1).question()).isEqualTo("转专业条件");
        assertThat(page.items().get(1).username()).isEqualTo("alice");
        assertThat(page.items().get(1).refused()).isTrue();
    }

    @Test
    @DisplayName("R-14：非法分页/时间格式 → 1001，且不查库")
    void chatLogsRejectsInvalidParams() {
        assertThatThrownBy(() -> service.chatLogs(0, 20, null, null, null, null))
                .isInstanceOf(ChatException.class).hasMessageContaining("page");
        assertThatThrownBy(() -> service.chatLogs(1, 20, null, null, "2026/12/08", null))
                .isInstanceOf(ChatException.class).hasMessageContaining("from");

        verify(messageMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("时间解析：日期按当天首尾，ISO 日期时间原样")
    void parseTimeBoundaries() {
        assertThat(service.parseFrom("2026-12-08")).isEqualTo(LocalDateTime.of(2026, 12, 8, 0, 0));
        assertThat(service.parseTo("2026-12-08").toLocalTime()).isEqualTo(java.time.LocalTime.MAX);
        assertThat(service.parseFrom("2026-12-08T10:30")).isEqualTo(LocalDateTime.of(2026, 12, 8, 10, 30));
        assertThat(service.parseFrom(null)).isNull();
    }

    @Test
    @DisplayName("R-20：detail 解析成对象；脏数据退化为字符串而不是 500")
    void auditDetailParsed() {
        when(auditLogMapper.selectCount(any())).thenReturn(2L);
        AuditLog good = audit(1L, "LOGIN", "{\"username\":\"alice\"}");
        AuditLog broken = audit(2L, "PROFILE_UPDATE", "not-json");
        when(auditLogMapper.selectList(any())).thenReturn(List.of(good, broken));

        PageResult<AuditLogView> page = service.auditLogs(1, 20, "login", null, null, null);

        assertThat(page.items().get(0).detail()).isInstanceOf(Map.class);
        Map<?, ?> parsed = (Map<?, ?>) page.items().get(0).detail();
        assertThat(parsed.get("username")).isEqualTo("alice");
        assertThat(page.items().get(1).detail()).isEqualTo("not-json");
    }

    @Test
    @DisplayName("R-20：空结果短路，不再查明细")
    void auditEmptyShortCircuits() {
        when(auditLogMapper.selectCount(any())).thenReturn(0L);

        PageResult<AuditLogView> page = service.auditLogs(1, 20, null, null, null, null);

        assertThat(page.items()).isEmpty();
        verify(auditLogMapper, never()).selectList(any());
    }

    private ChatMessage assistant(long id, long userId, long sessionId, String status,
                                  String trace, int latency) {
        ChatMessage row = new ChatMessage();
        row.setId(id);
        row.setUserId(userId);
        row.setSessionId(sessionId);
        row.setRole("ASSISTANT");
        row.setStatus(status);
        row.setTraceId(trace);
        row.setLatencyMs(latency);
        row.setCreatedAt(LocalDateTime.now());
        return row;
    }

    private ChatMessage question(String trace, String content) {
        ChatMessage row = new ChatMessage();
        row.setRole("USER");
        row.setTraceId(trace);
        row.setContent(content);
        return row;
    }

    private SysUser user(long id, String username) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        return user;
    }

    private AuditLog audit(long id, String action, String detail) {
        AuditLog row = new AuditLog();
        row.setId(id);
        row.setAction(action);
        row.setResult("SUCCESS");
        row.setDetail(detail);
        row.setCreatedAt(LocalDateTime.now());
        return row;
    }
}
