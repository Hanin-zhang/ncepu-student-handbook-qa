package com.ncepu.rag.security;

import com.ncepu.rag.dto.BannedWordView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.service.BannedWordService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.hamcrest.Matchers.containsStringIgnoringCase;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * P08 安全链用例（04 P08 验收 ①~⑤、⑥）。
 *
 * <p>必须用 {@code @SpringBootTest + MOCK + @AutoConfigureMockMvc}：
 * {@code @WebMvcTest} 或 standaloneSetup 不走 {@code SecurityFilterChain}，
 * 401/403 根本测不出来（P07 的控制器用例就是 standalone，只能验路由）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "app.hmac.key-id=k1",
        "app.hmac.secret=dummy-secret-for-test",
        "app.jwt.secret=0123456789abcdef0123456789abcdef",
        "app.rag.host=127.0.0.1",
        "app.rag.tls.ca-path=src/test/resources/tls/test-ca.crt",
        "app.cors.allowed-origins=http://localhost:5173"
})
@AutoConfigureMockMvc
class SecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    /** 管理端接口需要查库，这里只验安全链，服务层用 mock 顶替。 */
    @MockitoBean
    private BannedWordService bannedWordService;

    private String token(List<String> roles) {
        return "Bearer " + jwtService.issue(new AuthUser(1L, "u1", "u1", roles));
    }

    @Test
    @DisplayName("test_security_no_token_401：无 JWT 访问受保护路径 → 401 / 1002，且不建会话")
    void noToken401() throws Exception {
        mockMvc.perform(post("/api/chat"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1002))
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    @DisplayName("test_security_student_admin_403：学生 JWT 访问 /api/admin/** → 403 / 1003")
    void studentForbidden() throws Exception {
        mockMvc.perform(get("/api/admin/banned-words").header("Authorization", token(List.of("STUDENT"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1003));
    }

    @Test
    @DisplayName("test_security_admin_ok：管理员 JWT → 200")
    void adminOk() throws Exception {
        when(bannedWordService.list(anyInt(), anyInt(), any()))
                .thenReturn(new PageResult<BannedWordView>(List.of(), 0, 1, 20));

        mockMvc.perform(get("/api/admin/banned-words").header("Authorization", token(List.of("ADMIN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("test_security_no_session_created：任何响应都不出现过 JSESSIONID")
    void noSessionCreated() throws Exception {
        when(bannedWordService.list(anyInt(), anyInt(), any()))
                .thenReturn(new PageResult<BannedWordView>(List.of(), 0, 1, 20));

        mockMvc.perform(get("/api/admin/banned-words").header("Authorization", token(List.of("ADMIN"))))
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    @DisplayName("test_cors_preflight：OPTIONS 预检放行，且允许 X-Trace-Id（P11 前端依赖）")
    void corsPreflight() throws Exception {
        mockMvc.perform(options("/api/chat")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "authorization,x-trace-id"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Headers",
                        containsStringIgnoringCase("x-trace-id")));
    }

    @Test
    @DisplayName("test_password_bcrypt：BCrypt 生成 $2 前缀哈希，且可校验通过")
    void passwordBcrypt() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        String hash = encoder.encode("Passw0rd!");

        org.assertj.core.api.Assertions.assertThat(hash).startsWith("$2");
        org.assertj.core.api.Assertions.assertThat(encoder.matches("Passw0rd!", hash)).isTrue();
        org.assertj.core.api.Assertions.assertThat(encoder.matches("wrong", hash)).isFalse();
    }
}
