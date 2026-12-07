package com.ncepu.rag.security;

/** 认证业务异常，由 AuthControllerExceptionHandler 转为统一响应。 */
public class AuthException extends RuntimeException {
    private final int code;

    /** 限流类错误用：还需要多少秒才能重试（没有则为 null）。 */
    private final Integer retryAfterSeconds;

    public AuthException(int code, String message) {
        this(code, message, null);
    }

    public AuthException(int code, String message, Integer retryAfterSeconds) {
        super(message);
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public int getCode() { return code; }

    public Integer getRetryAfterSeconds() { return retryAfterSeconds; }
}
