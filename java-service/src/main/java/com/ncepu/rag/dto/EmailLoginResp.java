package com.ncepu.rag.dto;

import java.util.List;

/**
 * 邮箱登录响应。比用户名登录多一个 {@code newUser}：前端可据此提示"已为你创建账号"。
 */
public record EmailLoginResp(String token, long expiresIn, List<String> roles,
                             String displayName, boolean newUser) {
    public EmailLoginResp {
        roles = List.copyOf(roles);
    }
}
