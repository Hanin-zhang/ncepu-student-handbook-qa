package com.ncepu.rag.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ncepu.rag.entity.AuditLog;
import com.ncepu.rag.mapper.AuditLogMapper;
import com.ncepu.rag.security.AuthUser;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 审计留痕（FR-40 / 02 §6.2.8）。
 *
 * <p><b>为什么异步</b>：审计是旁路，不该让登录/上传多等一次 INSERT。但异步的正确目标是
 * 「限制并发写库的线程数」，不是「把线程变轻」——所以用<b>固定 4 线程 + 有界队列</b>，
 * 而不是每条审计起一个虚拟线程（那只会把连接池挤爆）。
 *
 * <p><b>为什么不要事务</b>：每条审计就是一次单行 INSERT，自动提交本身即原子操作，
 * 加 {@code @Transactional} 只会多一次 BEGIN/COMMIT 往返；审计也不参与业务原子性
 * （业务回滚时审计照样可以保留，本来就是"发生过"的记录）。
 *
 * <p>三条硬约束：
 * <ol>
 *   <li>失败不影响主流程：写库异常只 WARN，计入 failed；</li>
 *   <li>队列满即丢弃并计数（{@code audit.drop}），不阻塞业务线程；</li>
 *   <li>detail 必须脱敏：不写密码、Token、验证码。</li>
 * </ol>
 */
@Service
public class AuditService {
    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    public static final String LOGIN = "LOGIN";
    public static final String LOGIN_FAIL = "LOGIN_FAIL";
    public static final String PROFILE_UPDATE = "PROFILE_UPDATE";

    /**
     * 问答收尾落库失败（P09）。不拖垮流：响应已经写完，只留痕供人工对账。
     * detail 只放状态、消息 id 与计数，不放问题/答案正文。
     */
    public static final String CHAT_FINISH_FAIL = "CHAT_FINISH_FAIL";
    public static final String DOC_DELETE = "DOC_DELETE";

    private final AuditLogMapper mapper;
    private final ObjectMapper json;

    /** 关闭异步（单测/排障）时直接同步写，便于断言，避免 sleep 造成的 flaky。 */
    private final boolean asyncEnabled;
    private final ThreadPoolExecutor executor;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private final AtomicLong written = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();

    /** 两个构造器时 Spring 必须知道用哪个，这里显式标注主构造器。 */
    @Autowired
    public AuditService(
            AuditLogMapper mapper,
            ObjectMapper json,
            @Value("${audit.async.enabled:true}") boolean asyncEnabled,
            @Value("${audit.async.queue-capacity:2000}") int queueCapacity,
            @Value("${audit.async.writer-threads:4}") int writerThreads) {
        this.mapper = mapper;
        this.json = json;
        this.asyncEnabled = asyncEnabled;

        RejectedExecutionHandler dropAndCount = (task, pool) -> {
            long total = dropped.incrementAndGet();
            // 只在第 1 次与之后每 100 次打日志，避免队列持续满时刷爆日志
            if (total == 1 || total % 100 == 0) {
                log.warn("审计队列已满，丢弃任务累计 {} 条（queue_capacity={}）", total, queueCapacity);
            }
        };
        this.executor = new ThreadPoolExecutor(
                Math.max(1, writerThreads), Math.max(1, writerThreads),
                0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(1, queueCapacity)),
                runnable -> {
                    Thread thread = new Thread(runnable, "audit-writer");
                    thread.setDaemon(true);
                    return thread;
                },
                dropAndCount);
    }

    /** 供单测直接构造（同步模式）。 */
    public AuditService(AuditLogMapper mapper, ObjectMapper json) {
        this(mapper, json, false, 2000, 4);
    }

    public void loginSuccess(AuthUser user, String traceId) {
        record(LOGIN, user.userId(), "USER", String.valueOf(user.userId()),
                "SUCCESS", null, traceId);
    }

    /**
     * 登录失败：只记用户名与失败原因。
     *
     * <p>不要把原始请求对象传进来，否则迟早有人把 password 写进 detail。
     */
    public void loginFailure(String username, String reason, String traceId) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", username);
        detail.put("reason", reason);
        record(LOGIN_FAIL, null, "USER", null, "FAIL", detail, traceId);
    }

    /** 资料修改：只记改了哪些字段，不记具体值。 */
    public void profileUpdated(Long userId, List<String> changedFields, String traceId) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("fields", changedFields);
        record(PROFILE_UPDATE, userId, "USER", String.valueOf(userId), "SUCCESS", detail, traceId);
    }

    /**
     * 通用写入。所有入口最终都走这里，保证序列化与异常处理只有一份。
     */
    public void record(String action, Long userId, String resourceType, String resourceId,
                       String result, Map<String, Object> detail, String traceId) {
        AuditLog entry = build(action, userId, resourceType, resourceId, result, detail, traceId);
        if (entry == null) {
            return;
        }
        if (!asyncEnabled) {
            insert(entry);
            return;
        }
        if (closed.get()) {
            // 关机中：直接同步写最后一批，避免"已经没人取队列"却还在入队
            insert(entry);
            return;
        }
        executor.execute(() -> insert(entry));
    }

    private AuditLog build(String action, Long userId, String resourceType, String resourceId,
                           String result, Map<String, Object> detail, String traceId) {
        AuditLog entry = new AuditLog();
        entry.setAction(action);
        entry.setUserId(userId);
        entry.setResourceType(resourceType);
        entry.setResourceId(resourceId);
        entry.setResult(result);
        entry.setTraceId(traceId);
        if (detail != null) {
            try {
                entry.setDetail(json.writeValueAsString(detail));
            } catch (JsonProcessingException ex) {
                log.warn("审计 detail 序列化失败 action={} trace_id={}", action, traceId, ex);
                entry.setDetail(null);
            }
        }
        return entry;
    }

    private void insert(AuditLog entry) {
        try {
            mapper.insert(entry);
            written.incrementAndGet();
        } catch (Exception ex) {
            // 审计是旁路：写库失败不能把主流程拖红，只告警。
            failed.incrementAndGet();
            log.warn("审计写入失败 action={} trace_id={}", entry.getAction(), entry.getTraceId(), ex);
        }
    }

    /** 队列深度 / 丢弃数 / 失败数，供运维排查（未接入指标系统前用日志读取）。 */
    public long queueDepth() {
        return executor.getQueue().size();
    }

    public long droppedCount() {
        return dropped.get();
    }

    public long failedCount() {
        return failed.get();
    }

    public long writtenCount() {
        return written.get();
    }

    /** 关机时停止接收并尽量写完队列里的一批；超过 5s 直接放弃，避免拖住停机。 */
    @PreDestroy
    public void shutdown() {
        closed.set(true);
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                int abandoned = executor.shutdownNow().size();
                log.warn("审计线程池未在 5s 内清空，强制结束，遗留 {} 条", abandoned);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
        log.info("审计收尾：写入 {} 条，失败 {} 条，丢弃 {} 条",
                written.get(), failed.get(), dropped.get());
    }
}
