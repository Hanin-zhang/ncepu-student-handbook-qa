package com.ncepu.rag.common;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;

/**
 * 业务错误码（03 §8.1 / §8.2）。
 *
 * <p>错误码分段：1xxx 业务校验、2xxx 文档、3xxx RAG 服务、4xxx 输入、5xxx 系统。
 * 新增码必须先在 03 §8.1 登记，否则前端拿不到对应的提示文案。
 *
 * <p>P05 补入文档段 2001/2002 与参数段 1001/1004/1006——上传链路的
 * 「格式不支持 / 入库失败 / 状态冲突」以前只存在于设计文档，代码里没有落点。
 */
public final class ErrorCodes {

    /** 参数错误（请求体校验失败、缺字段、格式错）。HTTP 400。 */
    public static final int PARAM_INVALID = 1001;

    /** 未认证。HTTP 401（P08 启用）。 */
    public static final int UNAUTHORIZED = 1002;

    /** 越权。HTTP 403（P08 启用）。 */
    public static final int FORBIDDEN = 1003;

    /** 资源不存在。HTTP 404。 */
    public static final int NOT_FOUND = 1004;

    /** 触发限流。HTTP 429（P14 启用）。 */
    public static final int RATE_LIMITED = 1005;

    /** 状态冲突：文档状态不允许该操作。HTTP 409。 */
    public static final int STATE_CONFLICT = 1006;

    /**
     * 唯一键冲突（如违禁词 {@code (word, scope)} 重复）。HTTP 409。
     *
     * <p>P07 新增。不能复用 1006：1006 已被文档状态机占用，混用会让前端
     * 无法区分「文档状态冲突」与「词条重复」。
     */
    public static final int DUPLICATE_RESOURCE = 1007;

    /** 文档格式不支持（.pdf/.docx）。HTTP 400。 */
    public static final int DOC_UNSUPPORTED = 2001;

    /** 文档入库失败（摘要不符、解析失败、向量化失败）。HTTP 500。 */
    public static final int DOC_INGEST_FAILED = 2002;

    /** 文档删除失败。HTTP 500（P10）。 */
    public static final int DOC_DELETE_FAILED = 2003;

    /** RAG 服务不可用（连不上 / Python 没起来）。HTTP 503。 */
    public static final int RAG_UNAVAILABLE = 3001;

    /** RAG 调用超时（DEADLINE_EXCEEDED）。HTTP 504。 */
    public static final int RAG_TIMEOUT = 3002;

    /** 上游模型不可用（LLM 429 / Embedding 不可用）。HTTP 502。 */
    public static final int UPSTREAM_MODEL_UNAVAILABLE = 3003;

    /** 内部服务认证失败（HMAC 验签未通过）。HTTP 500，P16 启用。 */
    public static final int RAG_AUTH_FAILED = 3004;

    /** 问题过长。HTTP 400（P09 启用）。 */
    public static final int QUESTION_TOO_LONG = 4001;

    /** 每日提问次数耗尽（P17）。 */
    public static final int DAILY_QUOTA_EXHAUSTED = 4002;

    /** 未分类的内部错误。HTTP 500。 */
    public static final int INTERNAL_ERROR = 5001;

    private ErrorCodes() {
    }

    /** 错误码 → HTTP 状态码（03 §8.1）。未登记的码一律按 500 处理。 */
    public static int httpStatus(int code) {
        return switch (code) {
            case 0 -> 200;
            case PARAM_INVALID, DOC_UNSUPPORTED, QUESTION_TOO_LONG -> 400;
            case UNAUTHORIZED -> 401;
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
            case STATE_CONFLICT, DUPLICATE_RESOURCE -> 409;
            case RATE_LIMITED, DAILY_QUOTA_EXHAUSTED -> 429;
            case RAG_UNAVAILABLE -> 503;
            case RAG_TIMEOUT -> 504;
            case UPSTREAM_MODEL_UNAVAILABLE -> 502;
            default -> 500;
        };
    }

    /**
     * gRPC 状态 → 业务错误码。
     *
     * <p><b>3001 与 3004 不能混用</b>：3001 是「连不上」（网络/进程级，重试通常有效），
     * 3004 是「连上了但认证没过」（配置/时钟问题，盲目重试无效）。两者运维动作完全不同，
     * 合并成一个码会让排障方向直接跑偏。
     *
     * <p>P05 补入 {@code FAILED_PRECONDITION → 2002}（摘要/大小不符）与
     * {@code INVALID_ARGUMENT → 1001}（seq 断档等协议错误），这是 03 §8.2 的既定口径。
     */
    public static int fromGrpcStatus(Status status) {
        if (status == null) {
            return INTERNAL_ERROR;
        }
        return switch (status.getCode()) {
            case UNAVAILABLE -> RAG_UNAVAILABLE;
            case DEADLINE_EXCEEDED -> RAG_TIMEOUT;
            case UNAUTHENTICATED, PERMISSION_DENIED -> RAG_AUTH_FAILED;
            case FAILED_PRECONDITION -> DOC_INGEST_FAILED;
            case INVALID_ARGUMENT -> PARAM_INVALID;
            case NOT_FOUND -> NOT_FOUND;
            case RESOURCE_EXHAUSTED -> "nonce cache full".equals(status.getDescription())
                    ? RAG_UNAVAILABLE : UPSTREAM_MODEL_UNAVAILABLE;
            default -> INTERNAL_ERROR;
        };
    }

    /** 从异常提取 gRPC 状态；非 gRPC 异常返回 null。 */
    public static Status statusOf(Throwable throwable) {
        if (throwable instanceof StatusRuntimeException sre) {
            return sre.getStatus();
        }
        return Status.fromThrowable(throwable);
    }

    /** 异常 → 业务错误码（P02 验收判据③要求 UNAVAILABLE 映射到 3001）。 */
    public static int fromThrowable(Throwable throwable) {
        return fromGrpcStatus(statusOf(throwable));
    }
}
