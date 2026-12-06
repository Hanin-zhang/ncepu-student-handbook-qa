package com.ncepu.rag.service;

/**
 * 违禁词接口的业务异常（P07）。
 *
 * <p>携带业务码，Controller 的 scoped advice 据此决定 HTTP 状态：
 * 1001 参数错误、1004 不存在、1007 唯一键冲突。不引入新的异常体系，
 * 避免和 P08 的全局异常处理抢同一批异常。
 */
public class BannedWordException extends RuntimeException {

    private final int code;

    public BannedWordException(int code, String message) {
        super(message);
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
