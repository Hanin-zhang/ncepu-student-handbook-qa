package com.ncepu.rag.service;

/**
 * 会话/问答接口的业务异常（P09）。
 *
 * <p>只在**流建立之前**使用：prepare 阶段的问题（参数、归属、幂等冲突）由
 * scoped advice 转成 JSON + HTTP 状态码；一旦 {@code started} 帧已发出，
 * 所有失败都必须走 SSE {@code error} 帧，不能再抛这个异常。
 */
public class ChatException extends RuntimeException {

    private final int code;

    public ChatException(int code, String message) {
        super(message);
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
