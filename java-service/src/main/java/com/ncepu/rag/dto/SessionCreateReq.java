package com.ncepu.rag.dto;

/**
 * R-05 新建会话请求体（整体可空）。
 *
 * @param title   会话标题，可空；空时默认「新会话」，提问后若仍为空则取首问截断
 * @param modelId 会话级模型（内部 id），可空；P09 只校验长度，不做白名单
 */
public record SessionCreateReq(String title, String modelId) {
}
