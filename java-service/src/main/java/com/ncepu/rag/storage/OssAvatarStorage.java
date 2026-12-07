package com.ncepu.rag.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

/**
 * 阿里云 OSS 存储（PUT Object，V1 头签名）。
 *
 * <p>为什么不用 SDK：只做一次 PUT，用 JDK 的 {@link HttpClient} + HMAC-SHA1 就够，
 * 少一个几十 MB 的依赖，也避免 SDK 版本与 Spring Boot 冲突。
 *
 * <p>签名串：{@code PUT\n\n{content-type}\n{date}\n/{bucket}/{key}}。
 */
@Component
@ConditionalOnProperty(name = "avatar.storage", havingValue = "oss")
public class OssAvatarStorage implements AvatarStorage {
    private static final Logger log = LoggerFactory.getLogger(OssAvatarStorage.class);
    private static final DateTimeFormatter GMT =
            DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);

    private final boolean active;
    private final String endpoint;
    private final String bucket;
    private final String accessKeyId;
    private final String accessKeySecret;
    private final String publicBaseUrl;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    public OssAvatarStorage(
            @Value("${avatar.storage:local}") String storage,
            @Value("${avatar.oss.endpoint:}") String endpoint,
            @Value("${avatar.oss.bucket:}") String bucket,
            @Value("${avatar.oss.access-key-id:}") String accessKeyId,
            @Value("${avatar.oss.access-key-secret:}") String accessKeySecret,
            @Value("${avatar.public-base-url:}") String publicBaseUrl) {
        this.active = "oss".equalsIgnoreCase(storage);
        this.endpoint = endpoint;
        this.bucket = bucket;
        this.accessKeyId = accessKeyId;
        this.accessKeySecret = accessKeySecret;
        this.publicBaseUrl = publicBaseUrl;
        if (active && (isBlank(endpoint) || isBlank(bucket) || isBlank(accessKeyId) || isBlank(accessKeySecret))) {
            // 显式选了 oss 却没给全参数，启动即失败，避免上线后才发现传不上去
            throw new IllegalStateException(
                    "avatar.storage=oss 需要配置 OSS_ENDPOINT/OSS_BUCKET/OSS_ACCESS_KEY_ID/OSS_ACCESS_KEY_SECRET");
        }
    }

    public boolean active() {
        return active;
    }

    @Override
    public String put(long userId, byte[] content, String ext) {
        String key = "avatars/" + userId + "/" + UUID.randomUUID().toString().replace("-", "") + "." + ext;
        String contentType = contentTypeOf(ext);
        String date = GMT.format(ZonedDateTime.now(ZoneOffset.UTC));
        String canonical = "PUT\n\n" + contentType + "\n" + date + "\n/" + bucket + "/" + key;
        String signature = sign(canonical);
        String host = "https://" + bucket + "." + stripScheme(endpoint);
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(host + "/" + key))
                    .timeout(Duration.ofSeconds(10))
                    .header("Date", date)
                    .header("Content-Type", contentType)
                    .header("Authorization", "OSS " + accessKeyId + ":" + signature)
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(content))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new IllegalStateException("OSS 上传失败 status=" + response.statusCode()
                        + " body=" + truncate(response.body()));
            }
            log.info("头像已上传 OSS key={} bytes={}", key, content.length);
            return key;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("OSS 上传被中断", ex);
        } catch (Exception ex) {
            throw new IllegalStateException("OSS 上传失败: " + ex.getMessage(), ex);
        }
    }

    @Override
    public String publicUrl(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        if (!isBlank(publicBaseUrl)) {
            return (publicBaseUrl.endsWith("/") ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1) : publicBaseUrl)
                    + "/" + key;
        }
        return "https://" + bucket + "." + stripScheme(endpoint) + "/" + key;
    }

    private String sign(String canonical) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(accessKeySecret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("OSS 签名失败", ex);
        }
    }

    private String contentTypeOf(String ext) {
        return switch (ext.toLowerCase(Locale.ROOT)) {
            case "png" -> "image/png";
            case "webp" -> "image/webp";
            default -> "image/jpeg";
        };
    }

    private String stripScheme(String value) {
        String host = value.replaceFirst("^https?://", "");
        return host.endsWith("/") ? host.substring(0, host.length() - 1) : host;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 200 ? value.substring(0, 200) : value;
    }
}
