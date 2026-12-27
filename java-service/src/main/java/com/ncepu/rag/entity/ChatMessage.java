package com.ncepu.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * {@code chat_message}（02 §6.2.4 / 03 §6）。
 *
 * <p>一次问答写两行：{@code USER}（问题，插入即 OK）与 {@code ASSISTANT}
 * （先 PENDING，流结束后改 OK/REFUSED/ERROR）。{@code uk_trace_role(trace_id, role)}
 * 就是幂等键：同一条 trace 重试时不会重复调用 LLM。
 *
 * <p>{@code refusal_reason} 存**去前缀**的值（{@code OUT_OF_DOMAIN} 等），
 * 与 SSE 契约一致，避免前端看到 proto 枚举名。
 */
@TableName("chat_message")
public class ChatMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long sessionId;
    private Long userId;
    private String role;
    private String content;
    private String status;
    private String refusalReason;
    private String modelId;
    private String traceId;
    private Integer latencyMs;
    private LocalDateTime createdAt;
    private LocalDate quotaDate;
    private Integer reviewMode;

    public Integer getReviewMode() { return reviewMode; }
    public void setReviewMode(Integer reviewMode) { this.reviewMode = reviewMode; }

    public LocalDate getQuotaDate() {
        return quotaDate;
    }

    public void setQuotaDate(LocalDate quotaDate) {
        this.quotaDate = quotaDate;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getSessionId() {
        return sessionId;
    }

    public void setSessionId(Long sessionId) {
        this.sessionId = sessionId;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getRefusalReason() {
        return refusalReason;
    }

    public void setRefusalReason(String refusalReason) {
        this.refusalReason = refusalReason;
    }

    public String getModelId() {
        return modelId;
    }

    public void setModelId(String modelId) {
        this.modelId = modelId;
    }

    public String getTraceId() {
        return traceId;
    }

    public void setTraceId(String traceId) {
        this.traceId = traceId;
    }

    public Integer getLatencyMs() {
        return latencyMs;
    }

    public void setLatencyMs(Integer latencyMs) {
        this.latencyMs = latencyMs;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }
}
