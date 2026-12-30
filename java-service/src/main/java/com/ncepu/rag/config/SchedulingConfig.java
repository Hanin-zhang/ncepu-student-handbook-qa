package com.ncepu.rag.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** SSE 心跳使用 SseConfig 的专用执行器，避免被 Spring 定时任务占用。 */
@Configuration(proxyBeanMethods = false)
public class SchedulingConfig {
    public static final String SUMMARY_SCHEDULER = "sessionSummaryScheduler";

    // Spring 按 taskScheduler 这个名称选择未指定调度器的任务（如审核配置热更新）。
    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        return singleThreadScheduler("app-scheduled-");
    }

    @Bean(SUMMARY_SCHEDULER)
    public ThreadPoolTaskScheduler sessionSummaryScheduler() {
        return singleThreadScheduler("session-summary-");
    }

    private static ThreadPoolTaskScheduler singleThreadScheduler(String prefix) {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix(prefix);
        return scheduler;
    }
}
