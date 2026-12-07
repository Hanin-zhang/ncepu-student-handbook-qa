package com.ncepu.rag.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ncepu.rag.entity.SysRole;
import com.ncepu.rag.entity.SysUser;
import com.ncepu.rag.mapper.SysRoleMapper;
import com.ncepu.rag.mapper.SysUserMapper;
import com.ncepu.rag.mapper.SysUserRoleMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** 可选的一次性管理员引导：仅在显式设置 P08_ADMIN_USERNAME/P08_ADMIN_PASSWORD 时创建。 */
@Component
public class P08AdminBootstrapRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(P08AdminBootstrapRunner.class);

    private final Environment environment;
    private final SysUserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final PasswordEncoder passwordEncoder;
    private final TransactionTemplate transactionTemplate;

    public P08AdminBootstrapRunner(Environment environment, SysUserMapper userMapper,
                                   SysRoleMapper roleMapper, SysUserRoleMapper userRoleMapper,
                                   PasswordEncoder passwordEncoder,
                                   TransactionTemplate transactionTemplate) {
        this.environment = environment;
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.userRoleMapper = userRoleMapper;
        this.passwordEncoder = passwordEncoder;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        String username = environment.getProperty("P08_ADMIN_USERNAME", "").trim();
        String password = environment.getProperty("P08_ADMIN_PASSWORD", "");
        if (username.isBlank() && password.isBlank()) {
            log.info("P08 管理员引导未启用（未设置 P08_ADMIN_USERNAME/P08_ADMIN_PASSWORD）");
            return;
        }
        if (username.isBlank() || password.isBlank()) {
            throw new IllegalStateException("P08_ADMIN_USERNAME 与 P08_ADMIN_PASSWORD 必须同时设置");
        }
        if (username.length() > 64 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("管理员用户名最多 64 字符，密码 UTF-8 长度不能超过 72 字节（BCrypt 限制）");
        }

        transactionTemplate.executeWithoutResult(status -> {
            SysUser existing = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getUsername, username).last("LIMIT 1"));
            if (existing != null) {
                log.info("P08 管理员账号已存在，跳过初始化：username={}", username);
                return;
            }
            SysRole adminRole = roleMapper.selectOne(new LambdaQueryWrapper<SysRole>()
                    .eq(SysRole::getCode, "ADMIN").last("LIMIT 1"));
            if (adminRole == null) {
                throw new IllegalStateException("sys_role 中不存在 ADMIN，请先执行 p08_auth.sql");
            }

            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            SysUser user = new SysUser();
            user.setUsername(username);
            user.setPasswordHash(passwordEncoder.encode(password));
            // display_name 默认等于 username，后续可由用户在页面自行修改
            user.setDisplayName(username);
            user.setStatus(1);
            user.setCreatedAt(now);
            user.setUpdatedAt(now);
            userMapper.insert(user);
            userRoleMapper.insertRelation(user.getId(), adminRole.getId());
            log.info("P08 管理员账号初始化成功：username={}", username);
        });
    }
}
