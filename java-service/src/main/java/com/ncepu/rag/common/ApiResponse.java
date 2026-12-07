package com.ncepu.rag.common;

/**
 * 统一响应体：{@code {code, data, message, traceId}}（02 §4.1 JM-12 / 03 §8.1）。
 *
 * <p>字段集在 02 §7.1、03 §8.1 与本类三处必须一致。P05 先给出最小实现供上传接口使用；
 * P08 接认证时再补全局异常处理与 401/403 的统一出口。
 *
 * @param code    业务码，0 表示成功（见 {@link ErrorCodes}）
 * @param data    业务数据，失败时为 {@code null}
 * @param message 人类可读描述
 * @param traceId 全链路追踪号，用户报错时可提供
 */
public record ApiResponse<T>(int code, T data, String message, String traceId) {

    public static <T> ApiResponse<T> ok(T data, String traceId) {
        return new ApiResponse<>(0, data, "ok", traceId);
    }

    public static <T> ApiResponse<T> ok(T data) {
        return ok(data, null);
    }

    public static <T> ApiResponse<T> fail(int code, String message, String traceId) {
        return new ApiResponse<>(code, null, message, traceId);
    }

    /** 失败但需要携带业务数据（如限流的重试倒计时）。 */
    public static <T> ApiResponse<T> fail(int code, String message, String traceId, T data) {
        return new ApiResponse<>(code, data, message, traceId);
    }
}
