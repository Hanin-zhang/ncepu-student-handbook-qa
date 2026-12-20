package com.ncepu.rag.controller;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.DailyQuotaView;
import com.ncepu.rag.dto.ChatReq;
import com.ncepu.rag.security.AuthUser;
import com.ncepu.rag.security.CurrentUser;
import com.ncepu.rag.service.ChatContext;
import com.ncepu.rag.service.ChatService;
import com.ncepu.rag.service.DailyQuotaService;
import com.ncepu.rag.sse.SseStreamBridge;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * R-08：提问，SSE 流式响应（P09）。
 *
 * <p><b>错误边界</b>：{@code prepare()} 在返回 emitter 之前完成，失败走 JSON
 * （scoped advice → {@code ApiResponse} + HTTP 状态码）；一旦开始写 SSE，
 * 所有失败只能走 {@code error} 帧。控制器**不写** {@code produces=text/event-stream}，
 * 否则 prepare 异常的内容协商可能变成 406（P09 修正）。
 *
 * <p>请求线程只做 prepare 并把响应类型/头设好，随后立即归还；流处理在
 * {@link SseStreamBridge} 的虚拟线程上。
 */
@RestController
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    private final ChatService chatService;
    private final SseStreamBridge sseStreamBridge;

    private final DailyQuotaService quotaService;

    public ChatController(ChatService chatService, SseStreamBridge sseStreamBridge,
                          DailyQuotaService quotaService) {
        this.quotaService = quotaService;
        this.chatService = chatService;
        this.sseStreamBridge = sseStreamBridge;
    }

    @GetMapping("/api/chat/quota")
    public ApiResponse<DailyQuotaView> quota(HttpServletRequest request) {
        return ApiResponse.ok(quotaService.current(CurrentUser.require()), TraceId.fromRequest(request));
    }

    @PostMapping("/api/chat")
    public SseEmitter chat(@RequestBody @Valid ChatReq req,
                           HttpServletRequest request,
                           HttpServletResponse response) {
        AuthUser user = CurrentUser.require();
        String traceId = TraceId.fromRequest(request);

        ChatContext ctx = chatService.prepare(user, req, traceId);

        // 在返回 emitter 之前显式声明响应类型；控制器不写 produces，避免异常分支 406。
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        response.setHeader("Cache-Control", "no-cache");
        // Nginx 反代必须关闭缓冲，否则前端会等到整段结束才看到第一帧（P12 也会配）。
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("X-Trace-Id", ctx.traceId());

        // 04 P09 验收：请求线程确实是虚拟线程。只记布尔值，不记问题原文。
        log.info("chat request thread virtual={} trace_id={} session_id={}",
                Thread.currentThread().isVirtual(), ctx.traceId(), ctx.sessionId());

        return sseStreamBridge.start(ctx);
    }
}
