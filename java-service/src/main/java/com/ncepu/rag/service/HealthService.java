package com.ncepu.rag.service;

import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.dto.AggregateHealthView;
import com.ncepu.rag.dto.HealthView;
import com.ncepu.rag.grpc.DependencyStatus;
import com.ncepu.rag.grpc.HealthResponse;
import io.grpc.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 健康检查（P10：R-09 自身 / R-19 聚合）。
 *
 * <p><b>为什么分两个接口</b>：R-09 是轻量探活（只回答"Java 进程活着吗"，不碰 DB/gRPC），
 * 适合探针高频调用；R-19 才聚合 Python 与依赖，用于管理后台定位"是哪一层挂了"。
 *
 * <p><b>聚合失败也要返回 200</b>：健康检查的语义是"报告状态"，不是"自己报错"。
 * Python 连不上时返回 DEGRADED + python.error，而不是 5xx——否则监控只能看到
 * "健康接口也挂了"，反而丢掉了原因。
 */
@Service
public class HealthService {

    private static final Logger log = LoggerFactory.getLogger(HealthService.class);

    private final RagServiceClient ragClient;
    private final String version;

    public HealthService(RagServiceClient ragClient,
                         @Value("${app.version:0.0.1-SNAPSHOT}") String version) {
        this.ragClient = ragClient;
        this.version = version;
    }

    /** R-09：只报 Java 自身，毫秒级返回。 */
    public HealthView self() {
        return new HealthView("UP", version);
    }

    /** R-19：Java + Python 聚合；deep=true 时请求 Python 做依赖探测。 */
    public AggregateHealthView aggregate(boolean deep, String traceId) {
        long started = System.nanoTime();
        AggregateHealthView.ComponentHealth javaComponent;
        AggregateHealthView.ComponentHealth pythonComponent;
        List<AggregateHealthView.DependencyView> dependencies = new ArrayList<>();

        long javaMs = (System.nanoTime() - started) / 1_000_000L;
        javaComponent = new AggregateHealthView.ComponentHealth("java", true, version, javaMs, null);

        long pythonStarted = System.nanoTime();
        try {
            HealthResponse response = ragClient.health(traceId, deep);
            long elapsed = (System.nanoTime() - pythonStarted) / 1_000_000L;
            pythonComponent = new AggregateHealthView.ComponentHealth(
                    "python", response.getHealthy(), response.getVersion(), elapsed, null);
            for (DependencyStatus dep : response.getDependenciesList()) {
                dependencies.add(new AggregateHealthView.DependencyView(
                        dep.getName(), dep.getHealthy(), dep.getDetail(), dep.getLatencyMs()));
            }
        } catch (RuntimeException exc) {
            long elapsed = (System.nanoTime() - pythonStarted) / 1_000_000L;
            Status.Code code = Status.fromThrowable(exc).getCode();
            pythonComponent = new AggregateHealthView.ComponentHealth(
                    "python", false, null, elapsed, code.name());
            log.warn("聚合健康：Python 探测失败 code={} trace_id={}", code, traceId);
        }

        boolean healthy = javaComponent.healthy() && pythonComponent.healthy()
                && dependencies.stream().allMatch(AggregateHealthView.DependencyView::healthy);
        return new AggregateHealthView(healthy ? "UP" : "DEGRADED",
                javaComponent, pythonComponent, dependencies);
    }
}
