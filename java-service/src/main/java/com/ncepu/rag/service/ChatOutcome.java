package com.ncepu.rag.service;

import com.ncepu.rag.grpc.Citation;
import com.ncepu.rag.grpc.ErrorInfo;
import com.ncepu.rag.grpc.RefusalInfo;

import java.util.List;

/**
 * 流结束后的收尾结果。
 *
 * @param answer    已累计的正文（可能为空：灰区或拒答前只发了少量 token）
 * @param citations Python 下发的引用；拒答时通常为空
 * @param refusal   非空即 {@code REFUSED}
 * @param error     非空即 {@code ERROR}（优先级低于 refusal，两者不会同时出现）
 */
public record ChatOutcome(
        String answer,
        List<Citation> citations,
        RefusalInfo refusal,
        ErrorInfo error) {

    public ChatOutcome {
        citations = citations == null ? List.of() : List.copyOf(citations);
    }
}
