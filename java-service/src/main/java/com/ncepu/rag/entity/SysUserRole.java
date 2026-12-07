package com.ncepu.rag.entity;

import com.baomidou.mybatisplus.annotation.TableName;

/** 用户-角色关联（P08，联合主键 user_id + role_id）。 */
@TableName("sys_user_role")
public class SysUserRole {
    private Long userId;
    private Long roleId;

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getRoleId() { return roleId; }
    public void setRoleId(Long roleId) { this.roleId = roleId; }
}
