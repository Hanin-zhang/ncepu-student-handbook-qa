package com.ncepu.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ncepu.rag.entity.AuditLog;
import com.ncepu.rag.mapper.AuditLogMapper;
import com.ncepu.rag.security.AuthUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 04 P08 验收用例：test_audit_log_written / test_audit_log_no_secret。 */
class AuditServiceTest {

    private final AuditLogMapper mapper = mock(AuditLogMapper.class);
    private final AuditService service = new AuditService(mapper, new ObjectMapper());

    private AuditLog capture() {
        ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(mapper).insert(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("test_audit_log_written：登录成功写入 LOGIN / SUCCESS 且带 user_id")
    void loginSuccessWritten() {
        when(mapper.insert(any(AuditLog.class))).thenReturn(1);

        service.loginSuccess(new AuthUser(5L, "alice", "Alice", List.of("STUDENT")), "t-1");

        AuditLog entry = capture();
        assertThat(entry.getAction()).isEqualTo(AuditService.LOGIN);
        assertThat(entry.getResult()).isEqualTo("SUCCESS");
        assertThat(entry.getUserId()).isEqualTo(5L);
        assertThat(entry.getTraceId()).isEqualTo("t-1");
    }

    @Test
    @DisplayName("test_audit_log_no_secret：detail 只含用户名与原因，不含密码/密钥")
    void loginFailureHasNoSecret() {
        when(mapper.insert(any(AuditLog.class))).thenReturn(1);

        service.loginFailure("alice", "用户名或密码错误或账号不可用", "t-2");

        AuditLog entry = capture();
        assertThat(entry.getAction()).isEqualTo(AuditService.LOGIN_FAIL);
        assertThat(entry.getResult()).isEqualTo("FAIL");
        assertThat(entry.getUserId()).isNull();
        assertThat(entry.getDetail())
                .contains("alice")
                .doesNotContainIgnoringCase("password")
                .doesNotContainIgnoringCase("secret")
                .doesNotContainIgnoringCase("token");
    }
}
