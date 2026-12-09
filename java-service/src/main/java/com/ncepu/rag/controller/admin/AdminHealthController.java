package com.ncepu.rag.controller.admin;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.AggregateHealthView;
import com.ncepu.rag.service.HealthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** R-19：聚合健康（ADMIN）。 */
@RestController
@RequestMapping("/api/admin/health")
public class AdminHealthController {

    private final HealthService healthService;

    public AdminHealthController(HealthService healthService) {
        this.healthService = healthService;
    }

    /**
     * @param deep true 时请求 Python 做依赖级探测；默认 false（只看进程存活）。
     */
    @GetMapping
    public ApiResponse<AggregateHealthView> health(
            @RequestParam(value = "deep", defaultValue = "false") boolean deep,
            HttpServletRequest request) {
        return ApiResponse.ok(
                healthService.aggregate(deep, TraceId.fromRequest(request)),
                TraceId.fromRequest(request));
    }
}
