package com.ncepu.rag.controller;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.Feedback.*;
import com.ncepu.rag.dto.PageResult;
import com.ncepu.rag.security.CurrentUser;
import com.ncepu.rag.service.FeedbackService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.concurrent.CompletableFuture;

@RestController
public class FeedbackController {
    private final FeedbackService feedback;

    public FeedbackController(FeedbackService feedback) {
        this.feedback = feedback;
    }

    @PutMapping("/api/messages/{id}/feedback")
    public CompletableFuture<ApiResponse<State>> submit(@PathVariable long id, @RequestBody Submission body,
                                                         HttpServletRequest request) {
        String trace = TraceId.fromRequest(request);
        return feedback.submit(id, CurrentUser.require().userId(), body)
                .thenApply(saved -> ApiResponse.ok(saved, trace));
    }

    @GetMapping("/api/admin/feedback")
    public ApiResponse<PageResult<Item>> list(@RequestParam(defaultValue = "1") int page,
                                               @RequestParam(defaultValue = "20") int size,
                                               @RequestParam(required = false) Rating rating,
                                               @RequestParam(required = false) Reason reason,
                                               @RequestParam(required = false) Boolean handled,
                                               HttpServletRequest request) {
        return ApiResponse.ok(feedback.list(page, size, rating, reason, handled), TraceId.fromRequest(request));
    }

    @GetMapping("/api/admin/feedback/{id}")
    public ApiResponse<Detail> detail(@PathVariable long id, HttpServletRequest request) {
        return ApiResponse.ok(feedback.detail(id), TraceId.fromRequest(request));
    }

    @PatchMapping("/api/admin/feedback/{id}/handle")
    public CompletableFuture<ApiResponse<Void>> handle(@PathVariable long id, @RequestBody Handling body,
                                                        HttpServletRequest request) {
        String trace = TraceId.fromRequest(request);
        return feedback.handle(id, CurrentUser.require().userId(), body)
                .thenApply(done -> ApiResponse.ok(done, trace));
    }
}
