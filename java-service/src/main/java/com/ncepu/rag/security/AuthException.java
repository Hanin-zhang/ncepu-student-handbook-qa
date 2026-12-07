package com.ncepu.rag.security;

/** 认证业务异常，由 AuthControllerExceptionHandler 转为统一响应。 */
public class AuthException extends RuntimeException {
    private final int code;

    public AuthException(int code, String message) {
        super(message);
        this.code = code;
    }

    public int getCode() { return code; }
}
