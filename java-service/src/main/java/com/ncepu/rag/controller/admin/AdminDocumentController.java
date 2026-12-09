package com.ncepu.rag.controller.admin;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.dto.DocumentDetailView;
import com.ncepu.rag.dto.DocumentView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.dto.UploadResult;
import com.ncepu.rag.security.CurrentUser;
import com.ncepu.rag.service.DocumentQueryService;
import com.ncepu.rag.service.DocumentService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 管理端文档接口：**P05 只交付上传 R-10**。
 *
 * <p>列表 R-11 / 详情 R-12 / 删除 R-13 在 P10；违禁词与日志接口在 P07/P10。
 * 只做上传是刻意的——没有上传就无法自验入库闭环，而多做一条就多一处 P10 要返工的口径。
 *
 * <p><b>鉴权说明</b>：P05 还没有 P08 的 JWT/SecurityContext，因此本接口暂时没有
 * {@code @PreAuthorize}。路径保持 {@code /api/admin/**}，P08 的 SecurityFilterChain
 * 一上线就会把整段路径收进 ROLE_ADMIN；届时 {@code X-User-Id} 占位也会换成当前登录用户。
 */
@RestController
@RequestMapping("/api/admin/documents")
public class AdminDocumentController {

    private final DocumentService documentService;
    private final DocumentQueryService documentQueryService;

    public AdminDocumentController(DocumentService documentService,
                                   DocumentQueryService documentQueryService) {
        this.documentService = documentService;
        this.documentQueryService = documentQueryService;
    }

    /** R-11：文档列表（可按状态过滤）。 */
    @GetMapping
    public ApiResponse<PageResult<DocumentView>> list(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            @RequestParam(value = "status", required = false) String status,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {
        return ApiResponse.ok(documentQueryService.list(page, size, status), traceId);
    }

    /** R-12：详情 + 分块预览（按 chunk_index 升序）。 */
    @GetMapping("/{id}")
    public ApiResponse<DocumentDetailView> detail(
            @PathVariable("id") String id,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {
        return ApiResponse.ok(documentQueryService.detail(id), traceId);
    }

    /**
     * R-10：上传文档（multipart）。
     *
     * <p>返回 HTTP 状态由业务码决定（{@code ErrorCodes.httpStatus}）：
     * 成功 200、格式不支持 400（code=2001）、入库失败 500（code=2002）。
     * 无论成败，响应体都是 {@code {code,data,message,traceId}}，前端只需读一种结构。
     */
    @PostMapping(consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<UploadResult>> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "version", required = false) String version,
            @RequestParam(value = "source", required = false) String source,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {

        // 上传人只能来自 JWT（P08）：请求头可伪造，用它写 uploader_id 会让审计失真。
        long uploaderId = CurrentUser.require().userId();

        UploadResult result = documentService.upload(
                file, title, version, source, uploaderId, traceId);

        ApiResponse<UploadResult> body = new ApiResponse<>(
                result.code(), result, result.message(), result.traceId());

        return ResponseEntity
                .status(ErrorCodes.httpStatus(result.code()))
                .body(body);
    }
}
