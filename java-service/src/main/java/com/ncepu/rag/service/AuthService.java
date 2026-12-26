package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.dto.LoginReq;
import com.ncepu.rag.dto.CurrentUserResp;
import com.ncepu.rag.dto.LoginResp;
import com.ncepu.rag.dto.UpdateProfileReq;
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

    private final LoginActivity activity;

    public AuthService(SysUserMapper userMapper, SysUserRoleMapper userRoleMapper,
                       PasswordEncoder passwordEncoder, JwtService jwtService,
                       AppProperties properties, AuditService auditService, LoginActivity activity) {
        this.activity = activity;
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.properties = properties;
        this.auditService = auditService;
    }

    public LoginResp login(LoginReq request) {
        SysUser user = findByUsername(request.username());
        if (user == null || user.getStatus() == null || user.getStatus() != 1
                || user.getPasswordHash() == null
                || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            // 不区分「用户不存在 / 密码错误 / 账号禁用」，避免账号枚举。
            throw new AuthException(ErrorCodes.UNAUTHORIZED, "用户名或密码错误或账号不可用");
        }

        // BCrypt 不持有数据库连接。签发前复核校验期间可能变化的状态和密码版本。
        SysUser current = userMapper.selectById(user.getId());
        if (current == null || !Integer.valueOf(1).equals(current.getStatus())
                || !user.getPasswordHash().equals(current.getPasswordHash())) {
            throw new AuthException(ErrorCodes.UNAUTHORIZED, "用户名或密码错误或账号不可用");
        }
        user = current;
        List<String> roles = userRoleMapper.selectRoleCodesByUserId(user.getId());
        if (roles == null || roles.isEmpty()) {
            throw new AuthException(ErrorCodes.FORBIDDEN, "账号尚未分配角色，请联系管理员");
        }

        AuthUser principal = new AuthUser(user.getId(), user.getUsername(), user.getDisplayName(), roles);
        String token = jwtService.issue(principal);
        activity.record(user.getId());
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

    /** 当前用户信息：JWT 里不带 displayName/icon，必须回库取。 */
    @Transactional(readOnly = true)
    public CurrentUserResp me(Long userId) {
        SysUser user = userMapper.selectById(userId);
        if (user == null) {
            throw new AuthException(ErrorCodes.NOT_FOUND, "用户不存在");
        }
        List<String> roles = userRoleMapper.selectRoleCodesByUserId(userId);
        return new CurrentUserResp(user.getId(), user.getUsername(), user.getDisplayName(),
                user.getIcon(), null, roles == null ? List.of() : roles);
    }

    /**
     * 修改本人资料。两个字段分别判断：非空才更新，另一个保持原值；两个都空则 1001。
     */
    @Transactional
    public CurrentUserResp updateProfile(Long userId, UpdateProfileReq request) {
        String name = request.displayName() == null ? "" : request.displayName().trim();
        String icon = request.icon() == null ? "" : request.icon().trim();

        if (name.isEmpty() && icon.isEmpty()) {
            throw new AuthException(ErrorCodes.PARAM_INVALID, "头像或名字不能为空！");
        }

        LambdaUpdateWrapper<SysUser> update = new LambdaUpdateWrapper<SysUser>()
                .eq(SysUser::getId, userId);

        if (!name.isEmpty()) {
            if (name.length() > 64) {
                throw new AuthException(ErrorCodes.PARAM_INVALID, "名字最多 64 个字符");
            }
            update.set(SysUser::getDisplayName, name);
        }
        if (!icon.isEmpty()) {
            // 只允许写自己的头像目录，避免把 key 指到别人的文件或外链。
            String prefix = "avatars/" + userId + "/";
            if (!icon.startsWith(prefix) || icon.length() > 255 || icon.contains("..")) {
                throw new AuthException(ErrorCodes.PARAM_INVALID,
                        "头像地址非法，应为 " + prefix + "xxx");
            }
            update.set(SysUser::getIcon, icon);
        }

        int affected = userMapper.update(null, update);
        if (affected == 0) {
            throw new AuthException(ErrorCodes.NOT_FOUND, "用户不存在");
        }
        return me(userId);
    }

    private SysUser findByUsername(String username) {
        return userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, username)
                .last("LIMIT 1"));
    }
}
