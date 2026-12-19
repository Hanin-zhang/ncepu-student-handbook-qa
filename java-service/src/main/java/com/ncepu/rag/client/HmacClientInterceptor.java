package com.ncepu.rag.client;

import com.ncepu.rag.common.TraceId;
import com.ncepu.rag.config.AppProperties;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;

import java.time.Instant;
import java.util.UUID;

/** start 早于 sendMessage，调用方通过 CallOptions 提前提供本次请求的摘要。 */
final class HmacClientInterceptor implements ClientInterceptor {
    static final CallOptions.Key<String> DIGEST = CallOptions.Key.create("rag.payload-digest");
    private final String keyId;
    private final HmacSigner signer;

    HmacClientInterceptor(AppProperties.Hmac config) {
        keyId = config.keyId();
        signer = new HmacSigner(config.secret());
    }

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(
            MethodDescriptor<ReqT, RespT> method, CallOptions options, Channel next) {
        String digest = options.getOption(DIGEST);
        if (digest == null) {
            throw new IllegalStateException("缺少 RPC 签名摘要");
        }
        return new ForwardingClientCall.SimpleForwardingClientCall<>(next.newCall(method, options)) {
            @Override
            public void start(Listener<RespT> listener, Metadata headers) {
                String trace = headers.get(RagServiceClient.TRACE_HEADER);
                if (!TraceId.isValid(trace)) {
                    throw new IllegalStateException("缺少有效的 RPC trace");
                }
                String timestamp = Long.toString(Instant.now().getEpochSecond());
                String nonce = UUID.randomUUID().toString().replace("-", "");
                String canonical = HmacSigner.canonical(method.getFullMethodName(), timestamp, nonce, trace, digest);
                put(headers, "x-key-id", keyId);
                put(headers, "x-timestamp", timestamp);
                put(headers, "x-nonce", nonce);
                put(headers, "x-signature", signer.sign(canonical));
                super.start(listener, headers);
            }
        };
    }

    private static void put(Metadata headers, String name, String value) {
        headers.put(Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER), value);
    }
}
