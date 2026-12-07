package com.ncepu.rag.dto;

import java.util.List;

/** 当前登录用户信息（R-02）。 */
public record CurrentUserResp(Long userId, String username, String displayName, String icon,
                              String iconUrl, List<String> roles) {
    public CurrentUserResp {
        roles = List.copyOf(roles);
    }

    /** 头像 URL 由控制器按存储实现补齐（服务层不依赖存储细节）。 */
    public CurrentUserResp withIconUrl(String url) {
        return new CurrentUserResp(userId, username, displayName, icon, url, roles);
    }
}
