package com.ncepu.rag.controller.admin;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.dto.BannedWordRequest;
import com.ncepu.rag.dto.BannedWordView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.security.CurrentUser;
import com.ncepu.rag.service.BannedWordService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端违禁词接口（P07，R-15~R-18）。
 *
 * <p>与 P05 的上传接口一致，P07 还没有 P08 的 JWT/SecurityContext，因此暂不加
 * {@code @PreAuthorize}；路径保持 {@code /api/admin/**}，P08 的 SecurityFilterChain
 * 一上线就会把整段路径收进 ROLE_ADMIN。
 *
 * <p>{@code X-User-Id} 仍是 P08 之前的占位；没传时 {@code created_by} 落 NULL。
 */
@RestController
@RequestMapping("/api/admin/banned-words")
public class AdminBannedWordController {

    private final BannedWordService bannedWordService;

    public AdminBannedWordController(BannedWordService bannedWordService) {
        this.bannedWordService = bannedWordService;
    }

    /** R-15：列表，可按启用状态过滤。 */
    @GetMapping
    public ApiResponse<PageResult<BannedWordView>> list(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            @RequestParam(value = "enabled", required = false) Boolean enabled,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {
        return ApiResponse.ok(bannedWordService.list(page, size, enabled), traceId);
    }

    /** R-16：新增。 */
    @PostMapping
    public ApiResponse<BannedWordView> create(
            @RequestBody BannedWordRequest request,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {
        // 创建人只能来自 JWT（P08），不再接受可伪造的 X-User-Id。
        return ApiResponse.ok(bannedWordService.create(request, CurrentUser.require().userId()), traceId);
    }

    /** R-17：修改。 */
    @PutMapping("/{id}")
    public ApiResponse<BannedWordView> update(
            @PathVariable("id") long id,
            @RequestBody BannedWordRequest request,
            @RequestHeader(value = "X-Trace-Id", required = false) String traceId) {
        return ApiResponse.ok(bannedWordService.update(id, request), traceId);
    }

    /** R-18：删除，成功返回 204。 */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") long id) {
        bannedWordService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
