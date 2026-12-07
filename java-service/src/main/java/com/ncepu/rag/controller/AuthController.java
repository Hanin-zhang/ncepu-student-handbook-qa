package com.ncepu.rag.controller;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.CurrentUserResp;
import com.ncepu.rag.dto.EmailCodeReq;
import com.ncepu.rag.dto.EmailLoginReq;
import com.ncepu.rag.dto.EmailLoginResp;
import com.ncepu.rag.service.EmailAuthService;
import com.ncepu.rag.service.EmailCodeService;
import com.ncepu.rag.service.AvatarService;
import com.ncepu.rag.dto.LoginReq;
import com.ncepu.rag.dto.UpdateProfileReq;
import com.ncepu.rag.dto.LoginResp;
import com.ncepu.rag.security.AuthException;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.security.CurrentUser;
import com.ncepu.rag.security.JwtService;
import com.ncepu.rag.service.AuditService;
import com.ncepu.rag.service.AuthService;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.RestController;

/** 登录、当前用户与可选登出接口（R-01 ~ R-03）。 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService authService;
    private final JwtService jwtService;
    private final AuditService auditService;
    private final EmailCodeService emailCodeService;
    private final EmailAuthService emailAuthService;
    private final AvatarService avatarService;

    public AuthController(AuthService authService, JwtService jwtService, AuditService auditService,
                          EmailCodeService emailCodeService, EmailAuthService emailAuthService,
                          AvatarService avatarService) {
        this.authService = authService;
        this.jwtService = jwtService;
        this.auditService = auditService;
        this.emailCodeService = emailCodeService;
        this.emailAuthService = emailAuthService;
        this.avatarService = avatarService;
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
        // JWT 不含 displayName/icon，回库取一次（主键查询）；URL 由存储实现按 key 生成。
        CurrentUserResp me = authService.me(user.userId());
        return ApiResponse.ok(me.withIconUrl(avatarService.publicUrl(me.icon())), traceId(httpRequest));
    }

    /** R-21：修改本人资料（displayName / icon 各自可选，非空才更新）。 */
    @PutMapping("/me")
    public ApiResponse<CurrentUserResp> updateMe(@RequestBody UpdateProfileReq request,
                                                 HttpServletRequest httpRequest) {
        AuthUser current = CurrentUser.require();
        CurrentUserResp saved = authService.updateProfile(current.userId(), request);
        CurrentUserResp updated = saved.withIconUrl(avatarService.publicUrl(saved.icon()));
        String trace = traceId(httpRequest);
        java.util.List<String> fields = new java.util.ArrayList<>();
        if (request.displayName() != null && !request.displayName().isBlank()) fields.add("displayName");
        if (request.icon() != null && !request.icon().isBlank()) fields.add("icon");
        auditService.profileUpdated(current.userId(), fields, trace);
        return ApiResponse.ok(updated, trace);
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(
            @RequestHeader(value = "Authorization", required = false) String authorization) {
        jwtService.revokeAuthorizationHeader(authorization);
        return ResponseEntity.noContent().build();
    }

    /** 发送邮箱验证码（登录即注册共用）。 */
    @PostMapping("/email/code")
    public ApiResponse<Void> sendEmailCode(@RequestBody EmailCodeReq request,
                                           HttpServletRequest httpRequest) {
        emailCodeService.send(request.email(), clientIp(httpRequest));
        return ApiResponse.ok(null, traceId(httpRequest));
    }

    /** 邮箱 + 验证码登录；邮箱不存在则自动注册为 STUDENT。 */
    @PostMapping("/email/login")
    public ApiResponse<EmailLoginResp> loginByEmail(@RequestBody EmailLoginReq request,
                                                    HttpServletRequest httpRequest) {
        String trace = traceId(httpRequest);
        return ApiResponse.ok(emailAuthService.loginOrRegister(
                request.email(), request.code(), request.username(), request.password(), trace), trace);
    }

    /** 上传头像：存储后返回 object key，前端再调 PUT /api/auth/me 落库。 */
    @PostMapping(value = "/me/avatar", consumes = "multipart/form-data")
    public ApiResponse<java.util.Map<String, String>> uploadAvatar(
            @RequestParam("file") MultipartFile file) {
        AuthUser current = CurrentUser.require();
        String key = avatarService.upload(current.userId(), file);
        java.util.Map<String, String> data = new java.util.LinkedHashMap<>();
        data.put("icon", key);
        String url = avatarService.publicUrl(key);
        if (url != null) {
            data.put("iconUrl", url);
        }
        return ApiResponse.ok(data, null);
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private String traceId(HttpServletRequest request) {
        return TraceId.fromRequest(request);
    }
}
