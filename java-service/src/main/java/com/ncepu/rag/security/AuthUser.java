package com.ncepu.rag.security;

import java.util.List;

/** JWT / SecurityContext 中的当前用户主体。roles 保存 STUDENT/ADMIN/REVIEWER 原始角色码。 */
public record AuthUser(Long userId, String username, String displayName, List<String> roles) {
    public AuthUser {
        roles = roles == null ? List.of() : List.copyOf(roles);
    }
}
