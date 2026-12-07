package com.ncepu.rag.security;

import com.ncepu.rag.common.ErrorCodes;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 当前登录用户的唯一取法（P08）。
 *
 * <p>取代 P05/P07 时期的 {@code X-User-Id} 占位：请求头可被伪造，一旦拿它写
 * {@code doc_document.uploader_id} 或 {@code banned_word.created_by}，审计就失真了。
 * 身份只能来自 {@link JwtAuthFilter} 写进 SecurityContext 的 {@link AuthUser}。
 *
 * <p>控制器用 {@link #require()}：受保护路径上取不到用户属于配置异常，应当报
 * 1002 而不是静默落 0。
 */
public final class CurrentUser {

    private CurrentUser() {
    }

    /** 未登录时返回 null（供可选身份的场景使用）。 */
    public static AuthUser optional() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthUser user) {
            return user;
        }
        return null;
    }

    /** 必须已登录；否则抛 {@link AuthException}（映射 1002）。 */
    public static AuthUser require() {
        AuthUser user = optional();
        if (user == null) {
            throw new AuthException(ErrorCodes.UNAUTHORIZED, "未认证");
        }
        return user;
    }
}
