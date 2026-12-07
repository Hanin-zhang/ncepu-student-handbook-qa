package com.ncepu.rag.dto;

import java.util.List;

/** 当前登录用户信息（R-02）。 */
public record CurrentUserResp(Long userId, String username, String displayName, String icon,
                              List<String> roles) {
    public CurrentUserResp {
        roles = List.copyOf(roles);
    }
}
