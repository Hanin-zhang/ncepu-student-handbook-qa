package com.ncepu.rag.dto;

/**
 * 违禁词新增/修改请求（R-16 / R-17）。
 *
 * <p>{@code matchType} 一期只接受 {@code CONTAINS}；保留字段是为了让
 * “非法 match_type → 1001” 这条验收可以从 API 触发。传空时按 CONTAINS 处理。
 *
 * @param word      词条，1~128 字符（服务层 trim 后校验）
 * @param scope     QUESTION / ANSWER / BOTH
 * @param enabled   是否启用；新增时为空默认 true，修改时为空保留原值
 * @param matchType 一期只支持 CONTAINS
 */
public record BannedWordRequest(
        String word,
        String scope,
        Boolean enabled,
        String matchType) {
}
