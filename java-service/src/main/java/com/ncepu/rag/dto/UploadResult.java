package com.ncepu.rag.dto;

/**
 * 上传接口的服务层结果（R-10）。
 *
 * <p>不直接返回 {@code ApiResponse}：HTTP 状态码由 Controller 根据 {@link #code()}
 * 决定（见 {@code ErrorCodes.httpStatus}），服务层不依赖 Web 类型。
 *
 * @param code       业务码，0 表示成功
 * @param message    人类可读描述
 * @param docId      文档业务主键（失败且未建记录时可能为空）
 * @param status     文档最终状态（PENDING/UPLOADING/PROCESSING/SUCCESS/FAILED/UNSUPPORTED）
 * @param chunkCount 入库分块数，失败为 0
 * @param traceId    全链路追踪号
 */
public record UploadResult(
        int code,
        String message,
        String docId,
        String status,
        int chunkCount,
        String traceId) {

    public boolean success() {
        return code == 0;
    }
}
