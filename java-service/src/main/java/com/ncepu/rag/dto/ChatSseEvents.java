package com.ncepu.rag.dto;

import java.util.List;

/**
 * SSE 帧载荷（P09 契约，与 docs/api/chat-sse.md 逐字段一致）。
 *
 * <p>8 个帧名：{@code started/content/citation/refusal/error/review_pending/done} 七类业务事件
 * + {@code ping} 心跳。{@code started} 必为首帧、{@code done} 必为末帧，
 * 包括拒答与错误路径。
 */
public final class ChatSseEvents {

    /** 首帧：让浏览器在第一帧就拿到 messageId，用于流结束后对账。 */
    public record Started(String messageId, String traceId, String sessionId, DailyQuotaView quota) {
    }

    /** 正文增量。{@code seq} 来自 Python 的 ChatChunk.seq，从 1 递增。 */
    public record Content(String delta, int seq) {
    }

    /** 引用列表；空数组合法（灰区：未找到直接依据）。 */
    public record Citation(List<ChatCitationView> citations) {
    }

    /**
     * 拒答。{@code reason} 是**去前缀**的值：
     * {@code OUT_OF_DOMAIN / QUESTION_BANNED / ANSWER_BANNED}。
     */
    public record Refusal(String reason, String message) {
    }

    /**
     * 真异常。{@code code} 是字符串码：
     * Python 侧 {@code LLM_UNAVAILABLE / LLM_INTERRUPTED}；
     * Java 侧传输映射 {@code RAG_UNAVAILABLE / RAG_TIMEOUT / RAG_AUTH_FAILED / RAG_ERROR}。
     */
    public record ErrorEvent(String code, String message) {
    }

    public record ReviewPending(String messageId) {}

    /** 末帧：无论正常、拒答还是错误都会发，前端据此结束 loading。 */
    public record Done(String messageId, int answerLen, int citationCount) {
    }

    /** 心跳：仅用于判活，不参与业务。 */
    public record Ping(long t) {
    }

    private ChatSseEvents() {
    }
}
