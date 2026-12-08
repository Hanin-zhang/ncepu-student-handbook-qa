package com.ncepu.rag.dto;

import java.util.List;

/**
 * R-19：聚合健康。
 *
 * @param status        UP / DEGRADED（任一组件不健康）
 * @param java          Java 自身
 * @param python        Python 侧（调 gRPC HealthCheck）
 * @param dependencies  Python 上报的依赖明细（Qdrant / LLM 等；当前 Python 尚未实现探活，可能为空）
 */
public record AggregateHealthView(
        String status,
        ComponentHealth java,
        ComponentHealth python,
        List<DependencyView> dependencies) {

    public AggregateHealthView {
        dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
    }

    /** 一个组件的健康度；{@code error} 只在探测失败时有值。 */
    public record ComponentHealth(
            String name,
            boolean healthy,
            String version,
            Long latencyMs,
            String error) {
    }

    /** Python 上报的依赖项（字段对齐 proto DependencyStatus）。 */
    public record DependencyView(String name, boolean healthy, String detail, Long latencyMs) {
    }
}
