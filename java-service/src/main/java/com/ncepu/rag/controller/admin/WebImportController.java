package com.ncepu.rag.controller.admin;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.UploadResult;
import com.ncepu.rag.security.CurrentUser;
import com.ncepu.rag.service.WebImportService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class WebImportController {
    private final WebImportService service;

    public WebImportController(WebImportService service) {
        this.service = service;
    }

    public record Link(String url) {}

    @PostMapping("/api/admin/documents/web/preview")
    public ApiResponse<WebImportService.Preview> preview(@RequestBody Link input, HttpServletRequest request) {
        return ApiResponse.ok(service.preview(input.url(), CurrentUser.require().userId()), TraceId.fromRequest(request));
    }

    @PostMapping("/api/admin/documents/web/confirm")
    public ResponseEntity<ApiResponse<UploadResult>> confirm(@RequestBody WebImportService.Confirmation input,
                                                             HttpServletRequest request) {
        var result = service.confirm(input, CurrentUser.require().userId(), TraceId.fromRequest(request));
        return ResponseEntity.status(ErrorCodes.httpStatus(result.code()))
                .body(new ApiResponse<>(result.code(), result, result.message(), result.traceId()));
    }

    @GetMapping("/api/documents/{id}/web-source")
    public ApiResponse<Link> link(@PathVariable String id, HttpServletRequest request) {
        return ApiResponse.ok(new Link(service.link(id)), TraceId.fromRequest(request));
    }
}
