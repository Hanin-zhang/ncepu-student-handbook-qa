package com.ncepu.rag.controller.admin;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.service.ChatException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/**
 * 上传接口的异常出口（P05 临时版本）。
 *
 * <p>为什么需要它：Spring 在**进入 Controller 之前**就会解析 multipart。
 * 超过 {@code spring.servlet.multipart.max-file-size} 时抛
 * {@link MaxUploadSizeExceededException}，业务代码根本拿不到 {@code MultipartFile}；
 * 不接住就会变成一段默认的 500 HTML/JSON，前端读不到统一响应体。
 *
 * <p>作用域限定在 {@link AdminDocumentController}，避免和 P08 的全局
 * {@code GlobalExceptionHandler} 抢同一批异常。
 */
@RestControllerAdvice(assignableTypes = {AdminDocumentController.class, AdminPreviewController.class, WebImportController.class})
public class AdminDocumentExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AdminDocumentExceptionHandler.class);

    /** 查询类接口的业务异常（1001 参数 / 1004 不存在）必须保持统一响应体与真实状态码。 */
    @ExceptionHandler(ChatException.class)
    public ResponseEntity<ApiResponse<Void>> handleChat(ChatException exc,
                                                        HttpServletRequest request) {
        String trace = request.getAttribute(TraceId.class.getName()) instanceof String value
                ? value : TraceId.fromRequest(request);
        return ResponseEntity
                .status(ErrorCodes.httpStatus(exc.getCode()))
                .body(ApiResponse.fail(exc.getCode(), exc.getMessage(), trace));
    }

    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(HttpServletRequest request) {
        return ResponseEntity.status(ErrorCodes.httpStatus(ErrorCodes.FORBIDDEN))
                .body(ApiResponse.fail(ErrorCodes.FORBIDDEN, "无权查看该文档内容", TraceId.fromRequest(request)));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleTooLarge(MaxUploadSizeExceededException exc,
                                                            HttpServletRequest request) {
        return ResponseEntity
                .status(ErrorCodes.httpStatus(ErrorCodes.PARAM_INVALID))
                .body(ApiResponse.fail(
                        ErrorCodes.PARAM_INVALID,
                        "上传文件超过大小上限（见 UPLOAD_MAX_BYTES / UPLOAD_MAX_REQUEST_BYTES）",
                        TraceId.fromRequest(request)));
    }

    @ExceptionHandler({MissingServletRequestPartException.class,
            MissingServletRequestParameterException.class})
    public ResponseEntity<ApiResponse<Void>> handleMissingPart(Exception exc,
                                                               HttpServletRequest request) {
        return ResponseEntity
                .status(ErrorCodes.httpStatus(ErrorCodes.PARAM_INVALID))
                .body(ApiResponse.fail(
                        ErrorCodes.PARAM_INVALID,
                        "缺少必填参数：" + exc.getMessage(),
                        TraceId.fromRequest(request)));
    }

    /**
     * 兜底：数据库不可用、状态迁移异常等未预期错误也要保持统一响应体。
     *
     * <p>作用域仍限定在上传 Controller，不影响 P08 之后的全局异常处理。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception exc,
                                                              HttpServletRequest request) {
        log.error("文档接口未捕获异常", exc);
        return ResponseEntity
                .status(ErrorCodes.httpStatus(ErrorCodes.INTERNAL_ERROR))
                .body(ApiResponse.fail(
                        ErrorCodes.INTERNAL_ERROR,
                        "服务器内部错误（详见服务日志）",
                        TraceId.fromRequest(request)));
    }
}
