package com.ncepu.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ncepu.rag.entity.AuditLog;
import com.ncepu.rag.mapper.AuditLogMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 审计异步化的两个关键行为：最终会写入、队列满不阻塞业务线程。 */
class AuditAsyncTest {

    private final AuditLogMapper mapper = mock(AuditLogMapper.class);
    private final ObjectMapper json = new ObjectMapper();

    @Test
    @DisplayName("异步模式下 record 立即返回，随后由写线程落库")
    void asyncEventuallyWritten() throws Exception {
        AtomicInteger inserts = new AtomicInteger();
        when(mapper.insert(any(AuditLog.class))).thenAnswer(invocation -> {
            inserts.incrementAndGet();
            return 1;
        });
        AuditService service = new AuditService(mapper, json, true, 100, 2);

        long start = System.nanoTime();
        service.record("LOGIN", 1L, "USER", "1", "SUCCESS", null, "t-async");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        // 调用方不应等待写库完成（这里只是弱断言：毫秒级返回即可）
        assertThat(elapsedMs).isLessThan(200);

        long deadline = System.currentTimeMillis() + 3000;
        while (inserts.get() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(inserts.get()).isEqualTo(1);
        assertThat(service.writtenCount()).isEqualTo(1);
        service.shutdown();
    }

    @Test
    @DisplayName("队列满时丢弃并计数，调用方不阻塞")
    void queueFullDropsWithoutBlocking() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        when(mapper.insert(any(AuditLog.class))).thenAnswer(invocation -> {
            release.await(5, TimeUnit.SECONDS);   // 卡住唯一的写线程
            return 1;
        });
        // 1 个写线程 + 容量 1 的队列：第 1 条在跑、第 2 条排队，其余必然被拒
        AuditService service = new AuditService(mapper, json, true, 1, 1);

        for (int i = 0; i < 5; i++) {
            service.record("LOGIN", 1L, "USER", "1", "SUCCESS", null, "t-" + i);
        }

        assertThat(service.droppedCount()).isGreaterThan(0);

        release.countDown();
        service.shutdown();
    }
}
