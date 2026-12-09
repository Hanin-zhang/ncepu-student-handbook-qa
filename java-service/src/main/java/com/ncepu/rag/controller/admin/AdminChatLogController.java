package com.ncepu.rag.controller.admin;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.ChatLogView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.service.AdminLogQueryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** R-14：全站问答日志（ADMIN）。 */
@RestController
@RequestMapping("/api/admin/chat-logs")
public class AdminChatLogController {

    private final AdminLogQueryService queryService;

    public AdminChatLogController(AdminLogQueryService queryService) {
        this.queryService = queryService;
    }

    @GetMapping
    public ApiResponse<PageResult<ChatLogView>> list(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            @RequestParam(value = "refused", required = false) Boolean refused,
            @RequestParam(value = "userId", required = false) Long userId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            HttpServletRequest request) {
        return ApiResponse.ok(
                queryService.chatLogs(page, size, refused, userId, from, to),
                TraceId.fromRequest(request));
    }
}
