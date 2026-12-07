package com.ncepu.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.entity.EmailVerificationCode;
import com.ncepu.rag.mapper.EmailVerificationCodeMapper;
import com.ncepu.rag.security.AuthException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * 邮箱验证码：发送与校验。
 *
 * <p>安全约束：
 * <ul>
 *   <li>只存哈希，不存明文；</li>
 *   <li>同邮箱 60s 冷却、每小时上限，防轰炸；</li>
 *   <li>验证失败累计 attempts，超过阈值该码作废，防爆破；</li>
 *   <li>验证通过立即 used=1（一次性）。</li>
 * </ul>
 */
@Service
public class EmailCodeService {
    private static final Logger log = LoggerFactory.getLogger(EmailCodeService.class);
    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static final SecureRandom RANDOM = new SecureRandom();
    public static final String PURPOSE_LOGIN = "LOGIN";

    private final EmailVerificationCodeMapper mapper;
    private final JavaMailSender mailSender;
    private final boolean enabled;
    private final String from;
    private final String fromName;
    private final long ttlSeconds;
    private final long cooldownSeconds;
    private final int hourlyLimit;
    private final int maxAttempts;

    public EmailCodeService(EmailVerificationCodeMapper mapper,
                            JavaMailSender mailSender,
                            @Value("${auth.email.enabled:false}") boolean enabled,
                            @Value("${auth.email.from:}") String from,
                            @Value("${auth.email.from-name:华电学生手册问答}") String fromName,
                            @Value("${auth.email.code-ttl-seconds:300}") long ttlSeconds,
                            @Value("${auth.email.resend-cooldown-seconds:60}") long cooldownSeconds,
                            @Value("${auth.email.hourly-limit:5}") int hourlyLimit,
                            @Value("${auth.email.max-attempts:5}") int maxAttempts) {
        this.mapper = mapper;
        this.mailSender = mailSender;
        this.enabled = enabled;
        this.from = from;
        this.fromName = fromName;
        this.ttlSeconds = ttlSeconds;
        this.cooldownSeconds = cooldownSeconds;
        this.hourlyLimit = hourlyLimit;
        this.maxAttempts = maxAttempts;
    }

    /** 发送验证码。无论邮箱是否已注册，对外表现一致（防枚举）。 */
    public void send(String rawEmail, String ip) {
        requireEnabled();
        String email = normalizeEmail(rawEmail);

        EmailVerificationCode last = mapper.selectOne(new LambdaQueryWrapper<EmailVerificationCode>()
                .eq(EmailVerificationCode::getEmail, email)
                .orderByDesc(EmailVerificationCode::getId)
                .last("LIMIT 1"));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (last != null && last.getCreatedAt() != null
                && last.getCreatedAt().isAfter(now.minusSeconds(cooldownSeconds))) {
            throw new AuthException(ErrorCodes.RATE_LIMITED, "验证码发送过于频繁，请稍后再试");
        }

        Long hourly = mapper.selectCount(new LambdaQueryWrapper<EmailVerificationCode>()
                .eq(EmailVerificationCode::getEmail, email)
                .ge(EmailVerificationCode::getCreatedAt, now.minusHours(1)));
        if (hourly != null && hourly >= hourlyLimit) {
            throw new AuthException(ErrorCodes.RATE_LIMITED, "该邮箱今日验证码次数已达上限");
        }

        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        EmailVerificationCode entity = new EmailVerificationCode();
        entity.setEmail(email);
        entity.setCodeHash(hash(email, code));
        entity.setPurpose(PURPOSE_LOGIN);
        entity.setAttempts(0);
        entity.setUsed(0);
        entity.setExpiresAt(now.plusSeconds(ttlSeconds));
        entity.setIp(ip);
        entity.setCreatedAt(now);
        mapper.insert(entity);

        try {
            SimpleMailMessage message = new SimpleMailMessage();
            if (from != null && !from.isBlank()) {
                message.setFrom(fromName.isBlank() ? from : fromName + " <" + from + ">");
            }
            message.setTo(email);
            message.setSubject("【华电学生手册问答】登录验证码");
            message.setText("你的登录验证码是：" + code + "\n\n"
                    + "有效期 " + (ttlSeconds / 60) + " 分钟，请勿泄露给他人。如非本人操作请忽略本邮件。");
            mailSender.send(message);
        } catch (Exception ex) {
            log.warn("验证码邮件发送失败 email={}", email, ex);
            throw new AuthException(ErrorCodes.INTERNAL_ERROR, "验证码发送失败，请稍后重试");
        }
        log.info("验证码已发送 email={} ip={}", mask(email), ip);
    }

    /** 校验验证码；成功则把该条置为已使用（一次性）。 */
    public void verify(String rawEmail, String code) {
        requireEnabled();
        String email = normalizeEmail(rawEmail);
        if (code == null || !code.matches("\\d{6}")) {
            throw new AuthException(ErrorCodes.PARAM_INVALID, "验证码格式不正确");
        }

        EmailVerificationCode latest = mapper.selectOne(new LambdaQueryWrapper<EmailVerificationCode>()
                .eq(EmailVerificationCode::getEmail, email)
                .eq(EmailVerificationCode::getUsed, 0)
                .eq(EmailVerificationCode::getPurpose, PURPOSE_LOGIN)
                .orderByDesc(EmailVerificationCode::getId)
                .last("LIMIT 1"));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (latest == null || latest.getExpiresAt() == null || latest.getExpiresAt().isBefore(now)) {
            throw new AuthException(ErrorCodes.PARAM_INVALID, "验证码错误或已过期");
        }
        if (latest.getAttempts() != null && latest.getAttempts() >= maxAttempts) {
            throw new AuthException(ErrorCodes.PARAM_INVALID, "验证码尝试次数过多，请重新获取");
        }
        if (!hash(email, code).equals(latest.getCodeHash())) {
            mapper.update(null, new LambdaUpdateWrapper<EmailVerificationCode>()
                    .eq(EmailVerificationCode::getId, latest.getId())
                    .set(EmailVerificationCode::getAttempts,
                            (latest.getAttempts() == null ? 0 : latest.getAttempts()) + 1));
            throw new AuthException(ErrorCodes.PARAM_INVALID, "验证码错误或已过期");
        }

        mapper.update(null, new LambdaUpdateWrapper<EmailVerificationCode>()
                .eq(EmailVerificationCode::getId, latest.getId())
                .set(EmailVerificationCode::getUsed, 1));
    }

    public boolean enabled() {
        return enabled;
    }

    public String normalizeEmail(String raw) {
        if (raw == null || !EMAIL.matcher(raw.trim()).matches() || raw.trim().length() > 128) {
            throw new AuthException(ErrorCodes.PARAM_INVALID, "邮箱格式不正确");
        }
        return raw.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new AuthException(ErrorCodes.PARAM_INVALID, "邮箱登录未启用");
        }
    }

    private String hash(String email, String code) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] out = digest.digest((email + ":" + code).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(out);
        } catch (Exception ex) {
            throw new IllegalStateException("验证码哈希失败", ex);
        }
    }

    private String mask(String email) {
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + email.substring(Math.max(at, 0));
        }
        return email.charAt(0) + "***" + email.substring(at);
    }
}
