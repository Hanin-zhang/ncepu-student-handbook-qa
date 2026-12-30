package com.ncepu.rag.controller;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.security.AuthException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 认证控制器异常统一转换为项目约定响应体。 */
@RestControllerAdvice(assignableTypes = AuthController.class)
public class AuthControllerExceptionHandler {

    @ExceptionHandler(AuthException.class)
    public ResponseEntity<ApiResponse<Object>> handleAuth(AuthException exception,
                                                          HttpServletRequest request) {
        Integer retryAfter = exception.getRetryAfterSeconds();
        ApiResponse<Object> body = retryAfter == null
                ? ApiResponse.fail(exception.getCode(), exception.getMessage(), traceId(request))
                // 前端可直接读 data.retryAfterSeconds 倒计时，不必自己算
                : ApiResponse.fail(exception.getCode(), exception.getMessage(), traceId(request),
                        java.util.Map.of("retryAfterSeconds", retryAfter));

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(ErrorCodes.httpStatus(exception.getCode()));
        if (retryAfter != null) {
            // 同时给标准的 Retry-After 头，非浏览器客户端也能用
            builder.header("Retry-After", String.valueOf(retryAfter));
        }
        return builder.body(body);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException exception,
                                                               HttpServletRequest request) {
        FieldError fieldError = exception.getBindingResult().getFieldErrors().stream()
                .findFirst().orElse(null);
        String message = fieldError == null ? "请求参数不合法" : fieldError.getDefaultMessage();
        return ResponseEntity.badRequest().body(ApiResponse.fail(
                ErrorCodes.PARAM_INVALID, message, traceId(request)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadable(HttpMessageNotReadableException exception,
                                                               HttpServletRequest request) {
        return ResponseEntity.badRequest().body(ApiResponse.fail(
                ErrorCodes.PARAM_INVALID, "请求体不是合法 JSON", traceId(request)));
    }

    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    public ResponseEntity<ApiResponse<Void>> busy(Exception exception, HttpServletRequest request) {
        org.slf4j.LoggerFactory.getLogger(getClass()).error("认证服务繁忙 trace={} type={}",
                traceId(request), exception.getClass().getSimpleName());
        return ResponseEntity.status(503).body(ApiResponse.fail(ErrorCodes.INTERNAL_ERROR,
                "服务器繁忙，请稍后重试", traceId(request)));
    }

    private String traceId(HttpServletRequest request) {
        // 与 TraceId.fromRequest 统一：X-Trace-Id 优先、兼容 X-Request-Id。
        // 只读 X-Request-Id 会让错误响应的 traceId 与链路日志不一致（P09 修正）。
        return TraceId.fromRequest(request);
    }
}
