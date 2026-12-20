package com.ncepu.rag.controller.admin;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.DocumentDeleteResult;
import com.ncepu.rag.dto.DocumentDetailView;
import com.ncepu.rag.dto.DocumentView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.dto.UploadResult;
import com.ncepu.rag.security.CurrentUser;
import com.ncepu.rag.service.DocumentDeletionService;
import com.ncepu.rag.service.DocumentQueryService;
import com.ncepu.rag.service.DocumentService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 文档管理 R-10 至 R-13，SecurityConfig 限定 ADMIN，操作人从 JWT 获取。 */
@RestController
@RequestMapping("/api/admin/documents")
public class AdminDocumentController {

    private final DocumentService documentService;
    private final DocumentQueryService documentQueryService;
    private final DocumentDeletionService deletionService;

    public AdminDocumentController(DocumentService documentService,
                                   DocumentQueryService documentQueryService,
                                   DocumentDeletionService deletionService) {
        this.deletionService = deletionService;
        this.documentService = documentService;
        this.documentQueryService = documentQueryService;
    }

    @DeleteMapping("/{id}")
    public ApiResponse<DocumentDeleteResult> delete(@PathVariable("id") String id, HttpServletRequest request) {
        String trace = TraceId.fromRequest(request);
        request.setAttribute(TraceId.class.getName(), trace);
        return ApiResponse.ok(deletionService.delete(id, CurrentUser.require().userId(), trace), trace);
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
            org.springframework.web.multipart.MultipartHttpServletRequest multipart,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "version", required = false) String version,
            @RequestParam(value = "source", required = false) String source,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {

        if (multipart.getMultiFileMap().values().stream().mapToInt(java.util.List::size).sum() != 1) {
            throw new com.ncepu.rag.service.ChatException(ErrorCodes.PARAM_INVALID, "每次只允许上传一个文件");
        }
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
