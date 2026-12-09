package com.ncepu.rag.controller;

import com.ncepu.rag.common.ApiResponse;
import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.dto.HealthView;
import com.ncepu.rag.service.HealthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** R-09：Java 自身健康（需登录；轻量、不探依赖）。 */
@RestController
public class HealthController {

    private final HealthService healthService;

    public HealthController(HealthService healthService) {
        this.healthService = healthService;
    }

    @GetMapping("/api/health")
    public ApiResponse<HealthView> health(HttpServletRequest request) {
        return ApiResponse.ok(healthService.self(), TraceId.fromRequest(request));
    }
}
