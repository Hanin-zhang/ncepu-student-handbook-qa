package com.ncepu.rag.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ncepu.rag.entity.AuditLog;
import com.ncepu.rag.mapper.AuditLogMapper;
import com.ncepu.rag.security.AuthUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 审计留痕（FR-40 / 02 §6.2.8）。
 *
 * <p>三条硬约束：
 * <ol>
 *   <li><b>审计失败不影响主流程</b>：内部吞掉异常只打 WARN。审计是旁路，不能因为它
 *       写库失败就把登录或上传搞成 500。</li>
 *   <li><b>detail 必须脱敏</b>：不写密码、Token、验证码，也不写问题原文（NFR-12 / Q-13）。</li>
 *   <li><b>登录失败也要留痕</b>：此时还没有 userId，靠 {@code detail.username} 关联。</li>
 * </ol>
 */
@Service
public class AuditService {
    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    /** 动作常量：与 02 §6.2.8 的取值保持一致，避免各处字符串漂移。 */
    public static final String LOGIN = "LOGIN";
    public static final String LOGIN_FAIL = "LOGIN_FAIL";
    public static final String PROFILE_UPDATE = "PROFILE_UPDATE";

    private final AuditLogMapper mapper;
    private final ObjectMapper json;

    public AuditService(AuditLogMapper mapper, ObjectMapper json) {
        this.mapper = mapper;
        this.json = json;
    }

    /** 登录成功：操作人已知，直接落 user_id。 */
    public void loginSuccess(AuthUser user, String traceId) {
        record(LOGIN, user.userId(), "USER", String.valueOf(user.userId()),
                "SUCCESS", null, traceId);
    }

    /**
     * 登录失败：只记用户名与失败原因。
     *
     * <p>注意原因文案由调用方传入的是 {@code AuthException.getMessage()}，
     * 其中不含密码；不要在这里接收原始请求对象，否则迟早有人把 {@code password} 写进 detail。
     */
    public void loginFailure(String username, String reason, String traceId) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", username);
        detail.put("reason", reason);
        record(LOGIN_FAIL, null, "USER", null, "FAIL", detail, traceId);
    }

    /** 资料修改：只记改了哪些字段，不记具体值（避免把昵称等个人信息刷进日志）。 */
    public void profileUpdated(Long userId, java.util.List<String> changedFields, String traceId) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("fields", changedFields);
        record(PROFILE_UPDATE, userId, "USER", String.valueOf(userId), "SUCCESS", detail, traceId);
    }

    /**
     * 通用写入。所有入口最终都走这里，保证序列化与异常处理只有一份。
     */
    public void record(String action, Long userId, String resourceType, String resourceId,
                       String result, Map<String, Object> detail, String traceId) {
        try {
            AuditLog entry = new AuditLog();
            entry.setAction(action);
            entry.setUserId(userId);
            entry.setResourceType(resourceType);
            entry.setResourceId(resourceId);
            entry.setResult(result);
            entry.setTraceId(traceId);
            entry.setDetail(detail == null ? null : json.writeValueAsString(detail));
            mapper.insert(entry);
        } catch (JsonProcessingException ex) {
            log.warn("审计 detail 序列化失败 action={} trace_id={}", action, traceId, ex);
        } catch (Exception ex) {
            // 审计是旁路：写库失败不能把主流程拖红，只告警。
            log.warn("审计写入失败 action={} trace_id={}", action, traceId, ex);
        }
    }
}
