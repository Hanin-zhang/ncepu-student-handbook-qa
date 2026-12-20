package com.ncepu.rag.config;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ncepu.rag.entity.ChatMessage;
import com.ncepu.rag.entity.ChatMessageStatus;
import com.ncepu.rag.entity.ChatRole;
import com.ncepu.rag.mapper.ChatMessageMapper;
import com.ncepu.rag.service.DailyQuotaService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** 启动时和运行中兜底清理 PENDING。快速重启时，刚遗留的消息可能尚未达到阈值。 */
@Component
public class ChatPendingSweeper implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ChatPendingSweeper.class);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("chat-pending-sweeper").factory());
    private final ChatMessageMapper messageMapper;
    private final DailyQuotaService quotaService;
    private final TransactionTemplate transactions;
    private final long staleMinutes;

    public ChatPendingSweeper(ChatMessageMapper messageMapper, AppProperties props,
                              DailyQuotaService quotaService, TransactionTemplate transactions) {
        this.messageMapper = messageMapper;
        this.quotaService = quotaService;
        this.transactions = transactions;
        // 定时扫描不能误收仍在等待 gRPC 的流。
        this.staleMinutes = Math.max(props.chat().pendingStaleMinutes(),
                (props.rag().timeouts().chatMs() + 5_000L) / 60_000L + 1);
    }

    @Override
    public void run(ApplicationArguments args) {
        scheduler.scheduleWithFixedDelay(this::sweep, 0, 1, TimeUnit.MINUTES);
    }

    @PreDestroy
    void stop() {
        scheduler.shutdownNow();
    }

    void sweep() {
        try {
            var stale = messageMapper.selectList(Wrappers.<ChatMessage>query()
                    .select("id")
                    .eq("role", ChatRole.ASSISTANT.name())
                    .eq("status", ChatMessageStatus.PENDING.name())
                    .apply("created_at < DATE_SUB(NOW(3), INTERVAL {0} MINUTE)", staleMinutes)
                    .orderByAsc("created_at")
                    .last("LIMIT 100"));
            for (ChatMessage message : stale) {
                transactions.executeWithoutResult(tx -> {
                    int affected = messageMapper.update(null, Wrappers.<ChatMessage>update()
                            .eq("id", message.getId())
                            .eq("status", ChatMessageStatus.PENDING.name())
                            .set("status", ChatMessageStatus.ERROR.name()));
                    if (affected == 1) {
                        quotaService.refund(message.getId());
                        log.warn("清理过期 PENDING message_id={}", message.getId());
                    }
                });
            }
        } catch (RuntimeException exc) {
            log.warn("清理过期 PENDING 失败，下轮重试：{}", exc.toString());
        }
    }
}
