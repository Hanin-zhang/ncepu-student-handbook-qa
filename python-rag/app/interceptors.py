"""gRPC 服务端拦截器骨架（P02）：trace 透传 + 结构化日志。

设计取舍：

* **只做两件事**：从 metadata 取 ``x-request-id``（兼容 ``x-trace-id``，都没有就生成）、
  记录一次调用的方法名/耗时/状态。HMAC 校验是 P13 的事，这里**不**假装做了鉴权。
* **不改请求/响应内容**：拦截器只观察，不篡改，避免给后续阶段埋雷。
* **trace_id 用 contextvar 传递**：不通过函数参数层层透传，业务代码用
  :func:`current_trace_id` 随取随用。
* **不打印 Secret**：日志只出方法名、状态码、耗时、trace_id。
"""

from __future__ import annotations

import asyncio
import contextvars
import logging
import time
import uuid
from typing import Any

import grpc

logger = logging.getLogger("rag_service.grpc")

# 契约名是 ``x-request-id``（03 §5.1 / T-22，P13 的 HMAC 签名也用它）；
# ``x-trace-id`` 是 P02 的临时叫法，保留回落，避免旧脚本/直连调用失效。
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


class TraceLogInterceptor(grpc.aio.ServerInterceptor):
    """入口拦截器：注入 trace_id，并记录每次调用的耗时与终态。"""

    async def intercept_service(self, continuation, handler_call_details):
        metadata = _metadata_to_dict(handler_call_details.invocation_metadata)
        trace_id = (
            metadata.get(TRACE_ID_KEY)
            or metadata.get(LEGACY_TRACE_ID_KEY)
            or uuid.uuid4().hex
        )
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
