package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.dto.LoginReq;
import com.ncepu.rag.dto.LoginResp;
import com.ncepu.rag.entity.SysUser;
import com.ncepu.rag.mapper.SysUserMapper;
import com.ncepu.rag.mapper.SysUserRoleMapper;
import com.ncepu.rag.security.AuthException;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.security.JwtService;
import com.ncepu.rag.common.ErrorCodes;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/** 登录、用户身份加载与 JWT 签发（FR-01）。 */
@Service
public class AuthService {
    private final SysUserMapper userMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AppProperties properties;
    private final AuditService auditService;

    public AuthService(SysUserMapper userMapper, SysUserRoleMapper userRoleMapper,
                       PasswordEncoder passwordEncoder, JwtService jwtService,
                       AppProperties properties, AuditService auditService) {
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.properties = properties;
        this.auditService = auditService;
    }

    @Transactional
    public LoginResp login(LoginReq request) {
        SysUser user = findByUsername(request.username());
        if (user == null || user.getStatus() == null || user.getStatus() != 1
                || user.getPasswordHash() == null
                || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            // 不区分「用户不存在 / 密码错误 / 账号禁用」，避免账号枚举。
            throw new AuthException(ErrorCodes.UNAUTHORIZED, "用户名或密码错误或账号不可用");
        }

        List<String> roles = userRoleMapper.selectRoleCodesByUserId(user.getId());
        if (roles == null || roles.isEmpty()) {
            throw new AuthException(ErrorCodes.FORBIDDEN, "账号尚未分配角色，请联系管理员");
        }

        AuthUser principal = new AuthUser(user.getId(), user.getUsername(), user.getDisplayName(), roles);
        String token = jwtService.issue(principal);
        userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
                .eq(SysUser::getId, user.getId())
                .set(SysUser::getLastLoginAt, LocalDateTime.now(ZoneOffset.UTC)));

        // 登录成功留痕：此时事务内的写库已全部完成，审计失败也不影响返回（AuditService 内部吞异常）。
        auditService.loginSuccess(principal, null);

        return new LoginResp(token, properties.jwt().expireSeconds(), roles, user.getDisplayName());
    }

    @Transactional(readOnly = true)
    public AuthUser loadByUsername(String username) {
        SysUser user = findByUsername(username);
        if (user == null || user.getStatus() == null || user.getStatus() != 1) return null;
        List<String> roles = userRoleMapper.selectRoleCodesByUserId(user.getId());
        return new AuthUser(user.getId(), user.getUsername(), user.getDisplayName(), roles);
    }

    private SysUser findByUsername(String username) {
        return userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, username)
                .last("LIMIT 1"));
    }
}
