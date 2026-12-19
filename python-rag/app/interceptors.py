"""gRPC 服务端拦截器：trace 透传、结构化日志和 P16 强制认证。

设计取舍：

* **追踪日志**：从 metadata 取 ``x-request-id``（仅日志兼容 ``x-trace-id``）、
  记录一次调用的方法名/耗时/状态。HmacInterceptor 单独处理认证。
* **不改请求/响应内容**：拦截器只观察，不篡改，避免给后续阶段埋雷。
* **trace_id 用 contextvar 传递**：不通过函数参数层层透传，业务代码用
  :func:`current_trace_id` 随取随用。
* **不打印 Secret**：日志只出方法名、状态码、耗时、trace_id。
"""

from __future__ import annotations

import asyncio
import contextvars
import hmac
import logging
import re
import time
import uuid
from typing import Any

import grpc

from app.common.hmac_auth import canonical, payload_digest, sign
from app.common.nonce_cache import NonceCache

logger = logging.getLogger("rag_service.grpc")

# 契约名是 ``x-request-id``（03 §5.1 / T-22，P13 的 HMAC 签名也用它）；
# 旧 trace 名只用于记录日志，不能替代签名所需的 x-request-id。
TRACE_ID_KEY = "x-request-id"
LEGACY_TRACE_ID_KEY = "x-trace-id"

_current_trace_id: contextvars.ContextVar[str] = contextvars.ContextVar(
    "current_trace_id", default=""
)


def current_trace_id() -> str:
    """当前调用链的 trace_id（拦截器未生效时返回空串）。"""
    return _current_trace_id.get()


def _metadata_to_dict(metadata: Any) -> dict[str, str]:
    """metadata 是 (key, value) 二元组序列，且 key 为小写。"""
    result: dict[str, str] = {}
    for item in metadata or ():
        try:
            key, value = item
        except (TypeError, ValueError):
            continue
        result[str(key).lower()] = str(value)
    return result


