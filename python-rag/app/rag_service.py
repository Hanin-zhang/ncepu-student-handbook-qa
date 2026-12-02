"""rag-service 的 RPC 实现（P05：加入 IngestDocument 上传闭环）。

当前进度：

* ``HealthCheck``：真实返回服务自身状态（依赖探测在 P06 起逐步加入）。
* ``Chat``：**骨架版**——返回固定文本 + ``FINISHED``，不接检索、不调 LLM。
* ``IngestDocument``：**P05 实现**——边收边写、``seq`` 断档检测、摘要/大小校验、
  解析分块、向量入库，并回传 ``IngestResult.chunks`` 供 Java 落 ``doc_chunk_meta``。
* ``DeleteDocument``：仍显式 ``UNIMPLEMENTED``（P10）。

IngestDocument 的错误分两类，不要混：

* **协议/完整性失败**（缺首帧 meta、``seq`` 断档、大小不符、SHA-256 不符、流被截断）
  → ``context.abort(Status)``。03 §8.2 把「摘要不匹配」明确映射为
  ``FAILED_PRECONDITION``，Java 侧据此落 2002。中止前一定清理半成品文件。
* **处理失败**（空文档、解析失败、Embedding/Qdrant 异常）
  → 返回 ``IngestResult(success=false, error=...)``，因为 gRPC 调用本身是成功的，
  Java 需要拿到 ``document_id`` 与错误码来落 ``FAILED`` 状态。
"""

from __future__ import annotations

import asyncio
import logging
import threading
import time
import uuid
from dataclasses import dataclass
from typing import TYPE_CHECKING, AsyncIterator

import grpc

from app.config import Settings
from app.grpc_gen_loader import pb2, pb2_grpc
from app.interceptors import current_trace_id
from app.rag.chunker import DocumentMeta, StructureAwareChunker
from app.rag.parser import (
    EmptyDocumentError,
    ParserRegistry,
    UnsupportedFormatError,
)
from app.rag.tokenizer import CharRatioCounter
from app.store.file_store import FileStore, FileStoreError, IncomingFile

if TYPE_CHECKING:  # pragma: no cover - 仅类型检查
    from app.store.qdrant_store import QdrantStore

SERVICE_NAME = "rag-service"
# 版本号用于 HealthResponse.version，便于联调时确认对端跑的是哪一版。
SERVICE_VERSION = "0.5.0-p05"

logger = logging.getLogger("rag_service.ingest")

# Chat 骨架返回的固定文本。分两段是为了满足「至少 2 个 CONTENT 帧」的验收判据，
# 同时让 Java 侧能验证 seq 的连续性（1, 2, 3=FINISHED）。
_SKELETON_TEXTS = (
    "【P02 骨架】尚未接入 RAG 检索与生成。",
    "已收到你的问题，通信链路正常。",
)


class _IngestAbort(Exception):
    """把「协议失败」从普通异常里区分出来，避免外层兜底把它吞成 success=false。"""

    def __init__(self, code: grpc.StatusCode, message: str) -> None:
        self.code = code
        self.message = message
        super().__init__(message)


@dataclass
class _ReceivedIngest:
    """收流结束后的全部上下文，供 finalize 与处理阶段使用。"""

    receiver: IncomingFile
    document_id: str
    file_name: str
    meta: pb2.DocumentMeta
    declared_sha256: str
    trace_id: str


def _now_ms() -> int:
    return int(time.time() * 1000)


def _resolve_trace_id(from_request: str) -> str:
    """trace_id 的取值优先级：请求显式带 > 拦截器注入的 metadata > 服务端生成。

    最后一层兜底不能省：全链路追踪要求 trace_id **永不为空**，
    否则日志里出现空 trace 时无法把一次调用串起来。
    """
    return from_request or current_trace_id() or uuid.uuid4().hex


