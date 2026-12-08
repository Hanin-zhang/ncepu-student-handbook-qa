package com.ncepu.rag.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * R-08 请求体。
 *
 * <p>{@code sessionId} 用**字符串**：与 proto 的 {@code session_id string} 一致，
 * 也避开 JS 大整数精度问题；服务层再解析成 {@code long} 并校验。
 *
 * <p>不接收 {@code modelId}：模型是**会话级**选择（{@code chat_session.model_id}），
 * 客户端在提问时临时指定模型一期不支持（P11-Q8 的口径）。
 */
public record ChatReq(
        @NotBlank(message = "sessionId 不能为空") String sessionId,
        @NotBlank(message = "问题不能为空") String question) {
}
