package com.ncepu.rag.service;

import java.util.List;

/**
 * 违禁词快照：随 {@code ChatRequest} 下发给 Python（P09 消费）。
 *
 * <p>{@code version} 是启用词条内容的哈希，不是缓存键——Python 每次都用
 * 完整词表，version 只用于日志与 HMAC digest。管理端写入后由服务主动失效快照。
 *
 * @param words   启用中的词条（只含 CONTAINS）
 * @param version 内容哈希；空词表为 0
 */
public record BannedWordSnapshot(
        List<com.ncepu.rag.grpc.BannedWord> words,
        long version) {
}
