package com.ncepu.rag.controller;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.AnswerReview.*;
import com.ncepu.rag.security.CurrentUser;
import com.ncepu.rag.service.ReviewService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/reviews")
public class ReviewController {
    private final ReviewService service;

    public ReviewController(ReviewService service) { this.service = service; }

    @GetMapping
    public ApiResponse<Queue> list(@RequestParam(defaultValue="WAITING") Status status,
                                   @RequestParam(defaultValue="1") int page,
                                   @RequestParam(defaultValue="20") int size, HttpServletRequest request) {
        return ApiResponse.ok(service.list(status, page, size), TraceId.fromRequest(request));
    }

    @GetMapping("/{id}")
    public ApiResponse<Detail> detail(@PathVariable long id, HttpServletRequest request) {
        return ApiResponse.ok(service.detail(id), TraceId.fromRequest(request));
    }

    @PostMapping("/{id}/decision")
    public ApiResponse<Void> decide(@PathVariable long id, @RequestBody Decision decision, HttpServletRequest request) {
        String trace = TraceId.fromRequest(request);
        service.decide(id, CurrentUser.require().userId(), decision, trace);
        return ApiResponse.ok(null, trace);
    }
}
