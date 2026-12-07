package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.dto.EmailLoginResp;
import com.ncepu.rag.entity.SysRole;
import com.ncepu.rag.entity.SysUser;
import com.ncepu.rag.mapper.SysRoleMapper;
import com.ncepu.rag.mapper.SysUserMapper;
import com.ncepu.rag.mapper.SysUserRoleMapper;
import com.ncepu.rag.security.AuthException;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.security.JwtService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * 邮箱验证码登录：已存在则登录，不存在则注册为 STUDENT。
 *
 * <p>注册时 {@code username = email}（邮箱已限制 ≤128，超出 64 则截断后加序号），
 * {@code password_hash = NULL}（只能用验证码登录，符合"邮箱注册无密码"的设定），
 * {@code display_name} 默认取邮箱前缀。
 */
@Service
public class EmailAuthService {
    private static final Logger log = LoggerFactory.getLogger(EmailAuthService.class);
    /** 一期唯一的注册角色。 */
    public static final String DEFAULT_ROLE = "STUDENT";

    private final EmailCodeService codeService;
    private final SysUserMapper userMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final SysRoleMapper roleMapper;
    private final JwtService jwtService;
    private final AuditService auditService;
    private final AppProperties properties;

    public EmailAuthService(EmailCodeService codeService, SysUserMapper userMapper,
                            SysUserRoleMapper userRoleMapper, SysRoleMapper roleMapper,
                            JwtService jwtService, AuditService auditService,
                            AppProperties properties) {
        this.codeService = codeService;
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.roleMapper = roleMapper;
        this.jwtService = jwtService;
        this.auditService = auditService;
        this.properties = properties;
    }

    public EmailLoginResp loginOrRegister(String rawEmail, String code, String traceId) {
        codeService.verify(rawEmail, code);
        String email = codeService.normalizeEmail(rawEmail);

        SysUser user = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getEmail, email).last("LIMIT 1"));
        boolean created = false;
        if (user == null) {
            user = register(email);
            created = true;
        }
        if (user.getStatus() == null || user.getStatus() != 1) {
            throw new AuthException(ErrorCodes.FORBIDDEN, "账号已被禁用，请联系管理员");
        }

        List<String> roles = userRoleMapper.selectRoleCodesByUserId(user.getId());
        if (roles == null || roles.isEmpty()) {
            throw new AuthException(ErrorCodes.FORBIDDEN, "账号尚未分配角色，请联系管理员");
        }

        AuthUser principal = new AuthUser(user.getId(), user.getUsername(), user.getDisplayName(), roles);
        String token = jwtService.issue(principal);
        auditService.loginSuccess(principal, traceId);
        log.info("邮箱登录成功 user_id={} created={}", user.getId(), created);
        return new EmailLoginResp(token, properties.jwt().expireSeconds(), roles,
                user.getDisplayName(), created);
    }

    /**
     * 注册：插入 sys_user + 绑定 STUDENT。
     * 并发下同一个邮箱可能同时注册，靠 uk_email 兜底，冲突后回查即可。
     */
    private SysUser register(String email) {
        SysRole student = roleMapper.selectOne(new LambdaQueryWrapper<SysRole>()
                .eq(SysRole::getCode, DEFAULT_ROLE).last("LIMIT 1"));
        if (student == null) {
            throw new AuthException(ErrorCodes.INTERNAL_ERROR, "缺少 STUDENT 角色，请先初始化角色数据");
        }

        SysUser user = new SysUser();
        user.setEmail(email);
        user.setUsername(usernameFrom(email));
        user.setPasswordHash(null);
        user.setDisplayName(displayNameFrom(email));
        user.setStatus(1);
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException ex) {
            SysUser existing = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getEmail, email).last("LIMIT 1"));
            if (existing != null) {
                return existing;
            }
            throw new AuthException(ErrorCodes.DUPLICATE_RESOURCE, "该账号已存在，请直接登录");
        }

        // Mapper 只提供 insertRelation（INSERT IGNORE），并发重复绑定不会报错
        userRoleMapper.insertRelation(user.getId(), student.getId());

        user.setLastLoginAt(LocalDateTime.now(ZoneOffset.UTC));
        return user;
    }

    /** username 有 64 字符上限；邮箱超长时截断并补短哈希，避免撞唯一键。 */
    private String usernameFrom(String email) {
        if (email.length() <= 64) {
            return email;
        }
        String suffix = Integer.toHexString(email.hashCode());
        return email.substring(0, 64 - suffix.length() - 1) + "_" + suffix;
    }

    private String displayNameFrom(String email) {
        String local = email.substring(0, email.indexOf('@'));
        return local.length() <= 64 ? local : local.substring(0, 64);
    }
}
