package com.ncepu.rag.security;

import com.ncepu.rag.config.AppProperties;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 04 P08 验收用例：test_jwt_issue_parse / test_jwt_expired / test_jwt_tampered。 */
class JwtServiceTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    private static JwtService service(long expireSeconds) {
        AppProperties props = mock(AppProperties.class);
        when(props.jwt()).thenReturn(new AppProperties.Jwt(SECRET, expireSeconds, false));
        return new JwtService(props);
    }

    private static AuthUser alice() {
        return new AuthUser(7L, "alice", "Alice", List.of("STUDENT", "ADMIN"));
    }

    @Test
    @DisplayName("test_jwt_issue_parse：签发后可解出 userId / username / roles")
    void issueAndParse() {
        String token = service(3600).issue(alice());

        AuthUser parsed = service(3600).parse(token);

        assertThat(parsed.userId()).isEqualTo(7L);
        assertThat(parsed.username()).isEqualTo("alice");
        assertThat(parsed.roles()).containsExactly("STUDENT", "ADMIN");
    }

    @Test
    @DisplayName("test_jwt_expired：过期 Token 必须被拒绝（不因时钟误差放行）")
    void expiredTokenRejected() {
        // 用负的有效期签发，等价于「已过期」，避免依赖 sleep 制造时间差
        String token = service(-60).issue(alice());

        assertThatThrownBy(() -> service(3600).parse(token))
                .isInstanceOf(JwtException.class);
    }

    @Test
    @DisplayName("test_jwt_tampered：篡改签名后必须被拒绝")
    void tamperedTokenRejected() {
        String token = service(3600).issue(alice());
        // 改签名首字符，确保解码后的签名字节发生变化，避免只改到 Base64URL 尾部填充位。
        int start = token.lastIndexOf('.') + 1;
        String tampered = token.substring(0, start) + (token.charAt(start) == 'A' ? 'B' : 'A')
                + token.substring(start + 1);

        assertThatThrownBy(() -> service(3600).parse(tampered))
                .isInstanceOf(JwtException.class);
    }
}
