package com.ncepu.rag.client;

import com.ncepu.rag.grpc.ChatChunk;
import com.ncepu.rag.grpc.ChatRequest;
import io.grpc.stub.StreamObserver;

/**
 * Chat 流式调用的窄接口（P09）。
 *
 * <p>桥接层只依赖这一个方法，测试可以用 fake 实现，不必构造
 * {@code ManagedChannel} + TLS 证书；生产实现是 {@link RagServiceClient}。
 */
public interface ChatStreamer {

    RagChatCall stream(ChatRequest request, StreamObserver<ChatChunk> observer);
}
