package com.ncepu.rag.controller;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.CurrentUserResp;
import com.ncepu.rag.dto.LoginReq;
import com.ncepu.rag.dto.LoginResp;
import com.ncepu.rag.security.AuthException;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.security.JwtService;
import com.ncepu.rag.service.AuditService;
import com.ncepu.rag.service.AuthService;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 登录、当前用户与可选登出接口（R-01 ~ R-03）。 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService authService;
    private final JwtService jwtService;
    private final AuditService auditService;

    public AuthController(AuthService authService, JwtService jwtService, AuditService auditService) {
        this.authService = authService;
        this.jwtService = jwtService;
        this.auditService = auditService;
    }

    @PostMapping("/login")
    public ApiResponse<LoginResp> login(@Valid @RequestBody LoginReq request, HttpServletRequest httpRequest) {
        String trace = traceId(httpRequest);
        try {
            return ApiResponse.ok(authService.login(request), trace);
        } catch (AuthException ex) {
            // 失败必须在事务外留痕：AuthService.login 是 @Transactional，
            // 在里面写审计会随 AuthException 一起回滚，导致「失败没记录」。
            auditService.loginFailure(request.username(), ex.getMessage(), trace);
            throw ex;
        }
    }

    @GetMapping("/me")
    public ApiResponse<CurrentUserResp> me(@AuthenticationPrincipal AuthUser user,
                                           HttpServletRequest httpRequest) {
        return ApiResponse.ok(new CurrentUserResp(user.userId(), user.username(), user.roles()),
                traceId(httpRequest));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        jwtService.revokeAuthorizationHeader(authorization);
        return ResponseEntity.noContent().build();
    }

    private String traceId(HttpServletRequest request) {
        return TraceId.fromRequest(request);
    }
}