class HmacInterceptor(grpc.aio.ServerInterceptor):
    """在进入业务 handler 前验签。客户端流只预读首帧，后续仍按需消费。"""

    def __init__(self, settings):
        self._key_id = settings.hmac_key_id
        self._secret = settings.hmac_secret
        self._skew = settings.hmac_clock_skew_seconds
        # 秒级时间戳两端都包含边界，额外保留一秒。
        self._nonces = NonceCache(2 * self._skew + 1, settings.nonce_cache_max)

    async def _headers(self, context, upload=False):
        names = {"x-key-id", "x-request-id", "x-nonce", "x-timestamp", "x-signature"}
        if upload:
            names.add("x-file-sha256")
        headers = {}
        for key, value in context.invocation_metadata():
            if key in names:
                if key in headers:
                    await context.abort(grpc.StatusCode.UNAUTHENTICATED, "duplicate auth header")
                headers[key] = value
        if headers.keys() != names:
            await context.abort(grpc.StatusCode.UNAUTHENTICATED, "missing auth header")
        if (headers["x-key-id"] != self._key_id
                or not re.fullmatch(r"[A-Za-z0-9._-]{1,64}", headers["x-request-id"])
                or not re.fullmatch(r"[0-9a-f]{32}", headers["x-nonce"])
                or not re.fullmatch(r"[1-9][0-9]{0,11}", headers["x-timestamp"])
                or not re.fullmatch(r"[0-9a-f]{64}", headers["x-signature"])
                or (upload and not re.fullmatch(r"[0-9a-f]{64}", headers["x-file-sha256"]))):
            await context.abort(grpc.StatusCode.UNAUTHENTICATED, "invalid auth header")
        return headers

    async def _verify(self, method, request, headers, context):
        timestamp, nonce = headers["x-timestamp"], headers["x-nonce"]
        if abs(int(time.time()) - int(timestamp)) > self._skew:
            await context.abort(grpc.StatusCode.UNAUTHENTICATED, "clock skew")
        if request.trace_id != headers["x-request-id"]:
            await context.abort(grpc.StatusCode.UNAUTHENTICATED, "trace mismatch")
        digest = payload_digest(method, request, headers.get("x-file-sha256", ""))
        expected = sign(self._secret, canonical(method, timestamp, nonce, request.trace_id, digest))
        if not hmac.compare_digest(expected, headers["x-signature"]):
            await context.abort(grpc.StatusCode.UNAUTHENTICATED, "invalid signature")
        try:
            fresh = await self._nonces.consume(nonce)
        except OverflowError:
            logger.error("nonce cache full")
            await context.abort(grpc.StatusCode.RESOURCE_EXHAUSTED, "nonce cache full")
            return
        if not fresh:
            await context.abort(grpc.StatusCode.UNAUTHENTICATED, "replay")

    async def intercept_service(self, continuation, handler_call_details):
        handler = await continuation(handler_call_details)
        if handler is None:
            return None
        method = handler_call_details.method.removeprefix("/")
        codecs = dict(request_deserializer=handler.request_deserializer,
                      response_serializer=handler.response_serializer)

        async def unary(request, context):
            await self._verify(method, request, await self._headers(context), context)
            return await handler.unary_unary(request, context)

        async def chat(request, context):
            await self._verify(method, request, await self._headers(context), context)
            async for frame in handler.unary_stream(request, context):
                yield frame

        async def upload(request_iterator, context):
            headers = await self._headers(context, upload=True)
            stream = aiter(request_iterator)
            first = await anext(stream, None)
            if first is None or not first.HasField("meta") or first.meta.size_bytes <= 0:
                await context.abort(grpc.StatusCode.INVALID_ARGUMENT, "invalid upload declaration")
            await self._verify(method, first, headers, context)

            async def checked():
                frame = first
                while frame is not None:
                    if (frame.trace_id != first.trace_id or frame.document_id != first.document_id
                            or (frame.file_name and frame.file_name != first.file_name)
                            or (frame is not first and frame.HasField("meta"))):
                        await context.abort(grpc.StatusCode.INVALID_ARGUMENT, "inconsistent upload frame")
                    if frame.is_last and frame.sha256 != headers["x-file-sha256"]:
                        await context.abort(grpc.StatusCode.FAILED_PRECONDITION, "upload digest mismatch")
                    yield frame
                    frame = await anext(stream, None)

            return await handler.stream_unary(checked(), context)

        if handler.unary_unary:
            return grpc.unary_unary_rpc_method_handler(unary, **codecs)
        if handler.unary_stream:
            return grpc.unary_stream_rpc_method_handler(chat, **codecs)
        if handler.stream_unary:
            return grpc.stream_unary_rpc_method_handler(upload, **codecs)
        raise RuntimeError("unsupported RPC streaming mode")


