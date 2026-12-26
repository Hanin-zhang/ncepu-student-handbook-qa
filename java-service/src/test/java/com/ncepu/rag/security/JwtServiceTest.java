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
        return new JwtService(props, true, 3, false, "KICK_OLDEST");
    }

    private static AuthUser alice() {
        return new AuthUser(7L, "alice", "Alice", List.of("STUDENT", "ADMIN"));
    }

    @Test
    @DisplayName("test_jwt_issue_parse：签发后可解出 userId / username / roles")
    void issueAndParse() {
        var jwt = service(3600);
        String token = jwt.issue(alice());
        AuthUser parsed = jwt.parse(token);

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

    @Test
    void loginOrderLogoutAndRestart() {
        var jwt = service(3600);
        var a = jwt.issue(alice());
        var b = jwt.issue(alice());
        var c = jwt.issue(alice());
        jwt.parse(a);
        var d = jwt.issue(alice());
        assertThatThrownBy(() -> jwt.parse(a)).isInstanceOf(JwtService.SessionEnded.class);
        jwt.revokeAuthorizationHeader("Bearer " + c);
        assertThatThrownBy(() -> jwt.parse(c)).isInstanceOf(JwtException.class);
        jwt.issue(alice());
        jwt.parse(b);
        jwt.parse(d);
        assertThatThrownBy(() -> service(3600).parse(b)).isInstanceOf(JwtService.SessionEnded.class);
    }

    @Test
    void concurrentSigninsShareThreeSlots() {
        var jwt = service(3600);
        var tokens = java.util.stream.IntStream.range(0, 50).parallel().mapToObj(i -> jwt.issue(alice())).toList();
        assertThat(tokens.stream().filter(t -> {
            try { jwt.parse(t); return true; } catch (JwtService.SessionEnded invalid) { return false; }
        }).count()).isEqualTo(3);
    }

    @Test
    void rejectNewOnlyAffectsThatUserAndLogoutReleasesSlot() {
        var props = mock(AppProperties.class);
        when(props.jwt()).thenReturn(new AppProperties.Jwt(SECRET, 3600, false));
        var jwt = new JwtService(props, true, 1, false, "REJECT_NEW");
        String first = jwt.issue(alice());
        var bob = new AuthUser(8L, "bob", "Bob", List.of("STUDENT"));
        String other = jwt.issue(bob);
        assertThatThrownBy(() -> jwt.issue(alice())).isInstanceOf(AuthException.class);
        jwt.parse(first);
        jwt.revokeAuthorizationHeader("Bearer " + first);
        jwt.parse(jwt.issue(alice()));
        jwt.parse(other);
    }
}
