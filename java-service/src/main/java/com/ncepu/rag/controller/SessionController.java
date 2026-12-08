package com.ncepu.rag.controller;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.SessionCreateReq;
import com.ncepu.rag.dto.SessionCreatedResp;
import com.ncepu.rag.security.CurrentUser;
import com.ncepu.rag.service.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 会话接口（P09 只交付 R-05 新建）。
 *
 * <p>R-04 列表 / R-06 消息分页 / R-07 删除在 P10；归属校验已收敛在
 * {@link SessionService#requireOwned}，P10 直接复用。
 */
@RestController
@RequestMapping("/api/sessions")
public class SessionController {

    private final SessionService sessionService;

    public SessionController(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    /** R-05：新建会话；请求体可空（空 = 默认标题、默认模型）。 */
    @PostMapping
    public ApiResponse<SessionCreatedResp> create(
            @RequestBody(required = false) SessionCreateReq request,
            HttpServletRequest httpRequest) {
        String traceId = TraceId.fromRequest(httpRequest);
        SessionCreatedResp created = sessionService.create(
                CurrentUser.require().userId(), request);
        return ApiResponse.ok(created, traceId);
    }
}
