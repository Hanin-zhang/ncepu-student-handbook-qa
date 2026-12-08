package com.ncepu.rag.service;

import com.ncepu.rag.dto.ChatCitationView;
import com.ncepu.rag.entity.ChatMessageStatus;

import java.util.List;

/**
 * 幂等回放数据：同一条 trace 已是终态时，不调 LLM，直接把库里的结果翻译成 SSE。
 *
 * <p>只回放 {@code OK} 与 {@code REFUSED}；{@code PENDING}（处理中）与 {@code ERROR}
 * 由 {@link ChatService} 直接转成 409/1006，避免编造库里没存的错误码。
 */
public record ReplayData(
        ChatMessageStatus status,
        String content,
        String refusalReason,
        List<ChatCitationView> citations) {
}
