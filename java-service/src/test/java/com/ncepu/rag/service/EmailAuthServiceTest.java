package com.ncepu.rag.service;

import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.dto.EmailLoginResp;
import com.ncepu.rag.entity.SysRole;
import com.ncepu.rag.entity.SysUser;
import com.ncepu.rag.mapper.SysRoleMapper;
import com.ncepu.rag.mapper.SysUserMapper;
import com.ncepu.rag.mapper.SysUserRoleMapper;
import com.ncepu.rag.security.AuthException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
    private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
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

        passwordEncoder = mock(org.springframework.security.crypto.password.PasswordEncoder.class);
        when(passwordEncoder.encode(any())).thenReturn("$2a$10$hashed");
        service = new EmailAuthService(codes, userMapper, userRoleMapper, roleMapper,
                jwtService, mock(AuditService.class), props, passwordEncoder, mock(LoginActivity.class), TestTransactions.template());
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

    @Test
    @DisplayName("注册时填了 username+password → 用户名按填写值，密码落 BCrypt 哈希")
    void registerWithCustomUsernameAndPassword() {
        when(userMapper.selectOne(any())).thenReturn(null);
        SysRole student = new SysRole();
        student.setId(2L);
        when(roleMapper.selectOne(any())).thenReturn(student);
        doAnswer(inv -> {
            SysUser u = inv.getArgument(0);
            u.setId(88L);
            return 1;
        }).when(userMapper).insert(any(SysUser.class));
        when(userRoleMapper.selectRoleCodesByUserId(88L)).thenReturn(List.of("STUDENT"));

        service.loginOrRegister("bob@ncepu.edu.cn", "123456", " bob_01 ", "Passw0rd!", "t-3");

        ArgumentCaptor<SysUser> captor = ArgumentCaptor.forClass(SysUser.class);
        verify(userMapper).insert(captor.capture());
        assertThat(captor.getValue().getUsername()).isEqualTo("bob_01");
        assertThat(captor.getValue().getDisplayName()).isEqualTo("bob_01");
        assertThat(captor.getValue().getPasswordHash()).isEqualTo("$2a$10$hashed");
    }

    @Test
    @DisplayName("只填密码不填用户名 → 用户名回落为邮箱，密码仍生效（可用邮箱+密码登录）")
    void passwordWithoutUsernameUsesEmail() {
        when(userMapper.selectOne(any())).thenReturn(null);
        SysRole student = new SysRole();
        student.setId(2L);
        when(roleMapper.selectOne(any())).thenReturn(student);
        doAnswer(inv -> {
            SysUser u = inv.getArgument(0);
            u.setId(77L);
            return 1;
        }).when(userMapper).insert(any(SysUser.class));
        when(userRoleMapper.selectRoleCodesByUserId(77L)).thenReturn(List.of("STUDENT"));

        service.loginOrRegister("bob@ncepu.edu.cn", "123456", "", "Passw0rd!", "t-4");

        ArgumentCaptor<SysUser> captor = ArgumentCaptor.forClass(SysUser.class);
        verify(userMapper).insert(captor.capture());
        assertThat(captor.getValue().getUsername()).isEqualTo("bob@ncepu.edu.cn");
        assertThat(captor.getValue().getPasswordHash()).isEqualTo("$2a$10$hashed");
    }

    @Test
    @DisplayName("密码太短或超长 → 1001（BCrypt 只认 72 字节，超长直接拒绝）")
    void passwordLengthValidated() {
        when(userMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.loginOrRegister("bob@ncepu.edu.cn", "123456", "bob", "123456", "t-5"))
                .isInstanceOf(AuthException.class).hasMessageContaining("8");
        assertThatThrownBy(() -> service.loginOrRegister("bob@ncepu.edu.cn", "123456", "bob", "x".repeat(73), "t-6"))
                .isInstanceOf(AuthException.class).hasMessageContaining("72");
    }

    @Test
    @DisplayName("邮箱已存在时传 username/password 被忽略（不能借验证码登录改别人账号）")
    void existingUserIgnoresProfileFields() {
        SysUser existing = new SysUser();
        existing.setId(7L);
        existing.setEmail("bob@ncepu.edu.cn");
        existing.setUsername("bob@ncepu.edu.cn");
        existing.setDisplayName("bob");
        existing.setStatus(1);
        when(userMapper.selectOne(any())).thenReturn(existing);
        when(userRoleMapper.selectRoleCodesByUserId(7L)).thenReturn(List.of("STUDENT"));

        service.loginOrRegister("bob@ncepu.edu.cn", "123456", "hacker", "Passw0rd!", "t-7");

        verify(userMapper, never()).insert(any(SysUser.class));
        verify(passwordEncoder, never()).encode(any());
        verify(passwordEncoder, never()).encode(any());
    }

    @Test
    @DisplayName("用户名已被占用 → 1007，且不落库（预检要给出准确报错）")
    void usernameTakenRejected() {
        when(userMapper.selectOne(any())).thenReturn(null);       // 邮箱未注册
        when(userMapper.selectCount(any())).thenReturn(1L);       // 用户名已存在

        assertThatThrownBy(() -> service.loginOrRegister(
                "bob@ncepu.edu.cn", "123456", "taken_name", null, "t-8"))
                .isInstanceOf(AuthException.class)
                .hasMessageContaining("用户名已被占用")
                .satisfies(e -> assertThat(((AuthException) e).getCode()).isEqualTo(1007));

        verify(userMapper, never()).insert(any(SysUser.class));
    }

    @Test
    @DisplayName("跳过命名时 username=完整邮箱（可直接用邮箱+密码登录）")
    void skippedUsernameIsFullEmail() {
        when(userMapper.selectOne(any())).thenReturn(null);
        when(userMapper.selectCount(any())).thenReturn(0L);
        SysRole student = new SysRole();
        student.setId(2L);
        when(roleMapper.selectOne(any())).thenReturn(student);
        doAnswer(inv -> {
            SysUser u = inv.getArgument(0);
            u.setId(66L);
            return 1;
        }).when(userMapper).insert(any(SysUser.class));
        when(userRoleMapper.selectRoleCodesByUserId(66L)).thenReturn(List.of("STUDENT"));

        service.loginOrRegister("bob@ncepu.edu.cn", "123456", null, null, "t-9");

        ArgumentCaptor<SysUser> captor = ArgumentCaptor.forClass(SysUser.class);
        verify(userMapper).insert(captor.capture());
        assertThat(captor.getValue().getUsername()).isEqualTo("bob@ncepu.edu.cn");
        assertThat(captor.getValue().getDisplayName()).isEqualTo("bob");   // 展示名仍取邮箱前缀，好看
        assertThat(captor.getValue().getPasswordHash()).isNull();
    }
}
