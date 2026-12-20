package com.ncepu.rag.config;

import com.ncepu.rag.service.DocumentDeletionService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** 仅标记卡住的删除。恢复动作由管理员确认，绝不自动重删。 */
@Component
public class DocumentDeletingSweeper implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DocumentDeletingSweeper.class);
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("document-deleting-sweeper").factory());
    private final DocumentDeletionService deletions;
    private final long timeoutSeconds;

    public DocumentDeletingSweeper(DocumentDeletionService deletions, AppProperties props) {
        this.deletions = deletions;
        timeoutSeconds = Math.max(300, props.rag().timeouts().unaryMs() / 1000 + 30);
    }

    @Override
    public void run(ApplicationArguments args) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                deletions.expireStale(timeoutSeconds);
            } catch (RuntimeException exc) {
                log.warn("扫描超时删除失败，下轮继续：{}", exc.toString());
            }
        }, 0, 1, TimeUnit.MINUTES);
    }

    @PreDestroy
    void stop() {
        scheduler.shutdownNow();
    }
}
