package com.ncepu.rag.security;

import com.ncepu.rag.config.AppProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** HS256 JWT 签发、解析与可选的进程内 jti 黑名单。 */
@Service
public class JwtService {
    private final SecretKey signingKey;
    private final long expireSeconds;
    private final boolean blacklistEnabled;
    private final ConcurrentMap<String, Instant> blacklist = new ConcurrentHashMap<>();

    public JwtService(AppProperties properties) {
        AppProperties.Jwt jwt = properties.jwt();
        byte[] secret = jwt.secret().getBytes(StandardCharsets.UTF_8);
        if (secret.length < 32) {
            throw new IllegalStateException("JWT_SECRET 至少需要 32 个 UTF-8 字节（HS256）");
        }
        this.signingKey = Keys.hmacShaKeyFor(secret);
        this.expireSeconds = jwt.expireSeconds();
        this.blacklistEnabled = jwt.blacklistEnabled();
    }

    public String issue(AuthUser user) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(String.valueOf(user.userId()))
                .claim("username", user.username())
                .claim("roles", user.roles())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(expireSeconds)))
                .id(UUID.randomUUID().toString())
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
    }

    public AuthUser parse(String token) {
        Claims claims = parseClaims(token);
        String jti = claims.getId();
        if (isBlacklisted(jti)) {
            throw new JwtException("JWT 已注销");
        }

        Long userId;
        try {
            userId = Long.valueOf(claims.getSubject());
        } catch (RuntimeException ex) {
            throw new JwtException("JWT subject 无效", ex);
        }
        String username = claims.get("username", String.class);
        Object rawRoles = claims.get("roles");
        List<String> roles = new ArrayList<>();
        if (rawRoles instanceof List<?> values) {
            for (Object value : values) {
                if (value != null) roles.add(String.valueOf(value));
            }
        }
        if (username == null || username.isBlank() || roles.isEmpty()) {
            throw new JwtException("JWT claims 不完整");
        }
        return new AuthUser(userId, username, null, roles);
    }

    public boolean isBlacklisted(String jti) {
        if (!blacklistEnabled || jti == null) return false;
        Instant expiresAt = blacklist.get(jti);
        if (expiresAt == null) return false;
        if (!expiresAt.isAfter(Instant.now())) {
            blacklist.remove(jti, expiresAt);
            return false;
        }
        return true;
    }

    /** JWT 仅放在 Authorization Header；黑名单关闭时登出由客户端删除 Token。 */
    public void revokeAuthorizationHeader(String authorization) {
        if (!blacklistEnabled || authorization == null || !authorization.startsWith("Bearer ")) return;
        String token = authorization.substring(7).trim();
        if (token.isEmpty()) return;
        try {
            Claims claims = parseClaims(token);
            if (claims.getId() != null && claims.getExpiration() != null) {
                blacklist.put(claims.getId(), claims.getExpiration().toInstant());
            }
        } catch (JwtException | IllegalArgumentException ignored) {
            // 无效或已过期 Token 无需加入黑名单；不向调用方泄漏解析细节。
        }
    }

    public long expiresInSeconds() {
        return expireSeconds;
    }

    private Claims parseClaims(String token) {
        if (token == null || token.isBlank()) throw new JwtException("JWT 为空");
        return Jwts.parser()
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
