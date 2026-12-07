package com.ncepu.rag.service;

import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.dto.EmailLoginResp;
import com.ncepu.rag.entity.SysRole;
import com.ncepu.rag.entity.SysUser;
import com.ncepu.rag.mapper.SysRoleMapper;
import com.ncepu.rag.mapper.SysUserMapper;
import com.ncepu.rag.mapper.SysUserRoleMapper;
import com.ncepu.rag.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 邮箱登录：新邮箱自动注册为 STUDENT；已存在则直接登录。 */
class EmailAuthServiceTest {

    private EmailCodeService codes;
    private SysUserMapper userMapper;
    private SysUserRoleMapper userRoleMapper;
    private SysRoleMapper roleMapper;
    private JwtService jwtService;
    private EmailAuthService service;

    @BeforeEach
    void setUp() {
        codes = mock(EmailCodeService.class);
        userMapper = mock(SysUserMapper.class);
        userRoleMapper = mock(SysUserRoleMapper.class);
        roleMapper = mock(SysRoleMapper.class);
        jwtService = mock(JwtService.class);

        AppProperties props = mock(AppProperties.class);
        when(props.jwt()).thenReturn(new AppProperties.Jwt("0123456789abcdef0123456789abcdef", 7200, false));
        when(jwtService.issue(any())).thenReturn("token-xyz");
        // 注意转成 Object 再 valueOf：getArgument 是泛型，直接传会选中 valueOf(char[]) 重载
        when(codes.normalizeEmail(any())).thenAnswer(
                inv -> String.valueOf((Object) inv.getArgument(0)).toLowerCase(java.util.Locale.ROOT));

        service = new EmailAuthService(codes, userMapper, userRoleMapper, roleMapper,
                jwtService, mock(AuditService.class), props);
    }

    @Test
    @DisplayName("新邮箱 → 创建用户 + 绑定 STUDENT + 返回 newUser=true")
    void registersNewUser() {
        when(userMapper.selectOne(any())).thenReturn(null);
        SysRole student = new SysRole();
        student.setId(2L);
        student.setCode("STUDENT");
        when(roleMapper.selectOne(any())).thenReturn(student);
        doAnswer(inv -> {
            SysUser u = inv.getArgument(0);
            u.setId(99L);                 // 模拟自增回填
            return 1;
        }).when(userMapper).insert(any(SysUser.class));
        when(userRoleMapper.selectRoleCodesByUserId(99L)).thenReturn(List.of("STUDENT"));

        EmailLoginResp resp = service.loginOrRegister("Bob@ncepu.edu.cn", "123456", "t-1");

        ArgumentCaptor<SysUser> userCaptor = ArgumentCaptor.forClass(SysUser.class);
        verify(userMapper).insert(userCaptor.capture());
        SysUser created = userCaptor.getValue();
        assertThat(created.getEmail()).isEqualTo("bob@ncepu.edu.cn");
        assertThat(created.getUsername()).isEqualTo("bob@ncepu.edu.cn");
        assertThat(created.getDisplayName()).isEqualTo("bob");
        assertThat(created.getPasswordHash()).isNull();

        verify(userRoleMapper).insertRelation(99L, 2L);
        assertThat(resp.newUser()).isTrue();
        assertThat(resp.token()).isEqualTo("token-xyz");
        assertThat(resp.roles()).containsExactly("STUDENT");
    }

    @Test
    @DisplayName("已存在邮箱 → 不再插入用户，直接登录")
    void existingUserLogsIn() {
        SysUser existing = new SysUser();
        existing.setId(7L);
        existing.setEmail("bob@ncepu.edu.cn");
        existing.setUsername("bob@ncepu.edu.cn");
        existing.setDisplayName("bob");
        existing.setStatus(1);
        when(userMapper.selectOne(any())).thenReturn(existing);
        when(userRoleMapper.selectRoleCodesByUserId(7L)).thenReturn(List.of("STUDENT"));

        EmailLoginResp resp = service.loginOrRegister("bob@ncepu.edu.cn", "123456", "t-2");

        verify(userMapper, never()).insert(any(SysUser.class));
        assertThat(resp.newUser()).isFalse();
        assertThat(resp.token()).isNotEmpty();
    }
}
