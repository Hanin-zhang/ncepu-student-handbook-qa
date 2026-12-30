package com.ncepu.rag.controller;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.MessageView;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.dto.SessionCreateReq;
import com.ncepu.rag.dto.SessionCreatedResp;
import com.ncepu.rag.dto.SessionMemoryReq;
import com.ncepu.rag.dto.SessionMemoryResp;
import com.ncepu.rag.dto.SessionModelReq;
import com.ncepu.rag.dto.SessionModelResp;
import com.ncepu.rag.dto.SessionTitleReq;
import com.ncepu.rag.dto.SessionTitleResp;
import com.ncepu.rag.dto.SessionView;
import com.ncepu.rag.dto.SessionSummary;
import com.ncepu.rag.dto.SessionWindow;
import com.ncepu.rag.security.CurrentUser;
import com.ncepu.rag.service.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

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

    /** R-04：我的会话列表（按最近活跃倒序）。 */
    @GetMapping
    public ApiResponse<PageResult<SessionView>> list(
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            HttpServletRequest httpRequest) {
        PageResult<SessionView> result = sessionService.list(
                CurrentUser.require().userId(), page, size);
        return ApiResponse.ok(result, TraceId.fromRequest(httpRequest));
    }

    @GetMapping("/window")
    public ApiResponse<SessionWindow> window(@RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size, HttpServletRequest request) {
        int limit = size != null ? size : (cursor == null || cursor.isEmpty() ? 40 : 20);
        return ApiResponse.ok(sessionService.window(CurrentUser.require().userId(), cursor, limit),
                TraceId.fromRequest(request));
    }

    @GetMapping("/{id}")
    public ApiResponse<SessionSummary> summary(@PathVariable String id, HttpServletRequest request) {
        return ApiResponse.ok(SessionSummary.of(sessionService.requireOwned(parseId(id),
                CurrentUser.require().userId())), TraceId.fromRequest(request));
    }

    public record PinRequest(Boolean pinned) {}

    @PatchMapping("/{id}/pin")
    public ApiResponse<SessionSummary> pin(@PathVariable String id, @RequestBody PinRequest body,
                                          HttpServletRequest request) {
        return ApiResponse.ok(sessionService.pin(parseId(id), CurrentUser.require().userId(), body.pinned()),
                TraceId.fromRequest(request));
    }

    @GetMapping("/{id}/memory")
    public ApiResponse<SessionMemoryResp> memory(@PathVariable("id") String id, HttpServletRequest request) {
        var result = sessionService.getMemory(parseId(id), CurrentUser.require().userId());
        return ApiResponse.ok(result, TraceId.fromRequest(request));
    }

    @PatchMapping("/{id}/memory")
    public ApiResponse<SessionMemoryResp> updateMemory(@PathVariable("id") String id,
                                                       @RequestBody SessionMemoryReq body,
                                                       HttpServletRequest request) {
        var result = sessionService.updateMemory(
                parseId(id), CurrentUser.require().userId(), body.memoryEnabled());
        return ApiResponse.ok(result, TraceId.fromRequest(request));
    }

    @GetMapping("/{id}/answers")
    public ApiResponse<List<MessageView>> answers(@PathVariable("id") String id,
            @RequestParam("ids") List<Long> ids, HttpServletRequest request) {
        return ApiResponse.ok(sessionService.answers(parseId(id), CurrentUser.require().userId(), ids),
                TraceId.fromRequest(request));
    }

    /** R-06：会话消息分页（含引用回显），页内按时间正序。 */
    @GetMapping("/{id}/messages")
    public ApiResponse<PageResult<MessageView>> messages(
            @PathVariable("id") String id,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            HttpServletRequest httpRequest) {
        PageResult<MessageView> result = sessionService.messages(
                parseId(id), CurrentUser.require().userId(), page, size);
        return ApiResponse.ok(result, TraceId.fromRequest(httpRequest));
    }

    /** R-26：手动改标题（改后标记 USER，自动生成不再覆盖）。 */
    @PatchMapping("/{id}")
    public ApiResponse<SessionTitleResp> rename(@PathVariable("id") String id,
                                                @RequestBody(required = false) SessionTitleReq req,
                                                HttpServletRequest httpRequest) {
        SessionTitleResp resp = sessionService.updateTitle(
                parseId(id), CurrentUser.require().userId(), req == null ? null : req.title());
        return ApiResponse.ok(resp, TraceId.fromRequest(httpRequest));
    }

    /** 切换当前会话模型：只改本次会话的 model_id，不新建会话、不影响历史消息。 */
    @PatchMapping("/{id}/model")
    public ApiResponse<SessionModelResp> updateModel(@PathVariable("id") String id,
                                                     @RequestBody(required = false) SessionModelReq req,
                                                     HttpServletRequest httpRequest) {
        SessionModelResp resp = sessionService.updateModel(
                parseId(id), CurrentUser.require().userId(), req == null ? null : req.modelId());
        return ApiResponse.ok(resp, TraceId.fromRequest(httpRequest));
    }

    /** R-07：删除会话（逻辑删除），成功 204。 */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") String id,
                                       HttpServletRequest httpRequest) {
        sessionService.softDelete(parseId(id), CurrentUser.require().userId());
        return ResponseEntity.noContent()
                .header("X-Trace-Id", TraceId.fromRequest(httpRequest))
                .build();
    }

    /** sessionId 对外是字符串；非法值按参数错误处理，不落到「会话不存在」。 */
    private long parseId(String raw) {
        try {
            long value = Long.parseLong(raw == null ? "" : raw.trim());
            if (value <= 0) {
                throw new NumberFormatException("非正数");
            }
            return value;
        } catch (NumberFormatException exc) {
            throw new com.ncepu.rag.service.ChatException(
                    com.ncepu.rag.common.ErrorCodes.PARAM_INVALID, "会话 id 非法");
        }
    }
}
