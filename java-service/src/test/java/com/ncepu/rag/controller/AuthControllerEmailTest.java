package com.ncepu.rag.controller;

import com.ncepu.rag.security.AuthException;
import com.ncepu.rag.security.JwtService;
import com.ncepu.rag.service.AuditService;
import com.ncepu.rag.service.AuthService;
import com.ncepu.rag.service.AvatarService;
import com.ncepu.rag.service.EmailAuthService;
import com.ncepu.rag.service.EmailCodeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** R-22 限流响应：429 + Retry-After 头 + data.retryAfterSeconds（前端倒计时用）。 */
class AuthControllerEmailTest {

    private EmailCodeService emailCodeService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        emailCodeService = mock(EmailCodeService.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new AuthController(mock(AuthService.class), mock(JwtService.class),
                        mock(AuditService.class), emailCodeService, mock(EmailAuthService.class),
                        mock(AvatarService.class)))
                .setControllerAdvice(new AuthControllerExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("冷却中 → 429 / 1005，带 Retry-After 与 retryAfterSeconds")
    void cooldownReturnsRetryAfter() throws Exception {
        doThrow(new AuthException(1005, "验证码发送过于频繁，请稍后再试", 42))
                .when(emailCodeService).send(any(), any());

        mockMvc.perform(post("/api/auth/email/code")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@b.com\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "42"))
                .andExpect(jsonPath("$.code").value(1005))
                .andExpect(jsonPath("$.data.retryAfterSeconds").value(42));
    }

    @Test
    @DisplayName("非限流错误不带 Retry-After（避免前端误判为可重试）")
    void otherErrorsHaveNoRetryAfter() throws Exception {
        doThrow(new AuthException(1001, "邮箱格式不正确"))
                .when(emailCodeService).send(any(), any());

        mockMvc.perform(post("/api/auth/email/code")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"bad\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(header().doesNotExist("Retry-After"))
                .andExpect(jsonPath("$.code").value(1001));
    }
}
