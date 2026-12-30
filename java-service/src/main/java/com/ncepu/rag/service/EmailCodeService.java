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
import jakarta.mail.internet.MimeMessage;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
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
    /** 统计窗口（分钟）与窗口内的发送上限。 */
    private final long windowMinutes;
    private final int windowLimit;
    private final int maxAttempts;
    /** SMTP 登录名（阿里云要求它就是发信地址）。 */
    private final String smtpUsername;
    private final String htmlTemplate;
    private final String textTemplate;

    public EmailCodeService(EmailVerificationCodeMapper mapper,
                            JavaMailSender mailSender,
                            @Value("${spring.mail.username:}") String smtpUsername,
                            @Value("${auth.email.enabled:false}") boolean enabled,
                            @Value("${auth.email.from:}") String from,
                            @Value("${auth.email.from-name:华电学生手册问答}") String fromName,
                            @Value("${auth.email.code-ttl-seconds:300}") long ttlSeconds,
                            @Value("${auth.email.resend-cooldown-seconds:60}") long cooldownSeconds,
                            @Value("${auth.email.window-minutes:10}") long windowMinutes,
                            @Value("${auth.email.window-limit:5}") int windowLimit,
                            @Value("${auth.email.max-attempts:5}") int maxAttempts) {
        this.mapper = mapper;
        this.mailSender = mailSender;
        this.smtpUsername = smtpUsername;
        this.enabled = enabled;
        this.from = from;
        this.fromName = fromName;
        this.ttlSeconds = ttlSeconds;
        this.cooldownSeconds = cooldownSeconds;
        this.windowMinutes = windowMinutes;
        this.windowLimit = windowLimit;
        this.maxAttempts = maxAttempts;
        this.htmlTemplate = loadTemplate("mail/login-code.html");
        this.textTemplate = loadTemplate("mail/login-code.txt");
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
            long wait = secondsUntil(now, last.getCreatedAt().plusSeconds(cooldownSeconds));
            throw new AuthException(ErrorCodes.RATE_LIMITED, "验证码发送过于频繁，请稍后再试", (int) wait);
        }

        LocalDateTime windowStart = now.minusMinutes(windowMinutes);
        Long inWindow = mapper.selectCount(new LambdaQueryWrapper<EmailVerificationCode>()
                .eq(EmailVerificationCode::getEmail, email)
                .ge(EmailVerificationCode::getCreatedAt, windowStart));
        if (inWindow != null && inWindow >= windowLimit) {
            // 最早那条滑出窗口后才能再发，这个时刻就是重试时间
            EmailVerificationCode oldest = mapper.selectOne(new LambdaQueryWrapper<EmailVerificationCode>()
                    .eq(EmailVerificationCode::getEmail, email)
                    .ge(EmailVerificationCode::getCreatedAt, windowStart)
                    .orderByAsc(EmailVerificationCode::getCreatedAt)
                    .last("LIMIT 1"));
            long wait = oldest == null || oldest.getCreatedAt() == null
                    ? windowMinutes * 60
                    : secondsUntil(now, oldest.getCreatedAt().plusMinutes(windowMinutes));
            throw new AuthException(ErrorCodes.RATE_LIMITED,
                    "该邮箱 " + windowMinutes + " 分钟内最多发送 " + windowLimit + " 次，请稍后再试", (int) wait);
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
            sendMail(email, code);
        } catch (Exception ex) {
            // 发信失败要把刚插入的记录删掉：否则用户没收到码，却还要等 60s 冷却才能重发
            try {
                mapper.deleteById(entity.getId());
            } catch (Exception cleanup) {
                log.warn("清理失败验证码记录出错 id={}", entity.getId(), cleanup);
            }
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
                    .eq(EmailVerificationCode::getUsed, 0)
                    .lt(EmailVerificationCode::getAttempts, maxAttempts)
                    .setSql("attempts = attempts + 1"));
            throw new AuthException(ErrorCodes.PARAM_INVALID, "验证码错误或已过期");
        }

        int consumed = mapper.update(null, new LambdaUpdateWrapper<EmailVerificationCode>()
                .eq(EmailVerificationCode::getId, latest.getId())
                .eq(EmailVerificationCode::getUsed, 0)
                .lt(EmailVerificationCode::getAttempts, maxAttempts)
                .gt(EmailVerificationCode::getExpiresAt, LocalDateTime.now(ZoneOffset.UTC))
                .set(EmailVerificationCode::getUsed, 1));
        if (consumed != 1) throw new AuthException(ErrorCodes.PARAM_INVALID, "验证码错误或已过期");
    }

    /** 读取 classpath 模板（启动时一次），改样式只需改 resources/mail/*.html|.txt。 */
    private static String loadTemplate(String name) {
        try (var in = new ClassPathResource(name).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("缺少邮件模板 " + name, ex);
        }
    }

    private void sendMail(String email, String code) throws Exception {
        MimeMessage message = mailSender.createMimeMessage();
        // multipart=true：同时带 HTML 与纯文本，客户端不支持 HTML 时自动退化
        MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
        if (from != null && !from.isBlank()) {
            // 容忍 AUTH_EMAIL_FROM 只写了显示名：阿里云要求 From 是完整发信地址，
            // 缺 @ 时退化为「SMTP 用户名 + 显示名」，避免 553 非法发信地址。
            if (from.contains("@")) {
                helper.setFrom(from, fromName);
            } else {
                String address = smtpUsername == null ? "" : smtpUsername.trim();
                if (address.isEmpty()) {
                    throw new IllegalStateException("AUTH_EMAIL_FROM 不是邮箱且 SMTP_USERNAME 未配置");
                }
                helper.setFrom(address, fromName.isBlank() ? from : fromName);
            }
        }
        helper.setTo(email);
        helper.setSubject("【" + fromName + "】登录验证码 " + code);
        helper.setText(render(textTemplate, code), render(htmlTemplate, code));
        mailSender.send(message);
    }

    private String render(String template, String code) {
        return template
                .replace("{{appName}}", fromName)
                .replace("{{code}}", code)
                .replace("{{ttlMinutes}}", String.valueOf(ttlSeconds / 60))
                .replace("{{year}}", String.valueOf(java.time.LocalDate.now().getYear()));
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

    /** 距可重试还有多少秒，至少 1（避免前端倒计时显示 0 却仍被拒）。 */
    private long secondsUntil(LocalDateTime now, LocalDateTime readyAt) {
        long seconds = java.time.Duration.between(now, readyAt).getSeconds();
        return Math.max(1, seconds);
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