class TraceLogInterceptor(grpc.aio.ServerInterceptor):
    """入口拦截器：注入 trace_id，并记录每次调用的耗时与终态。"""

    async def intercept_service(self, continuation, handler_call_details):
        metadata = _metadata_to_dict(handler_call_details.invocation_metadata)
        trace_id = (
            metadata.get(TRACE_ID_KEY)
            or metadata.get(LEGACY_TRACE_ID_KEY)
            or uuid.uuid4().hex
        )
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,64}", trace_id):
            trace_id = uuid.uuid4().hex
        method = handler_call_details.method or "<unknown>"

        token = _current_trace_id.set(trace_id)
        started = time.perf_counter()

        handler = await continuation(handler_call_details)
        if handler is None:  # 方法不存在，交给 gRPC 自己返回 UNIMPLEMENTED
            _current_trace_id.reset(token)
            return None

        # 本服务只有这三类方法；其余类型原样放行，但 token 必须收回，
        # 不能依赖「每条 RPC 有独立 context」这种运行时细节兜底。
        if handler.unary_unary is not None:
            return self._wrap_unary_unary(handler, method, trace_id, token, started)
        if handler.unary_stream is not None:
            return self._wrap_unary_stream(handler, method, trace_id, token, started)
        if handler.stream_unary is not None:
            return self._wrap_stream_unary(handler, method, trace_id, token, started)
        _current_trace_id.reset(token)
        return handler

    def _wrap_unary_unary(self, handler, method, trace_id, token, started):
        async def behavior(request, context):
            try:
                response = await handler.unary_unary(request, context)
                self._log_ok(method, trace_id, started)
                return response
            except asyncio.CancelledError as exc:
                self._log_error(method, trace_id, started, exc, context=context)
                raise
            except Exception as exc:  # noqa: BLE001 - 记录后原样抛出
                self._log_error(method, trace_id, started, exc, context=context)
                raise
            finally:
                _current_trace_id.reset(token)

        return grpc.unary_unary_rpc_method_handler(
            behavior,
            request_deserializer=handler.request_deserializer,
            response_serializer=handler.response_serializer,
        )

    def _wrap_unary_stream(self, handler, method, trace_id, token, started):
        async def behavior(request, context):
            frames = 0
            try:
                async for item in handler.unary_stream(request, context):
                    frames += 1
                    yield item
                self._log_ok(method, trace_id, started, frames=frames)
            except asyncio.CancelledError as exc:
                self._log_error(method, trace_id, started, exc, frames=frames, context=context)
                raise
            except Exception as exc:  # noqa: BLE001
                self._log_error(method, trace_id, started, exc, frames=frames, context=context)
                raise
            finally:
                _current_trace_id.reset(token)

        return grpc.unary_stream_rpc_method_handler(
            behavior,
            request_deserializer=handler.request_deserializer,
            response_serializer=handler.response_serializer,
        )

    def _wrap_stream_unary(self, handler, method, trace_id, token, started):
        """Client Streaming（IngestDocument）：收完客户端全部帧后才返回。

        包装 request_iterator 是为了在日志里记下「到底收了多少帧」——客户端传到一半
        断连时，这是唯一能区分「一帧没到」和「传了 90% 才断」的信息。
        """

        async def behavior(request_iterator, context):
            frames = 0

            async def counted():
                nonlocal frames
                async for item in request_iterator:
                    frames += 1
                    yield item

            try:
                response = await handler.stream_unary(counted(), context)
                self._log_ok(method, trace_id, started, frames=frames)
                return response
            except asyncio.CancelledError as exc:
                # 客户端取消/超时会走这里：业务侧同样捕获后静默清理，不会打日志。
                # 没有这一行，入库链路断流在 Python 日志里是完全静默的。
                self._log_error(method, trace_id, started, exc, frames=frames, context=context)
                raise
            except Exception as exc:  # noqa: BLE001
                self._log_error(method, trace_id, started, exc, frames=frames, context=context)
                raise
            finally:
                _current_trace_id.reset(token)

        return grpc.stream_unary_rpc_method_handler(
            behavior,
            request_deserializer=handler.request_deserializer,
            response_serializer=handler.response_serializer,
        )

    @staticmethod
    def _log_ok(method: str, trace_id: str, started: float, frames: int | None = None) -> None:
        if frames is None:
            logger.info(
                "grpc_call method=%s trace_id=%s status=OK elapsed_ms=%.1f",
                method, trace_id, (time.perf_counter() - started) * 1000,
            )
            return
        logger.info(
            "grpc_call method=%s trace_id=%s status=OK frames=%d elapsed_ms=%.1f",
            method, trace_id, frames, (time.perf_counter() - started) * 1000,
        )

    @staticmethod
    def _log_error(method: str, trace_id: str, started: float, exc: BaseException,
                   frames: int = 0, context: Any = None) -> None:
        logger.warning(
            "grpc_call method=%s trace_id=%s status=%s frames=%d elapsed_ms=%.1f error=%s",
            method, trace_id, _status_name(exc, context), frames,
            (time.perf_counter() - started) * 1000, type(exc).__name__,
        )


def _status_name(exc: BaseException, context: Any) -> str:
    """异常 → 日志里的状态名。

    优先读 ``context.code()``：``context.abort(FAILED_PRECONDITION, ...)`` 抛出的
    ``AbortError`` 本身没有 ``code()`` 方法（grpc 1.62 实测），但 ServicerContext
    在 abort 之后记着真实状态码。只写 ``ABORTED`` 会把「摘要不符」「seq 断档」这类
    关键区别抹平，排障时还得回业务日志里再找一遍。
    """
    if isinstance(exc, asyncio.CancelledError):
        return "CANCELLED"
    if context is not None:
        try:
            code = context.code()
        except Exception:  # noqa: BLE001 - 日志路径不能再抛异常
            code = None
        if code is not None:
            return code.name
    return type(exc).__name__
