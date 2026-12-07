package com.ncepu.rag.dto;

import java.util.List;

/** 登录响应（R-01）。 */
public record LoginResp(String token, long expiresIn, List<String> roles, String displayName) {
    public LoginResp {
        roles = List.copyOf(roles);
    }
}
