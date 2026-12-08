package com.ncepu.rag.controller.admin;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.service.BannedWordException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 违禁词接口的异常出口（P07）。
 *
 * <p>作用域限定在 {@link AdminBannedWordController}，避免和 P08 的全局
 * {@code GlobalExceptionHandler} 抢同一批异常。所有错误都保持统一响应体
 * {@code {code,data,message,traceId}}，前端只读一种结构。
 */
@RestControllerAdvice(assignableTypes = AdminBannedWordController.class)
public class AdminBannedWordExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AdminBannedWordExceptionHandler.class);

    /** 业务异常：1001 参数错误 / 1004 不存在 / 1007 唯一键冲突。 */
    @ExceptionHandler(BannedWordException.class)
    public ResponseEntity<ApiResponse<Void>> handleBannedWord(BannedWordException exc,
                                                              HttpServletRequest request) {
        return ResponseEntity
                .status(ErrorCodes.httpStatus(exc.getCode()))
                .body(ApiResponse.fail(exc.getCode(), exc.getMessage(),
                        TraceId.fromRequest(request)));
    }

    /** 请求体不是合法 JSON、query 参数类型不对、缺必填参数，都按 1001 处理。 */
    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception exc,
                                                               HttpServletRequest request) {
        return ResponseEntity
                .status(ErrorCodes.httpStatus(ErrorCodes.PARAM_INVALID))
                .body(ApiResponse.fail(
                        ErrorCodes.PARAM_INVALID,
                        "请求参数格式错误：" + exc.getMessage(),
                        TraceId.fromRequest(request)));
    }

    /** 兜底：数据库不可用等未预期错误也要保持统一响应体。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception exc,
                                                               HttpServletRequest request) {
        log.error("违禁词接口未捕获异常", exc);
        return ResponseEntity
                .status(ErrorCodes.httpStatus(ErrorCodes.INTERNAL_ERROR))
                .body(ApiResponse.fail(
                        ErrorCodes.INTERNAL_ERROR,
                        "服务器内部错误（详见服务日志）",
                        TraceId.fromRequest(request)));
    }
}
