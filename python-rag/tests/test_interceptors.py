"""P05 链路治理：拦截器的 trace 透传与 ``stream_unary`` 日志。

为什么起 in-process aio server 而不是直接调 ``_wrap_*``：
trace 能不能进到 handler 里，取决于 gRPC 运行时如何把 contextvar 传给 handler，
这是实现细节，只能实测；直接调包装函数证明不了这一点。
"""

from __future__ import annotations

import asyncio
import logging
from contextlib import asynccontextmanager

import grpc
import pytest

from app.interceptors import TraceLogInterceptor, current_trace_id

SERVICE = "test.Probe"
LOGGER_NAME = "rag_service.grpc"


@asynccontextmanager
async def _server(handlers):
    server = grpc.aio.server(interceptors=[TraceLogInterceptor()])
    server.add_generic_rpc_handlers(
        (grpc.method_handlers_generic_handler(SERVICE, handlers),)
    )
    port = server.add_insecure_port("127.0.0.1:0")
    await server.start()
    channel = grpc.aio.insecure_channel(f"127.0.0.1:{port}")
    try:
        yield channel
    finally:
        await channel.close()
        await server.stop(None)


def _lines(caplog) -> list[str]:
    return [r.getMessage() for r in caplog.records if r.name == LOGGER_NAME]


def test_unary_reads_trace_from_metadata_and_logs_same_id(caplog):
    seen: dict[str, str] = {}

    async def handler(request, context):
        seen["trace"] = current_trace_id()
        return b"ok"

    async def run():
        async with _server({"Unary": grpc.unary_unary_rpc_method_handler(handler)}) as ch:
            return await ch.unary_unary(f"/{SERVICE}/Unary")(
                b"", metadata=(("x-request-id", "trace-A"),)
            )

    with caplog.at_level(logging.INFO, logger=LOGGER_NAME):
        assert asyncio.run(run()) == b"ok"

    assert seen["trace"] == "trace-A"
    lines = _lines(caplog)
    assert any("status=OK" in line and "trace_id=trace-A" in line for line in lines)


def test_stream_unary_is_wrapped_and_counts_frames(caplog):
    """缺陷 B 的回归：IngestDocument 这类 stream_unary 必须有 RPC 级日志。"""
    seen: dict[str, object] = {}

    async def handler(request_iterator, context):
        seen["trace"] = current_trace_id()
        frames = 0
        async for _ in request_iterator:
            frames += 1
        seen["frames"] = frames
        return b"done"

    async def run():
        async def gen():
            yield b"a"
            yield b"b"
            yield b"c"

        async with _server({"Stream": grpc.stream_unary_rpc_method_handler(handler)}) as ch:
            return await ch.stream_unary(f"/{SERVICE}/Stream")(
                gen(), metadata=(("x-request-id", "trace-S"),)
            )

    with caplog.at_level(logging.INFO, logger=LOGGER_NAME):
        assert asyncio.run(run()) == b"done"

    assert seen == {"trace": "trace-S", "frames": 3}
    lines = _lines(caplog)
    assert any(
        "status=OK" in line and "trace_id=trace-S" in line and "frames=3" in line
        for line in lines
    )


def test_stream_unary_abort_logs_real_status(caplog):
    """AbortError 没有 code()；状态名必须从 context.code() 取，不能一律 ABORTED。"""

    async def handler(request_iterator, context):
        async for _ in request_iterator:
            break
        await context.abort(grpc.StatusCode.FAILED_PRECONDITION, "sha mismatch")

    async def run():
        async def gen():
            yield b"x"

        async with _server({"Bad": grpc.stream_unary_rpc_method_handler(handler)}) as ch:
            try:
                await ch.stream_unary(f"/{SERVICE}/Bad")(
                    gen(), metadata=(("x-request-id", "trace-E"),)
                )
            except grpc.aio.AioRpcError as exc:
                assert exc.code() == grpc.StatusCode.FAILED_PRECONDITION

    with caplog.at_level(logging.INFO, logger=LOGGER_NAME):
        asyncio.run(run())

    lines = _lines(caplog)
    assert any(
        "status=FAILED_PRECONDITION" in line and "trace_id=trace-E" in line
        for line in lines
    )
    assert not any("status=ABORTED" in line for line in lines)


def test_legacy_x_trace_id_still_works(caplog):
    seen: dict[str, str] = {}

    async def handler(request, context):
        seen["trace"] = current_trace_id()
        return b"ok"

    async def run():
        async with _server({"Unary": grpc.unary_unary_rpc_method_handler(handler)}) as ch:
            return await ch.unary_unary(f"/{SERVICE}/Unary")(
                b"", metadata=(("x-trace-id", "legacy-B"),)
            )

    with caplog.at_level(logging.INFO, logger=LOGGER_NAME):
        asyncio.run(run())

    assert seen["trace"] == "legacy-B"
    assert any("trace_id=legacy-B" in line for line in _lines(caplog))


def test_no_metadata_generates_one_id_used_by_handler_and_log(caplog):
    """没有调用方 trace 时，拦截器生成的号必须和 handler 看到的是同一个。"""

    async def handler(request, context):
        return current_trace_id().encode()

    async def run():
        async with _server({"Unary": grpc.unary_unary_rpc_method_handler(handler)}) as ch:
            return await ch.unary_unary(f"/{SERVICE}/Unary")(b"")

    with caplog.at_level(logging.INFO, logger=LOGGER_NAME):
        trace = asyncio.run(run()).decode()

    assert trace, "拦截器必须兜底生成 trace_id"
    assert any(f"trace_id={trace}" in line and "status=OK" in line for line in _lines(caplog))


def test_stream_unary_cancelled_is_logged(caplog):
    """客户端断连时业务侧是静默的，拦截器这一行是唯一证据。"""

    async def run():
        started = asyncio.Event()

        async def handler(request_iterator, context):
            async for _ in request_iterator:
                started.set()
                await asyncio.sleep(30)  # 等客户端取消
            return b"never"

        async def gen():
            yield b"x"

        async with _server({"Cancel": grpc.stream_unary_rpc_method_handler(handler)}) as ch:
            call = ch.stream_unary(f"/{SERVICE}/Cancel")(
                gen(), metadata=(("x-request-id", "trace-C"),)
            )

            async def invoke():
                return await call

            task = asyncio.create_task(invoke())
            await asyncio.wait_for(started.wait(), timeout=5)
            task.cancel()
            with pytest.raises(asyncio.CancelledError):
                await task
        # 退出 async with：channel.close() + server.stop(None) 会等 handler 收尾，
        # 保证拦截器的 CANCELLED 日志已经落地再断言。

    with caplog.at_level(logging.INFO, logger=LOGGER_NAME):
        asyncio.run(run())

    lines = _lines(caplog)
    assert any(
        "status=CANCELLED" in line and "trace_id=trace-C" in line for line in lines
    )


if __name__ == "__main__":  # pragma: no cover
    raise SystemExit(pytest.main([__file__, "-v"]))
