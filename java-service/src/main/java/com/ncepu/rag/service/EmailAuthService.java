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

import org.springframework.transaction.support.TransactionTemplate;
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
    private final org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    private final LoginActivity activity;
    private final TransactionTemplate transactions;

    public EmailAuthService(EmailCodeService codeService, SysUserMapper userMapper,
                            SysUserRoleMapper userRoleMapper, SysRoleMapper roleMapper,
                            JwtService jwtService, AuditService auditService,
                            AppProperties properties,
                            org.springframework.security.crypto.password.PasswordEncoder passwordEncoder, LoginActivity activity,
                            TransactionTemplate transactions) {
        this.transactions = transactions;
        this.activity = activity;
        this.codeService = codeService;
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.roleMapper = roleMapper;
        this.jwtService = jwtService;
        this.auditService = auditService;
        this.properties = properties;
        this.passwordEncoder = passwordEncoder;
    }

    public EmailLoginResp loginOrRegister(String rawEmail, String code, String traceId) {
        return loginOrRegister(rawEmail, code, null, null, traceId);
    }

    /**
     * 邮箱验证码登录 / 注册。
     *
     * @param rawUsername 注册时可选用户名；空表示用户跳过（用邮箱当用户名）
     * @param rawPassword 注册时可选密码；空表示用户跳过（该账号只能用验证码登录）
     */
    public EmailLoginResp loginOrRegister(String rawEmail, String code,
                                          String rawUsername, String rawPassword, String traceId) {
        codeService.verify(rawEmail, code);
        String email = codeService.normalizeEmail(rawEmail);

        SysUser user = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getEmail, email).last("LIMIT 1"));
        boolean created = false;
        if (user == null) {
            // 已存在的邮箱不走这里：验证码登录不允许顺带改用户名/密码
            user = register(email, rawUsername, rawPassword);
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
        activity.record(user.getId());
        auditService.loginSuccess(principal, traceId);
        log.info("邮箱登录成功 user_id={} created={}", user.getId(), created);
        return new EmailLoginResp(token, properties.jwt().expireSeconds(), roles,
                user.getDisplayName(), created);
    }

    /**
     * 注册：插入 sys_user + 绑定 STUDENT。
     * 并发下同一个邮箱可能同时注册，靠 uk_email 兜底，冲突后回查即可。
     */
    private SysUser register(String email, String rawUsername, String rawPassword) {
        // 参数校验放在最前：否则"缺角色"之类的环境问题会掩盖用户填错的内容
        boolean customUsername = rawUsername != null && !rawUsername.trim().isEmpty();
        String username = normalizeOptionalUsername(rawUsername, email);
        String passwordHash = hashOptionalPassword(rawPassword);

        // 预检用户名：只为给出准确报错（邮箱冲突 vs 用户名冲突）。
        // 正确性仍由 uk_username / uk_email 兜底——预检与插入之间永远有窗口。
        if (customUsername) {
            Long taken = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getUsername, username));
            if (taken != null && taken > 0) {
                throw new AuthException(ErrorCodes.DUPLICATE_RESOURCE, "用户名已被占用，请换一个或留空");
            }
        }

        SysRole student = roleMapper.selectOne(new LambdaQueryWrapper<SysRole>()
                .eq(SysRole::getCode, DEFAULT_ROLE).last("LIMIT 1"));
        if (student == null) {
            throw new AuthException(ErrorCodes.INTERNAL_ERROR, "缺少 STUDENT 角色，请先初始化角色数据");
        }

        SysUser user = new SysUser();
        user.setEmail(email);
        user.setUsername(username);
        user.setPasswordHash(passwordHash);
        user.setDisplayName(customUsername ? username : displayNameFrom(email));
        user.setStatus(1);
        try {
            // 注册用户与默认角色共同提交，BCrypt 和普通登录不占用该事务。
            transactions.executeWithoutResult(tx -> {
                userMapper.insert(user);
                userRoleMapper.insertRelation(user.getId(), student.getId());
            });
        } catch (DuplicateKeyException ex) {
            SysUser existing = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getEmail, email).last("LIMIT 1"));
            if (existing != null) {
                return existing;
            }
            // 邮箱没占用，那就是用户名被别人用了
            throw new AuthException(ErrorCodes.DUPLICATE_RESOURCE, "用户名已被占用，请换一个或留空");
        }

        return user;
    }

    /** 可选用户名：空 → 用邮箱；非空则 trim 校验后使用。 */
    private String normalizeOptionalUsername(String rawUsername, String email) {
        String username = rawUsername == null ? "" : rawUsername.trim();
        if (username.isEmpty()) {
            return usernameFrom(email);
        }
        if (username.length() > 64) {
            throw new AuthException(ErrorCodes.PARAM_INVALID, "用户名最多 64 个字符");
        }
        if (username.chars().anyMatch(Character::isWhitespace)) {
            throw new AuthException(ErrorCodes.PARAM_INVALID, "用户名不能包含空白字符");
        }
        return username;
    }

    /**
     * 可选密码：空 → 不设密码（该账号只能验证码登录）；
     * 非空 → BCrypt 存储。BCrypt 只认前 72 字节，超长直接拒绝而不是静默截断。
     */
    private String hashOptionalPassword(String rawPassword) {
        String password = rawPassword == null ? "" : rawPassword;
        if (password.isEmpty()) {
            return null;
        }
        int bytes = password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        if (bytes < 8) {
            throw new AuthException(ErrorCodes.PARAM_INVALID, "密码至少 8 个字符");
        }
        if (bytes > 72) {
            throw new AuthException(ErrorCodes.PARAM_INVALID, "密码过长（不超过 72 字节）");
        }
        return passwordEncoder.encode(password);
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
