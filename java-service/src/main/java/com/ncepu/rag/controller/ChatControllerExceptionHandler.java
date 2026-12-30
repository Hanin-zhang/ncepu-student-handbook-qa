package com.ncepu.rag.controller;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.DailyQuotaView;
import com.ncepu.rag.security.AuthException;
import com.ncepu.rag.service.ChatException;
import com.ncepu.rag.service.DailyQuotaExceededException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 会话/问答接口的异常出口（P09）。
 *
 * <p>只作用于流建立**之前**的错误：1001 参数、1002 未认证、1003 越权、
 * 1004 不存在、1006 同一 trace 处理中/上次失败、4001 问题过长、5001 兜底。
 *
 * <p>每个方法都显式 {@code produces=application/json}：控制器本身不写
 * {@code produces=text/event-stream}，避免请求的 Accept 只有 SSE 时，
 * 异常响应被内容协商成 406（P09 修正）。traceId 统一走
 * {@link TraceId#fromRequest}（X-Trace-Id 优先），与日志/链路一致。
 */
@RestControllerAdvice(assignableTypes = {ChatController.class, SessionController.class, FeedbackController.class, ReviewController.class})
public class ChatControllerExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ChatControllerExceptionHandler.class);

    @ExceptionHandler(DailyQuotaExceededException.class)
    public ResponseEntity<ApiResponse<DailyQuotaView>> handleQuota(
            DailyQuotaExceededException exception, HttpServletRequest request) {
        return ResponseEntity.status(ErrorCodes.httpStatus(exception.getCode()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.fail(exception.getCode(), exception.getMessage(),
                        TraceId.fromRequest(request), exception.quota()));
    }

    @ExceptionHandler(ChatException.class)
    public ResponseEntity<ApiResponse<Void>> handleChat(
            ChatException exception, HttpServletRequest request) {
        return json(exception.getCode(), exception.getMessage(), request);
    }

    /** 未认证的防御性兜底：正常情况下 SecurityFilterChain 已在控制器之前拦掉。 */
    @ExceptionHandler(AuthException.class)
    public ResponseEntity<ApiResponse<Void>> handleAuth(
            AuthException exception, HttpServletRequest request) {
        return json(exception.getCode(), exception.getMessage(), request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(
            MethodArgumentNotValidException exception, HttpServletRequest request) {
        FieldError fieldError = exception.getBindingResult().getFieldErrors().stream()
                .findFirst().orElse(null);
        String message = fieldError == null ? "请求参数不合法" : fieldError.getDefaultMessage();
        return json(ErrorCodes.PARAM_INVALID, message, request);
    }

    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(
            Exception exception, HttpServletRequest request) {
        return json(ErrorCodes.PARAM_INVALID, "请求参数格式错误", request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(
            Exception exception, HttpServletRequest request) {
        log.error("会话/问答接口未捕获异常", exception);
        return json(ErrorCodes.INTERNAL_ERROR, "服务器内部错误（详见服务日志）", request);
    }

    private ResponseEntity<ApiResponse<Void>> json(int code, String message,
                                                   HttpServletRequest request) {
        String traceId = TraceId.fromRequest(request);
        return ResponseEntity
                .status(ErrorCodes.httpStatus(code))
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.fail(code, message, traceId));
    }
}
