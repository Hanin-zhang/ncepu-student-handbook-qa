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
/**
 * 审计留痕（FR-40 / 02 §6.2.8）。
 *
 * 有界队列，满载由调用线程协助写入，非关键日志不做持久化排队。
 * detail 必须脱敏，不写密码、Token、验证码。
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
    public static final String ANSWER_REVIEW = "ANSWER_REVIEW";
    public static final String CHAT_FINISH_FAIL = "CHAT_FINISH_FAIL";
    public static final String DOC_DELETE = "DOC_DELETE";

    private final AuditLogMapper mapper;
    private final ObjectMapper json;

    /** 关闭异步（单测/排障）时直接同步写，便于断言，避免 sleep 造成的 flaky。 */
    private final boolean asyncEnabled;
    private final WritePool writes;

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

        this.writes = new WritePool("audit-writer", writerThreads, queueCapacity);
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
        Runnable insert = () -> mapper.insert(entry);
        if (asyncEnabled) writes.submit(insert);
        else writes.execute(insert);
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

    public long queueDepth() { return writes.depth(); }
    public long droppedCount() { return writes.abandoned.sum(); }
    public long failedCount() { return writes.failed.sum(); }
    public long writtenCount() { return writes.written.sum(); }
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 60000)
    void metrics() { writes.metrics(); }

    @PreDestroy public void shutdown() { writes.close(); }
}
