package com.ncepu.rag.config;

import com.ncepu.rag.sse.SseBridgeSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;

/**
 * SSE 的两个执行器（P09，03 §3.5 / §3.9）。
 *
 * <p>为什么是两个：
 * <ul>
 *   <li>{@code sseExecutor}：每个流一个**虚拟线程** driver，阻塞等 gRPC 流结束。
 *       绝不能池化——池大小会重新变成并发上限（03 §3.9.4）。</li>
 *   <li>{@code heartbeatScheduler}：**一条平台线程**服务所有流。心跳只是每 15s
 *       往队列投一帧，虚拟线程没有收益，且周期任务用虚拟线程反而不可控。</li>
 * </ul>
 *
 * <p>两者都由 Spring 在关机时 shutdown；每条流自己的 {@code SseSender} 在
 * 流结束时单独 shutdown（见 SseSender）。
 */
@Configuration
public class SseConfig {

    @Bean(destroyMethod = "shutdownNow")
    public ExecutorService sseExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean(destroyMethod = "shutdownNow")
    public ScheduledExecutorService sseHeartbeatScheduler() {
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "sse-heartbeat");
            thread.setDaemon(true);
            return thread;
        };
        return Executors.newScheduledThreadPool(1, factory);
    }

    @Bean
    public SseBridgeSettings sseBridgeSettings(AppProperties props) {
        return SseBridgeSettings.from(props);
    }
}
