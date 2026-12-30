package com.ncepu.rag.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.TransientDataAccessException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/** 满载由提交线程协助处理，仅重试明确可恢复的数据库异常。 */
final class WritePool implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(WritePool.class);
    private final String name;
    private final ThreadPoolExecutor executor;
    final LongAdder written = new LongAdder(), failed = new LongAdder(), retries = new LongAdder();
    final LongAdder inline = new LongAdder(), abandoned = new LongAdder();

    WritePool(String name, int threads, int capacity) {
        this.name = name;
        executor = new ThreadPoolExecutor(Math.min(2, threads), threads, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(capacity), Thread.ofPlatform().daemon().name(name + "-", 1).factory(),
                (task, pool) -> {
                    inline.increment();
                    task.run();
                });
    }

    void submit(Runnable operation) {
        executor.execute(() -> execute(operation));
    }

    void execute(Runnable operation) {
        try {
            write(() -> { operation.run(); return null; });
        } catch (RuntimeException ex) {
            log.warn("{} 写入失败 type={}", name, ex.getClass().getSimpleName());
        }
    }

    /** 将事务结果交还给 MVC 异步响应，失败不会被当作已保存。 */
    <T> CompletableFuture<T> submitConfirmed(Supplier<T> operation) {
        return CompletableFuture.supplyAsync(() -> write(operation), executor);
    }

    private <T> T write(Supplier<T> operation) {
        for (int attempt = 0; ; attempt++) {
            try {
                T result = operation.get();
                written.increment();
                return result;
            } catch (RuntimeException ex) {
                if (attempt >= 2 || !(ex instanceof TransientDataAccessException)) {
                    failed.increment();
                    throw ex;
                }
                try {
                    Thread.sleep(attempt == 0 ? 200 : 1000);
                    retries.increment();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    failed.increment();
                    throw ex;
                }
            }
        }
    }

    int depth() { return executor.getQueue().size(); }

    void metrics() {
        log.info("{} active={} queued={} written={} inline={} retries={} failed={} abandoned={}",
                name, executor.getActiveCount(), depth(), written.sum(), inline.sum(),
                retries.sum(), failed.sum(), abandoned.sum());
    }

    @Override public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) abandoned.add(executor.shutdownNow().size());
        } catch (InterruptedException ex) {
            abandoned.add(executor.shutdownNow().size());
            Thread.currentThread().interrupt();
        }
        metrics();
    }
}
