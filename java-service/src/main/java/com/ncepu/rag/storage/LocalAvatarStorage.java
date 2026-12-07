package com.ncepu.rag.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * 本地存储：把头像写到 {@code avatar.local-dir}，由 WebMvc 把 {@code /api/avatars/**}
 * 映射到该目录。没有 OSS 的本地开发/CI 用这个分支。
 */
@Component
@ConditionalOnProperty(name = "avatar.storage", havingValue = "local", matchIfMissing = true)
public class LocalAvatarStorage implements AvatarStorage {
    private static final Logger log = LoggerFactory.getLogger(LocalAvatarStorage.class);

    private final Path root;
    private final String storage;
    private final String publicBaseUrl;

    public LocalAvatarStorage(
            @Value("${avatar.local-dir:storage/avatars}") String localDir,
            @Value("${avatar.storage:local}") String storage,
            @Value("${avatar.public-base-url:}") String publicBaseUrl) {
        this.root = Path.of(localDir).toAbsolutePath().normalize();
        this.storage = storage;
        this.publicBaseUrl = publicBaseUrl;
    }

    /** 是否由本实现接管（非 oss 时启用）。 */
    public boolean active() {
        return !"oss".equalsIgnoreCase(storage);
    }

    @Override
    public String put(long userId, byte[] content, String ext) {
        String key = "avatars/" + userId + "/" + UUID.randomUUID().toString().replace("-", "") + "." + ext;
        Path target = root.resolve(key.substring("avatars/".length()));
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, content);
            log.info("头像已写入本地 key={}", key);
            return key;
        } catch (IOException ex) {
            throw new UncheckedIOException("头像写入失败", ex);
        }
    }

    @Override
    public String publicUrl(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String relative = key.startsWith("avatars/") ? key.substring("avatars/".length()) : key;
        if (publicBaseUrl != null && !publicBaseUrl.isBlank()) {
            return trimSlash(publicBaseUrl) + "/" + relative;
        }
        return "/api/avatars/" + relative;
    }

    private String trimSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
