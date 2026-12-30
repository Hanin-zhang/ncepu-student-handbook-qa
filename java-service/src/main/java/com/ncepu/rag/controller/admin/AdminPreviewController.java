package com.ncepu.rag.controller.admin;

import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.ErrorCodes;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.entity.DocDocument;
import com.ncepu.rag.mapper.DocDocumentMapper;
import com.ncepu.rag.service.ChatException;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.prepost.PreAuthorize;

@RestController
@RequestMapping("/api/admin/documents")
public class AdminPreviewController {
    private final DocDocumentMapper documents;
    private final RagServiceClient rag;

    public AdminPreviewController(DocDocumentMapper documents, RagServiceClient rag) {
        this.documents = documents;
        this.rag = rag;
    }

    private DocDocument requireSuccess(String id) {
        var doc = documents.selectById(id);
        if (doc == null) throw new ChatException(ErrorCodes.NOT_FOUND, "文档不存在");
        if (!"SUCCESS".equals(doc.getStatus())) {
            throw new ChatException(ErrorCodes.STATE_CONFLICT, "仅已入库的文档可以预览");
        }
        return doc;
    }

    @GetMapping("/{id}/chunks/{index}")
    @PreAuthorize("hasRole('ADMIN') or (hasRole('REVIEWER') and " +
            "@reviewService.canReadChunk(#request.getParameter('review'), #id, #index))")
    public ResponseEntity<ApiResponse<String>> chunk(@PathVariable("id") String id,
            @PathVariable("index") int index, HttpServletRequest request) {
        var doc = requireSuccess(id);
        if (index < 0 || doc.getChunkCount() == null || index >= doc.getChunkCount()) {
            throw new ChatException(ErrorCodes.NOT_FOUND, "分块不存在");
        }
        String trace = TraceId.fromRequest(request);
        request.setAttribute(TraceId.class.getName(), trace);
        try {
            String text = rag.chunkText(doc.getId(), index, trace);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(text, trace));
        } catch (StatusRuntimeException ex) {
            if (ex.getStatus().getCode() == Status.Code.NOT_FOUND)
                throw new ChatException(ErrorCodes.NOT_FOUND, "未找到该分块的正文");
            throw new ChatException(ErrorCodes.fromGrpcStatus(ex.getStatus()), "分块正文暂不可用，请稍后重试");
        }
    }

    @GetMapping("/{id}/preview")
    public ResponseEntity<byte[]> preview(@PathVariable("id") String id,
            @RequestParam(value = "original", defaultValue = "false") boolean original,
            HttpServletRequest request) {
        var doc = requireSuccess(id);
        if (original && !"application/pdf".equals(doc.getMimeType())) {
            throw new ChatException(ErrorCodes.PARAM_INVALID, "仅 PDF 提供原始页面");
        }
        String trace = TraceId.fromRequest(request);
        request.setAttribute(TraceId.class.getName(), trace);
        try {
            byte[] data = rag.preview(doc.getId(), original, trace);
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .header("X-Content-Type-Options", "nosniff")
                    .contentType(original ? MediaType.APPLICATION_PDF : MediaType.APPLICATION_JSON)
                    .body(data);
        } catch (StatusRuntimeException ex) {
            if (ex.getStatus().getCode() == Status.Code.NOT_FOUND)
                throw new ChatException(ErrorCodes.NOT_FOUND, "预览文件不存在");
            throw new ChatException(ErrorCodes.fromGrpcStatus(ex.getStatus()), "预览服务暂不可用");
        }
    }
}
