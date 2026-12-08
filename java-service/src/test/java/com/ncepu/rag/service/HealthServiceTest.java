package com.ncepu.rag.service;

import com.ncepu.rag.client.RagServiceClient;
import com.ncepu.rag.dto.AggregateHealthView;
import com.ncepu.rag.dto.HealthView;
import com.ncepu.rag.grpc.DependencyStatus;
import com.ncepu.rag.grpc.HealthResponse;
import io.grpc.Status;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** P10：R-09 轻量健康 / R-19 聚合健康。 */
class HealthServiceTest {

    private RagServiceClient ragClient;
    private HealthService service;

    @BeforeEach
    void setUp() {
        ragClient = mock(RagServiceClient.class);
        service = new HealthService(ragClient, "1.0.0-test");
    }

    @Test
    @DisplayName("R-09：不探依赖，只报自身 UP 与版本")
    void selfIsLightweight() {
        HealthView view = service.self();

        assertThat(view.status()).isEqualTo("UP");
        assertThat(view.version()).isEqualTo("1.0.0-test");
    }

    @Test
    @DisplayName("R-19：Python 健康 + 依赖全绿 → UP，依赖字段完整映射")
    void aggregateUp() {
        HealthResponse response = HealthResponse.newBuilder()
                .setHealthy(true).setService("rag-service").setVersion("0.3.0")
                .addDependencies(DependencyStatus.newBuilder()
                        .setName("qdrant").setHealthy(true).setDetail("ok").setLatencyMs(7))
                .build();
        when(ragClient.health(anyString(), anyBoolean())).thenReturn(response);

        AggregateHealthView view = service.aggregate(true, "t-1");

        assertThat(view.status()).isEqualTo("UP");
        assertThat(view.python().healthy()).isTrue();
        assertThat(view.dependencies()).hasSize(1);
        assertThat(view.dependencies().get(0).name()).isEqualTo("qdrant");
        assertThat(view.dependencies().get(0).latencyMs()).isEqualTo(7);
        verify(ragClient).health("t-1", true);
    }

    @Test
    @DisplayName("R-19：Python 连不上 → DEGRADED + error，而不是接口 5xx")
    void aggregateDegradedWhenPythonDown() {
        when(ragClient.health(anyString(), anyBoolean()))
                .thenThrow(Status.UNAVAILABLE.withDescription("connect refused").asRuntimeException());

        AggregateHealthView view = service.aggregate(false, "t-2");

        assertThat(view.status()).isEqualTo("DEGRADED");
        assertThat(view.java().healthy()).isTrue();
        assertThat(view.python().healthy()).isFalse();
        assertThat(view.python().error()).isEqualTo("UNAVAILABLE");
        assertThat(view.dependencies()).isEmpty();
    }

    @Test
    @DisplayName("R-19：依赖里有一项不健康 → DEGRADED")
    void aggregateDegradedWhenDependencyDown() {
        HealthResponse response = HealthResponse.newBuilder()
                .setHealthy(true).setVersion("0.3.0")
                .addDependencies(DependencyStatus.newBuilder()
                        .setName("qdrant").setHealthy(false).setDetail("timeout"))
                .build();
        when(ragClient.health(anyString(), anyBoolean())).thenReturn(response);

        AggregateHealthView view = service.aggregate(true, "t-3");

        assertThat(view.status()).isEqualTo("DEGRADED");
        assertThat(view.dependencies().get(0).healthy()).isFalse();
    }
}
