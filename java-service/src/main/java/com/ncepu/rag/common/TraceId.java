package com.ncepu.rag.common;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 追踪号校验与归一化（P05 收尾）。
 *
 * <p><b>为什么必须收敛字符集</b>：gRPC metadata 只接受 ASCII，而
 * {@link io.grpc.Metadata#ASCII_STRING_MARSHALLER} 遇到非 ASCII **不报错**，
 * 会静默把字符替换成 {@code ?}（实测 {@code 中文 → ??}、{@code café → caf?}）。
 * 结果就是 Java 日志里还是原值、Python 收到的却是另一个号——正好复现
 * 「一次请求两个 trace」。所以在进入链路之前就把非法值换掉，而不是等到 marshaller。
 *
 * <p>字符集与 Python 的 {@code doc_id} 白名单保持一致：字母数字 + {@code . _ -}，
 * 长度 1~64。UUID 去横线后的 32 位十六进制天然合法。
 */
public final class TraceId {

    /** 合法字符集与长度，错误提示里直接引用，避免两处写漂移。 */
    public static final String PATTERN = "[A-Za-z0-9._-]{1,64}";

    private static final Pattern VALID = Pattern.compile(PATTERN);

    private TraceId() {
    }

    /** 非空且完全匹配白名单。 */
    public static boolean isValid(String value) {
        return value != null && VALID.matcher(value).matches();
    }

    /** 合法则原样返回；空或非法则生成新号，保证全链路 trace 永不为空。 */
    public static String normalizeOrNew(String value) {
        return isValid(value) ? value : newId();
    }

    /**
     * HTTP 侧统一读法：优先 {@code X-Trace-Id}（P05 起的对外契约），兼容旧客户端
     * 使用的 {@code X-Request-Id}；两者都缺失或非法则生成新号。
     */
    public static String fromRequest(jakarta.servlet.http.HttpServletRequest request) {
        if (request == null) {
            return newId();
        }
        String trace = request.getHeader("X-Trace-Id");
        if (isValid(trace)) {
            return trace;
        }
        return normalizeOrNew(request.getHeader("X-Request-Id"));
    }

    /** 与 P02/P05 既有的生成口径一致：UUID 去横线。 */
    public static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
