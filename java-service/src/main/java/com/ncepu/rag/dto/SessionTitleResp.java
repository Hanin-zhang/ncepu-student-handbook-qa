package com.ncepu.rag.dto;

/** R-26 响应：改后的标题与来源（USER 表示此后不再自动覆盖）。 */
public record SessionTitleResp(String sessionId, String title, String titleSource) {
}
