package com.ncepu.rag.service;

import com.ncepu.rag.entity.EmailVerificationCode;
import com.ncepu.rag.mapper.EmailVerificationCodeMapper;
import com.ncepu.rag.security.AuthException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSender;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.Properties;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 验证码发送/校验的关键规则：冷却、格式、尝试次数、一次性。 */
class EmailCodeServiceTest {

    private EmailVerificationCodeMapper mapper;
    private JavaMailSender mailSender;
    private EmailCodeService service;

    @BeforeEach
    void setUp() {
        mapper = mock(EmailVerificationCodeMapper.class);
        mailSender = mock(JavaMailSender.class);
        // createMimeMessage 必须返回真实的 MimeMessage，否则 MimeMessageHelper 无法写入
        when(mailSender.createMimeMessage())
                .thenAnswer(inv -> new MimeMessage(Session.getInstance(new Properties())));
        // 参数顺序：mapper, mailSender, smtpUsername, enabled, from, fromName, ttl, cooldown, hourly, attempts
        service = new EmailCodeService(mapper, mailSender, "noreply@example.com", true,
                "noreply@example.com", "测试", 300, 60, 5, 5);
    }

    private EmailVerificationCode code(String hash, int attempts, LocalDateTime createdAt) {
        EmailVerificationCode c = new EmailVerificationCode();
        c.setId(1L);
        c.setEmail("alice@ncepu.edu.cn");
        c.setCodeHash(hash);
        c.setPurpose(EmailCodeService.PURPOSE_LOGIN);
        c.setAttempts(attempts);
        c.setUsed(0);
        c.setExpiresAt(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(5));
        c.setCreatedAt(createdAt);
        return c;
    }

    @Test
    @DisplayName("正常发送：落库一条未用码，并发出一封邮件（不含明文以外的敏感信息）")
    void sendOk() {
        when(mapper.selectOne(any())).thenReturn(null);
        when(mapper.selectCount(any())).thenReturn(0L);

        service.send("Alice@NCEPU.edu.cn", "10.0.0.1");

        ArgumentCaptor<EmailVerificationCode> captor = ArgumentCaptor.forClass(EmailVerificationCode.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getEmail()).isEqualTo("alice@ncepu.edu.cn");
        assertThat(captor.getValue().getCodeHash()).hasSize(64);
        verify(mailSender).send(any(MimeMessage.class));
    }

    @Test
    @DisplayName("60s 内重复发送 → 1005 限流")
    void cooldownRejected() {
        when(mapper.selectOne(any())).thenReturn(code("x", 0, LocalDateTime.now(ZoneOffset.UTC)));

        assertThatThrownBy(() -> service.send("alice@ncepu.edu.cn", "10.0.0.1"))
                .isInstanceOf(AuthException.class)
                .satisfies(e -> assertThat(((AuthException) e).getCode()).isEqualTo(1005));
        verify(mailSender, never()).send(any(MimeMessage.class));
    }

    @Test
    @DisplayName("验证码错误 → 1001，且 attempts + 1")
    void wrongCodeIncrementsAttempts() {
        when(mapper.selectOne(any())).thenReturn(code("not-the-hash", 0, LocalDateTime.now()));

        assertThatThrownBy(() -> service.verify("alice@ncepu.edu.cn", "123456"))
                .isInstanceOf(AuthException.class).hasMessageContaining("验证码错误或已过期");
        verify(mapper).update(any(), any());
    }

    @Test
    @DisplayName("格式不是 6 位数字 → 1001，且不查库")
    void badFormatRejected() {
        assertThatThrownBy(() -> service.verify("alice@ncepu.edu.cn", "12ab"))
                .isInstanceOf(AuthException.class).hasMessageContaining("格式");
        verify(mapper, never()).selectOne(any());
    }
}
