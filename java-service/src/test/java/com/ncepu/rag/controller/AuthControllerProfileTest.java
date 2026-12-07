package com.ncepu.rag.controller;

import com.ncepu.rag.dto.UpdateProfileReq;
import com.ncepu.rag.security.AuthException;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.security.CurrentUser;
import com.ncepu.rag.security.JwtService;
import com.ncepu.rag.service.AuditService;
import com.ncepu.rag.service.AvatarService;
import com.ncepu.rag.service.EmailAuthService;
import com.ncepu.rag.service.EmailCodeService;
import com.ncepu.rag.service.AuthService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** R-21 的 HTTP 语义：两个字段都空时返回 400 / 1001 与统一文案。 */
class AuthControllerProfileTest {

    private AuthService authService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        authService = mock(AuthService.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new AuthController(authService, mock(JwtService.class),
                        mock(AuditService.class), mock(EmailCodeService.class),
                        mock(EmailAuthService.class), mock(AvatarService.class)))
                .setControllerAdvice(new AuthControllerExceptionHandler())
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        new AuthUser(1L, "alice", null, List.of("STUDENT")), null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("两个字段都空 → 400 / 1001「头像或名字不能为空！」")
    void bothEmptyReturns400() throws Exception {
        when(authService.updateProfile(eq(1L), any(UpdateProfileReq.class)))
                .thenThrow(new AuthException(1001, "头像或名字不能为空！"));

        mockMvc.perform(put("/api/auth/me")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"\",\"icon\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(1001))
                .andExpect(jsonPath("$.message").value("头像或名字不能为空！"));
    }
}
