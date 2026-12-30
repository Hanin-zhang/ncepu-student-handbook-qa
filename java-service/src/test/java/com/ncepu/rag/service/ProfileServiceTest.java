package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.ncepu.rag.config.AppProperties;
import com.ncepu.rag.dto.CurrentUserResp;
import com.ncepu.rag.dto.UpdateProfileReq;
import com.ncepu.rag.entity.SysUser;
import com.ncepu.rag.mapper.SysUserMapper;
import com.ncepu.rag.mapper.SysUserRoleMapper;
import com.ncepu.rag.security.AuthException;
import com.ncepu.rag.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** R-21 修改资料：两个字段分开判断，两个都空才报错。 */
class ProfileServiceTest {

    private SysUserMapper userMapper;
    private SysUserRoleMapper roleMapper;
    private AuthService service;

    @BeforeEach
    void setUp() {
        userMapper = mock(SysUserMapper.class);
        roleMapper = mock(SysUserRoleMapper.class);
        service = new AuthService(userMapper, roleMapper,
                mock(PasswordEncoder.class), mock(JwtService.class),
                mock(AppProperties.class), mock(AuditService.class), mock(LoginActivity.class));
        when(roleMapper.selectRoleCodesByUserId(1L)).thenReturn(List.of("STUDENT"));
    }

    private SysUser user(String name, String icon) {
        SysUser u = new SysUser();
        u.setId(1L);
        u.setUsername("alice");
        u.setDisplayName(name);
        u.setIcon(icon);
        return u;
    }

    @Test
    @DisplayName("两个字段都为空 → 1001「头像或名字不能为空！」")
    void bothEmptyRejected() {
        assertThatThrownBy(() -> service.updateProfile(1L, new UpdateProfileReq(null, null)))
                .isInstanceOf(AuthException.class)
                .hasMessage("头像或名字不能为空！")
                .satisfies(e -> assertThat(((AuthException) e).getCode()).isEqualTo(1001));

        assertThatThrownBy(() -> service.updateProfile(1L, new UpdateProfileReq("   ", "  ")))
                .isInstanceOf(AuthException.class)
                .hasMessage("头像或名字不能为空！");
    }

    @Test
    @DisplayName("只传名字 → 只更新 display_name，icon 保持不变")
    void onlyNameUpdates() {
        when(userMapper.update(isNull(), any())).thenReturn(1);
        when(userMapper.selectById(1L)).thenReturn(user("新名字", "avatars/1/old.jpg"));

        CurrentUserResp resp = service.updateProfile(1L, new UpdateProfileReq(" 新名字 ", ""));

        assertThat(resp.displayName()).isEqualTo("新名字");
        assertThat(resp.icon()).isEqualTo("avatars/1/old.jpg");

        ArgumentCaptor<Wrapper<SysUser>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userMapper).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertThat(sqlSet).contains("display_name").doesNotContain("icon");
    }

    @Test
    @DisplayName("只传头像 → 只更新 icon，display_name 保持不变")
    void onlyIconUpdates() {
        when(userMapper.update(isNull(), any())).thenReturn(1);
        when(userMapper.selectById(1L)).thenReturn(user("alice", "avatars/1/new.jpg"));

        CurrentUserResp resp = service.updateProfile(1L, new UpdateProfileReq(null, "avatars/1/new.jpg"));

        assertThat(resp.icon()).isEqualTo("avatars/1/new.jpg");
        assertThat(resp.displayName()).isEqualTo("alice");

        ArgumentCaptor<Wrapper<SysUser>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userMapper).update(isNull(), captor.capture());
        assertThat(captor.getValue().getSqlSet()).contains("icon").doesNotContain("display_name");
    }

    @Test
    @DisplayName("名字超过 64 字符 → 1001")
    void nameTooLong() {
        assertThatThrownBy(() -> service.updateProfile(1L, new UpdateProfileReq("名".repeat(65), null)))
                .isInstanceOf(AuthException.class)
                .hasMessageContaining("64");
    }

    @Test
    @DisplayName("头像 key 不在自己的目录下 → 1001（防越权/外链）")
    void iconPrefixRejected() {
        assertThatThrownBy(() -> service.updateProfile(1L, new UpdateProfileReq(null, "avatars/2/x.jpg")))
                .isInstanceOf(AuthException.class)
                .hasMessageContaining("头像地址非法");

        assertThatThrownBy(() -> service.updateProfile(1L, new UpdateProfileReq(null, "https://evil/x.jpg")))
                .isInstanceOf(AuthException.class);
    }
}
