package com.ncepu.rag.controller.admin;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.AuditLogView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.service.AdminLogQueryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** R-20：审计日志查询（ADMIN）。 */
@RestController
@RequestMapping("/api/admin/audit-logs")
public class AdminAuditLogController {

    private final AdminLogQueryService queryService;

    public AdminAuditLogController(AdminLogQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping
    public ApiResponse<PageResult<AuditLogView>> list(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            @RequestParam(value = "action", required = false) String action,
            @RequestParam(value = "userId", required = false) Long userId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            HttpServletRequest request) {
        return ApiResponse.ok(
                queryService.auditLogs(page, size, action, userId, from, to),
                TraceId.fromRequest(request));
    }
}
