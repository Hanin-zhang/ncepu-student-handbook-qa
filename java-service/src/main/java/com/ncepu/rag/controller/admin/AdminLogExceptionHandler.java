package com.ncepu.rag.controller.admin;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.service.ChatException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 日志查询的异常出口：1001（分页/时间格式）与 1004 必须保持统一响应体。 */
@RestControllerAdvice(assignableTypes = {AdminChatLogController.class, AdminAuditLogController.class})
public class AdminLogExceptionHandler {

    @ExceptionHandler(ChatException.class)
    public ResponseEntity<ApiResponse<Void>> handleChat(ChatException exc,
                                                        HttpServletRequest request) {
        return ResponseEntity.status(ErrorCodes.httpStatus(exc.getCode()))
                .body(ApiResponse.fail(exc.getCode(), exc.getMessage(), TraceId.fromRequest(request)));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException exc,
                                                              HttpServletRequest request) {
        return ResponseEntity.status(ErrorCodes.httpStatus(ErrorCodes.PARAM_INVALID))
                .body(ApiResponse.fail(ErrorCodes.PARAM_INVALID, "请求参数不合法",
                        TraceId.fromRequest(request)));
    }

    /** 兜底：例如 refused=abc 这种类型转换失败（Spring 抛 MethodArgumentTypeMismatch）。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleOther(Exception exc, HttpServletRequest request) {
        return ResponseEntity.status(ErrorCodes.httpStatus(ErrorCodes.PARAM_INVALID))
                .body(ApiResponse.fail(ErrorCodes.PARAM_INVALID, "请求参数不合法：" + exc.getMessage(),
                        TraceId.fromRequest(request)));
    }
}
