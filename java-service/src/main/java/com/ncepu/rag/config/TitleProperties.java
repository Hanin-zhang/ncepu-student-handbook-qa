package com.ncepu.rag.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 会话标题生成配置（P11）。
 *
 * <p>Level2 调本地/云端轻量模型（OpenAI 兼容 /chat/completions）。默认指向
 * 本机 11434，实际地址用环境变量 TITLE_BASE_URL 覆盖即可，不需要改代码。
 *
 * @param enabled     总开关；关掉后只走规则与截断
 * @param baseUrl     模型服务地址（不带 /chat/completions）
 * @param model       模型名，云服务器上的 titler
 * @param apiKey      可选；为空则不发 Authorization
 * @param concurrency 同时在跑的标题请求上限（需求：2）
 * @param queueSize   排队上限（需求：200）
 * @param timeoutMs   单次请求超时（需求：1500）
 * @param maxChars    标题最大字符数（需求：16）
 */
@ConfigurationProperties(prefix = "app.title")
public record TitleProperties(
        Boolean enabled,
        String baseUrl,
        String model,
        String apiKey,
        int concurrency,
        int queueSize,
        long timeoutMs,
        int maxChars,
        String systemPrompt) {

    public TitleProperties {
        // 不配时默认开启：漏配不应该让功能静默消失
        enabled = enabled == null ? Boolean.TRUE : enabled;
        baseUrl = (baseUrl == null || baseUrl.isBlank()) ? "http://127.0.0.1:11434" : baseUrl.trim();
        model = (model == null || model.isBlank()) ? "titler" : model.trim();
        apiKey = apiKey == null ? "" : apiKey.trim();
        concurrency = concurrency <= 0 ? 2 : concurrency;
        queueSize = queueSize <= 0 ? 200 : queueSize;
        timeoutMs = timeoutMs <= 0 ? 1500 : timeoutMs;
        maxChars = maxChars <= 0 ? 16 : Math.min(maxChars, 32);
        // 为空则只发 user 消息（提示词由 titler 服务端内置）；填了就先发 system
        systemPrompt = systemPrompt == null ? "" : systemPrompt.trim();
    }
}