class RagService(pb2_grpc.RagServiceServicer):
    """gRPC 服务实现。

    Embedding/Qdrant/文件存储依赖**延迟构造**：P02 的连通性用例与 ``--check-config``
    都不需要这些外部服务，启动阶段不该因为 Qdrant 没起而失败。测试可以直接注入
    fake 实现（``embedder`` / ``store`` / ``file_store``），不必连真服务。
    """

    def __init__(
        self,
        settings: Settings,
        *,
        embedder=None,
        store: QdrantStore | None = None,
        file_store: FileStore | None = None,
        parser_registry: ParserRegistry | None = None,
    ) -> None:
        self._settings = settings
        self._started_ms = _now_ms()

        self._embedder = embedder
        self._store = store
        self._file_store = file_store or FileStore(settings.doc_storage_dir)
        self._parser_registry = parser_registry or ParserRegistry()
        self._deps_lock = threading.Lock()

    # ---------------------------------------------------------------- Health
    async def HealthCheck(self, request, context) -> pb2.HealthResponse:
        trace_id = _resolve_trace_id(request.trace_id)
        # P05 仍不探 Qdrant：P02 的验收集在 Qdrant 未启动时也要求 healthy=true，
        # 这里贸然加依赖探测会造成 P02 回归。分层探活在 P06 接检索时一起补。
        return pb2.HealthResponse(
            healthy=True,
            service=SERVICE_NAME,
            version=SERVICE_VERSION,
            dependencies=[],
            trace_id=trace_id,
            timestamp_ms=_now_ms(),
        )

    # ------------------------------------------------------------------ Chat
    async def Chat(self, request, context) -> AsyncIterator[pb2.ChatChunk]:
        trace_id = _resolve_trace_id(request.trace_id)
        seq = 1

        for text in _SKELETON_TEXTS:
            yield pb2.ChatChunk(
                content=text,
                event_type=pb2.CHAT_EVENT_CONTENT,
                trace_id=trace_id,
                seq=seq,
                emitted_at_ms=_now_ms(),
            )
            seq += 1

        # 末帧：finished=True 且 event_type=FINISHED。两者都要设——
        # 只设一个的话，Java 侧按 event_type 分发、按 finished 判断结束，会有一边判断不到。
        yield pb2.ChatChunk(
            finished=True,
            event_type=pb2.CHAT_EVENT_FINISHED,
            trace_id=trace_id,
            seq=seq,
            emitted_at_ms=_now_ms(),
        )

    # -------------------------------------------------------- IngestDocument
    async def IngestDocument(self, request_iterator, context) -> pb2.IngestResult:
        started = time.monotonic()
        trace_id = _resolve_trace_id("")
        state: _ReceivedIngest | None = None

        try:
            try:
                # 1) 收流：只做写入与协议校验，不碰解析/向量化（避免拖住网络接收）。
                state = await self._receive_stream(request_iterator)
                trace_id = state.trace_id

                # 2) 收尾：fsync → 按落盘文件重算 SHA-256 → 落为正式文件。
                #    摘要/大小不符是**协议级**失败，必须走 abort(FAILED_PRECONDITION)：
                #    03 §8.2 把「文件摘要不匹配」固定映射为 2002，Java 靠 gRPC status
                #    而不是 IngestResult.error 来判断这一类错误。
                try:
                    stored = await asyncio.to_thread(
                        state.receiver.finalize,
                        expected_sha256=state.declared_sha256,
                        expected_size=state.meta.size_bytes or None,
                    )
                except FileStoreError as exc:
                    raise _IngestAbort(
                        grpc.StatusCode.FAILED_PRECONDITION, str(exc)
                    ) from exc

                # 3) 解析/分块/向量入库。全是同步阻塞代码，必须挪出事件循环，
                #    否则一个文档的 Embedding 会卡住同进程的所有问答 RPC。
                chunks, outcome = await asyncio.to_thread(
                    self._process_document,
                    stored,
                    state.meta,
                    state.file_name,
                )

                briefs = [
                    pb2.ChunkBrief(
                        chunk_index=chunk.chunk_index,
                        section_path=chunk.section_path or "",
                        clause=chunk.clause or "",
                        qdrant_point_id=point_id,
                        token_count=chunk.token_count,
                    )
                    for chunk, point_id in zip(chunks, outcome.point_ids, strict=True)
                ]

                if len(briefs) != outcome.chunk_count:
                    raise RuntimeError(
                        f"分块清单与入库点数不一致：{len(briefs)} != {outcome.chunk_count}"
                    )

                elapsed_ms = int((time.monotonic() - started) * 1000)
                logger.info(
                    "ingest done doc_id=%s chunks=%d elapsed_ms=%d trace_id=%s",
                    state.document_id,
                    outcome.chunk_count,
                    elapsed_ms,
                    trace_id,
                )
                return pb2.IngestResult(
                    success=True,
                    document_id=state.document_id,
                    message=f"入库成功，共 {outcome.chunk_count} 个分块",
                    chunk_count=outcome.chunk_count,
                    chunks=briefs,
                    trace_id=trace_id,
                    elapsed_ms=elapsed_ms,
                )

            except _IngestAbort:
                raise
            except asyncio.CancelledError:
                raise
            except UnsupportedFormatError as exc:
                await self._discard(state)
                return self._failure(
                    state, trace_id, started, "UNSUPPORTED_FORMAT", str(exc), retryable=False
                )
            except EmptyDocumentError as exc:
                await self._discard(state)
                return self._failure(
                    state, trace_id, started, "EMPTY_DOCUMENT", str(exc), retryable=False
                )
            except FileStoreError as exc:
                await self._discard(state)
                logger.warning("ingest file store failed: %s", exc)
                return self._failure(
                    state,
                    trace_id,
                    started,
                    "FILE_STORE_ERROR",
                    str(exc),
                    retryable=True,
                )
            except Exception as exc:  # noqa: BLE001 - 兜底必须在服务端留下可检索日志
                await self._discard(state)
                logger.exception("ingest failed: %s", exc)
                return self._failure(
                    state,
                    trace_id,
                    started,
                    "INGEST_FAILED",
                    "文档入库失败（详见服务日志）",
                    retryable=True,
                )

        except _IngestAbort as failure:
            await self._discard(state)
            logger.warning(
                "ingest rejected status=%s detail=%s trace_id=%s",
                failure.code.name,
                failure.message,
                trace_id,
            )
            await context.abort(failure.code, failure.message)

        except asyncio.CancelledError:
            await self._discard(state)
            raise

        except Exception as exc:  # noqa: BLE001 - 收流本身异常（客户端断连/迭代器报错）
            await self._discard(state)
            logger.exception("ingest stream failed: %s", exc)
            await context.abort(
                grpc.StatusCode.INTERNAL, "接收上传流失败（详见服务日志）"
            )

    # ----------------------------------------------------------------- 收流
    async def _receive_stream(self, request_iterator) -> _ReceivedIngest:
        receiver: IncomingFile | None = None
        document_id = ""
        file_name = ""
        meta: pb2.DocumentMeta | None = None
        declared_sha256 = ""
        trace_id = _resolve_trace_id("")

        expected_seq = 1
        seen_last = False

        try:
            async for chunk in request_iterator:
                if chunk.trace_id:
                    trace_id = chunk.trace_id

                if seen_last:
                    raise _IngestAbort(
                        grpc.StatusCode.INVALID_ARGUMENT,
                        "is_last=true 之后仍然收到数据块",
                    )

                if not chunk.document_id:
                    raise _IngestAbort(
                        grpc.StatusCode.INVALID_ARGUMENT, "DocumentChunk.document_id 为空"
                    )

                if receiver is None:
                    # 首帧：建立接收上下文。meta 只在首帧携带（03 §2.2）。
                    document_id = chunk.document_id
                    file_name = chunk.file_name or ""
                    if not file_name:
                        raise _IngestAbort(
                            grpc.StatusCode.INVALID_ARGUMENT, "首帧缺少 file_name"
                        )
                    if not chunk.HasField("meta"):
                        raise _IngestAbort(
                            grpc.StatusCode.INVALID_ARGUMENT, "首帧必须携带 DocumentMeta"
                        )
                    meta = chunk.meta
                    try:
                        receiver = self._file_store.incoming(
                            document_id, file_name
                        ).begin()
                    except FileStoreError as exc:
                        raise _IngestAbort(
                            grpc.StatusCode.INVALID_ARGUMENT, f"无法创建接收文件：{exc}"
                        ) from exc

                elif chunk.document_id != document_id:
                    raise _IngestAbort(
                        grpc.StatusCode.INVALID_ARGUMENT,
                        f"同一个流里出现多个 document_id：{document_id} / {chunk.document_id}",
                    )

                if chunk.seq != expected_seq:
                    raise _IngestAbort(
                        grpc.StatusCode.INVALID_ARGUMENT,
                        f"seq 断档或重复：期望 {expected_seq}，实际 {chunk.seq}",
                    )
                expected_seq += 1

                assert receiver is not None and meta is not None  # 供类型检查器收敛

                try:
                    written = receiver.append(chunk.content)
                except FileStoreError as exc:
                    raise _IngestAbort(
                        grpc.StatusCode.INTERNAL, f"写入原始文档失败：{exc}"
                    ) from exc

                # 防御性上限：即使 Java 侧被绕过，也不让一个声明 1 KB 的请求写满磁盘。
                if meta.size_bytes and written > meta.size_bytes:
                    raise _IngestAbort(
                        grpc.StatusCode.FAILED_PRECONDITION,
                        f"实际数据超过声明的 size_bytes={meta.size_bytes}",
                    )

                if chunk.is_last:
                    seen_last = True
                    declared_sha256 = (chunk.sha256 or "").strip().lower()
                    if not declared_sha256:
                        raise _IngestAbort(
                            grpc.StatusCode.INVALID_ARGUMENT,
                            "最后一块（is_last=true）必须携带 sha256",
                        )

        except BaseException:
            # 收流阶段失败时，`state` 还没返回给调用方，外层拿不到 receiver；
            # 必须在这里清掉半成品，否则断流会留下一个孤立的 .part 文件。
            if receiver is not None:
                receiver.abort()
                receiver.cleanup_final()
            raise

        if receiver is None:
            raise _IngestAbort(grpc.StatusCode.INVALID_ARGUMENT, "请求流为空")
        if not seen_last:
            raise _IngestAbort(
                grpc.StatusCode.INVALID_ARGUMENT,
                "请求流在 is_last=true 之前结束（文件可能被截断）",
            )

        assert meta is not None
        return _ReceivedIngest(
            receiver=receiver,
            document_id=document_id,
            file_name=file_name,
            meta=meta,
            declared_sha256=declared_sha256,
            trace_id=trace_id,
        )

    # --------------------------------------------------------------- 处理
    def _process_document(self, stored, meta: pb2.DocumentMeta, file_name: str):
        """解析 → 分块 → 向量化 → 按 doc_id 整篇替换。同步函数，调用方放线程里跑。"""
        self._ensure_ingest_dependencies()

        raw = stored.path.read_bytes()
        parsed = self._parser_registry.parse(raw, file_name)

        # title 取上传时填的文档标题；没填才退回 Markdown 的第一个 H1。
        document_meta = DocumentMeta(
            doc_id=stored.doc_id,
            title=(meta.title or "").strip() or parsed.title,
            version=(meta.version or "").strip() or "v1",
            source=(meta.source or "").strip(),
            permission=(meta.permission or "").strip() or "ALL",
        )

        chunker = StructureAwareChunker(
            CharRatioCounter(1.5),
            target_tokens=self._settings.chunk_target_tokens,
            max_tokens=self._settings.chunk_max_tokens,
            overlap_tokens=self._settings.chunk_overlap_tokens,
            min_tail_tokens=self._settings.chunk_min_tokens,
        )
        chunks = chunker.split(parsed, document_meta)

        if not chunks:
            raise EmptyDocumentError(f"{file_name} 解析后没有任何可入库的分块")

        # 延迟导入：Qdrant / Embedding 客户端只在真正入库时才需要加载。
        # 这样 `python -m app --check-config` 与 P02 的连通性用例不依赖 qdrant-client，
        # 也不会因为向量库没起而影响配置自检。
        from app.rag.ingest import replace_document_chunks

        outcome = replace_document_chunks(
            chunks=chunks,
            embedder=self._embedder,
            store=self._store,
            batch_size=self._settings.embedding_batch_size,
        )
        return chunks, outcome

    def _ensure_ingest_dependencies(self) -> None:
        if self._embedder is not None and self._store is not None:
            return
        with self._deps_lock:
            if self._embedder is None:
                from app.rag.embedding import create_embedder

                self._embedder = create_embedder(self._settings)
            if self._store is None:
                from app.store.qdrant_store import QdrantStore

                self._store = QdrantStore(
                    url=self._settings.qdrant_url,
                    api_key=self._settings.qdrant_api_key or None,
                    collection_name=self._settings.qdrant_collection,
                    skill_name=self._settings.skill_name,
                )

    # --------------------------------------------------------------- 辅助
    @staticmethod
    async def _discard(state: _ReceivedIngest | None) -> None:
        """清理本次上传留下的文件（半成品或已落盘正式文件）。"""
        if state is None:
            return
        await asyncio.to_thread(state.receiver.abort)
        await asyncio.to_thread(state.receiver.cleanup_final)

    def _failure(
        self,
        state: _ReceivedIngest | None,
        trace_id: str,
        started: float,
        code: str,
        message: str,
        *,
        retryable: bool,
    ) -> pb2.IngestResult:
        elapsed_ms = int((time.monotonic() - started) * 1000)
        logger.warning(
            "ingest failed code=%s doc_id=%s message=%s trace_id=%s",
            code,
            state.document_id if state else "",
            message,
            trace_id,
        )
        return pb2.IngestResult(
            success=False,
            document_id=state.document_id if state else "",
            message=message,
            chunk_count=0,
            error=pb2.ErrorInfo(
                code=code,
                message=message,
                retryable=retryable,
            ),
            trace_id=trace_id,
            elapsed_ms=elapsed_ms,
        )

    # -------------------------------------------------------- 未实现的 RPC
    async def DeleteDocument(self, request, context) -> pb2.OperationResult:
        await context.abort(
            grpc.StatusCode.UNIMPLEMENTED,
            "DeleteDocument 将在 P10 实现（当前为 P02 骨架）",
        )
