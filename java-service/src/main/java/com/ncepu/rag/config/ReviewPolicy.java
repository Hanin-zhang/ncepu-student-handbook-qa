package com.ncepu.rag.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/** 只刷新一个开关。任务在建单时保存策略，后续发布不读此开关。 */
@Component
public class ReviewPolicy {
    private static final Logger log = LoggerFactory.getLogger(ReviewPolicy.class);
    private static final Pattern KEY = Pattern.compile("^(?:export\\s+)?ANSWER_REVIEW_MODE\\b.*");
    private static final Pattern VALUE = Pattern.compile(
            "^(?:export\\s+)?ANSWER_REVIEW_MODE\\s*=\\s*(['\"]?)([01])\\1\\s*(?:#.*)?$");
    private final Path file;
    private volatile int mode;
    private boolean fileConfigured;
    private volatile boolean invalid;

    public ReviewPolicy(@Value("${app.chat.review-mode:0}") String initial,
                        @Value("${app.chat.review-file:}") String location) {
        if (!initial.matches("[01]")) throw invalidConfig();
        mode = Integer.parseInt(initial);
        file = (location.isBlank() ? Path.of(Files.exists(Path.of("src/main/java/com/ncepu/rag"))
                ? "../.env" : ".env") : Path.of(location)).toAbsolutePath().normalize();
        try {
            if (Files.exists(file) || !location.isBlank()) read();
        } catch (IOException ex) {
            throw new IllegalStateException("无法读取 ANSWER_REVIEW_FILE", ex);
        }
        log.info("回答审核模式 ANSWER_REVIEW_MODE={}", mode);
    }

    public int mode() { return mode; }
    public boolean invalid() { return invalid; }

    @Scheduled(initialDelay = 5000, fixedDelay = 5000)
    void reload() {
        try {
            if (!fileConfigured && Files.notExists(file)) return;
            int previous = mode;
            read();
            if (invalid || mode != previous) log.info("回答审核配置生效 mode={} -> {}", previous, mode);
            invalid = false;
        } catch (IOException | RuntimeException ex) {
            if (!invalid) log.warn("审核配置不可读、重复、缺失或非法，继续使用模式 {}", mode);
            invalid = true;
        }
    }

    private void read() throws IOException {
        Integer next = null;
        try (var lines = Files.newBufferedReader(file)) {
            for (String line; (line = lines.readLine()) != null;) {
                String trimmed = line.replace("\uFEFF", "").strip();
                if (!KEY.matcher(trimmed).matches()) continue;
                var match = VALUE.matcher(trimmed);
                if (next != null || !match.matches()) throw invalidConfig();
                next = Integer.valueOf(match.group(2));
            }
        }
        if (next == null) {
            if (fileConfigured) throw invalidConfig();
            return;
        }
        fileConfigured = true;
        mode = next;
    }

    private static IllegalArgumentException invalidConfig() {
        return new IllegalArgumentException("ANSWER_REVIEW_MODE 只能配置一次，取值 0 或 1");
    }
}
