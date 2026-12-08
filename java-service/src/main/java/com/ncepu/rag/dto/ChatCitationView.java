package com.ncepu.rag.dto;

/**
 * 引用来源（SSE {@code citation} 帧与 P10 消息回显共用）。
 *
 * <p>字段名与 02 §7.1 / P11 §6.4 的驼峰契约一致；{@code rank} 从 1 开始。
 * {@code score} 一期只记录，不参与排序。
 */
public record ChatCitationView(
        String docId,
        String title,
        String sectionPath,
        String clause,
        String source,
        String version,
        Integer chunkIndex,
        Float score,
        String snippet,
        Integer rank) {
}
