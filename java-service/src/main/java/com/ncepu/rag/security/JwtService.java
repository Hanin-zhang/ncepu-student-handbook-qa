package com.ncepu.rag.security;

import com.ncepu.rag.config.AppProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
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

    // 新凭证在前。只发布不可变快照，鉴权读无需加锁。
    private record Grant(String id, Instant expiry) {}
    private final ConcurrentMap<Long, List<Grant>> active = new ConcurrentHashMap<>();
    private final String bootId = UUID.randomUUID().toString();
    private final int limit;
    private final boolean adminExempt;
    private final boolean rejectNew;

    @Autowired
    public JwtService(AppProperties properties,
                      @Value("${LOGIN_SESSION_LIMIT_ENABLED:true}") boolean enabled,
                      @Value("${LOGIN_MAX_SESSIONS:3}") int max,
                      @Value("${LOGIN_ADMIN_EXEMPT:false}") boolean adminExempt,
                      @Value("${LOGIN_OVERFLOW_POLICY:KICK_OLDEST}") String policy) {
        if (max < 1 || !List.of("KICK_OLDEST", "REJECT_NEW").contains(policy))
            throw new IllegalArgumentException("无效的登录会话上限或溢出策略");
        this.limit = enabled ? max : 0;
        this.adminExempt = adminExempt;
        this.rejectNew = "REJECT_NEW".equals(policy);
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
        String id = UUID.randomUUID().toString();
        Instant expiry = now.plusSeconds(expireSeconds);
        String token = Jwts.builder()
                .claim("boot", bootId)
                .subject(String.valueOf(user.userId()))
                .claim("username", user.username())
                .claim("roles", user.roles())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .id(id)
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
        if (limited(user.roles())) {
            active.compute(user.userId(), (uid, previous) -> {
                Instant time = Instant.now();
                List<Grant> valid = previous == null ? List.of()
                        : previous.stream().filter(g -> g.expiry.isAfter(time)).toList();
                if (rejectNew && valid.size() >= limit) {
                    throw new AuthException(com.ncepu.rag.common.ErrorCodes.STATE_CONFLICT,
                            "同时登录数量已达上限，请先退出其他客户端");
                }
                List<Grant> next = new ArrayList<>();
                next.add(new Grant(id, expiry));
                next.addAll(valid.subList(0, Math.min(limit - 1, valid.size())));
                return List.copyOf(next);
            });
        }
        return token;
    }

    private boolean limited(List<String> roles) {
        return limit > 0 && !(adminExempt && roles.contains("ADMIN"));
    }

    private void remove(long uid, String id, Instant now) {
        active.computeIfPresent(uid, (key, previous) -> {
            var next = previous.stream().filter(g -> !g.id.equals(id) && g.expiry.isAfter(now)).toList();
            return next.isEmpty() ? null : next;
        });
    }

    @Scheduled(fixedDelay = 60000)
    public void cleanExpired() {
        Instant now = Instant.now();
        active.forEach((uid, grants) -> {
            if (grants.stream().anyMatch(g -> !g.expiry.isAfter(now))) remove(uid, null, now);
        });
        blacklist.entrySet().removeIf(e -> !e.getValue().isAfter(now));
    }

    public static final class SessionEnded extends JwtException {
        SessionEnded(String message) { super(message); }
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
        if (limited(roles)) {
            if (!bootId.equals(claims.get("boot"))) throw new SessionEnded("登录已失效，请重新登录");
            if (active.getOrDefault(userId, List.of()).stream().noneMatch(g -> g.id.equals(jti))) {
                throw new SessionEnded("登录已退出或被其他客户端顶替，请重新登录");
            }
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

    /** 启用数量限制时，登出始终释放当前名额。 */
    public void revokeAuthorizationHeader(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) return;
        String token = authorization.substring(7).trim();
        if (token.isEmpty()) return;
        try {
            Claims claims = parseClaims(token);
            if (claims.getId() != null && claims.getExpiration() != null) {
                remove(Long.parseLong(claims.getSubject()), claims.getId(), Instant.now());
                if (blacklistEnabled) blacklist.put(claims.getId(), claims.getExpiration().toInstant());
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
