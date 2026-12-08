package com.ncepu.rag.client;

/**
 * 一次 Chat 流式调用的句柄（P09）。
 *
 * <p>存在的唯一理由：客户端断开时必须能取消 gRPC。没有它，SSE 断了以后
 * Python 会继续调 LLM 生成，既烧 token 也占资源（SSE-4）。
 *
 * <p>取消/关闭语义：
 * <ul>
 *   <li>{@link #cancel(String)}：立即取消 RPC，Python 侧收到取消，生成器退出；</li>
 *   <li>{@link #close()}：释放 gRPC 的 {@code CancellableContext}。<b>它本身带取消语义</b>，
 *       所以只能在流进入终态之后调用，不能提前 close。</li>
 * </ul>
 */
public interface RagChatCall extends AutoCloseable {

    void cancel(String reason);

    @Override
    void close();
}
