package com.ncepu.rag.entity;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 文档状态机（02 §6.2.6 末尾「状态迁移白名单」表，唯一权威）。
 *
 * <p>为什么不在 Service 里散着写 {@code if (status == ...)}：状态迁移是审计/排障时
 * 最先被问到的东西（「这份文档为什么卡在 UPLOADING？」），必须有一处可以整体核对的
 * 白名单。白名单外的迁移一律抛 {@link IllegalStateException}，不做「尽量往前走」的兜底。
 *
 * <p>注意：**不含任何审核态**（UD-02）。
 */
public enum DocumentStatus {

    PENDING,
    UPLOADING,
    PROCESSING,
    SUCCESS,
    FAILED,
    DELETING,
    DELETE_FAILED,
    CLEANUP_FAILED,
    DELETED,
    UNSUPPORTED;

    private static final Map<DocumentStatus, Set<DocumentStatus>> ALLOWED = buildAllowed();

    private static Map<DocumentStatus, Set<DocumentStatus>> buildAllowed() {
        Map<DocumentStatus, Set<DocumentStatus>> allowed = new EnumMap<>(DocumentStatus.class);

        allowed.put(PENDING, EnumSet.of(UPLOADING, UNSUPPORTED));
        allowed.put(UPLOADING, EnumSet.of(PROCESSING, FAILED, CLEANUP_FAILED));
        allowed.put(PROCESSING, EnumSet.of(SUCCESS, FAILED, CLEANUP_FAILED));
        allowed.put(SUCCESS, EnumSet.of(DELETING));
        allowed.put(DELETING, EnumSet.of(DELETED, DELETE_FAILED));
        allowed.put(CLEANUP_FAILED, EnumSet.of(DELETING));
        allowed.put(DELETE_FAILED, EnumSet.of(DELETING));
        allowed.put(FAILED, EnumSet.of(UPLOADING));
        allowed.put(DELETED, EnumSet.noneOf(DocumentStatus.class));
        allowed.put(UNSUPPORTED, EnumSet.noneOf(DocumentStatus.class));

        return Map.copyOf(allowed);
    }

    /** 当前状态是否允许迁到 {@code target}。 */
    public boolean canTransitionTo(DocumentStatus target) {
        return target != null && ALLOWED.getOrDefault(this, Set.of()).contains(target);
    }

    /**
     * 断言迁移合法并返回目标状态。
     *
     * @throws IllegalStateException 迁移不在白名单内
     */
    public DocumentStatus transitionTo(DocumentStatus target) {
        if (!canTransitionTo(target)) {
            throw new IllegalStateException("非法的文档状态迁移：" + this + " → " + target);
        }
        return target;
    }

    /** 解析数据库里的字符串状态；空值或未知值直接失败，避免脏数据被静默接受。 */
    public static DocumentStatus parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("文档状态为空");
        }
        try {
            return DocumentStatus.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException exc) {
            throw new IllegalArgumentException("未知的文档状态：" + raw, exc);
        }
    }

    /** 断言从 {@code from} 到 {@code to} 的迁移合法，供服务层以字符串状态调用。 */
    public static void assertTransition(String from, String to) {
        parse(from).transitionTo(parse(to));
    }
}
