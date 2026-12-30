"""rag-service 的 RPC 实现（P05：上传闭环；P06：检索 + 生成 + 引用；P07：边界守卫）。

当前进度：

* ``HealthCheck``：真实返回服务自身状态（依赖探测在 P06 起逐步加入）。
* ``Chat``：**P06 实现主体**——检索 → Prompt 组装 → LLM 单次流式生成 →
  引用标记剥离/结构化；无引用时返回空 CITATION（不重试、不拒答）。
  **P07 增加**：检索前的问题层违禁词与超范围关键词拦截；检索为空按 Q-10
  降级为空 CITATION + FINISHED（不调 LLM、不产生 REFUSAL）。
* ``IngestDocument``：**P05 实现**——边收边写、``seq`` 断档检测、摘要/大小校验、
  解析分块、向量入库，并回传 ``IngestResult.chunks`` 供 Java 落 ``doc_chunk_meta``。
* ``DeleteDocument``：P18 按文档清理并核对向量和原文件。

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
from contextlib import nullcontext
import json
import logging
from app.rag.ingest import CleanupFailed, rollback_vectors
import threading
import time
import uuid
from dataclasses import dataclass
from hmac import compare_digest
from typing import TYPE_CHECKING, AsyncIterator

import grpc

from app.config import Settings
from app.grpc_gen_loader import pb2, pb2_grpc
from app.interceptors import current_trace_id
from app.models.llm_provider import (
    LLMConfigurationError,
    LLMProvider,
    ModelRegistry,
    create_llm_provider,
    load_model_registry,
)
from app.rag.chunker import DocumentMeta, StructureAwareChunker
from app.rag.guard import Guard
from app.rag.parser import (
    EmptyDocumentError,
    ParserRegistry,
    UnsupportedFormatError,
)
from app.rag.pipeline import run_chat
from app.rag.session_context import compact, pending_turns, prepare_context
from app.rag.banned_words import from_proto_words
from app.rag.hybrid_retriever import HybridRetriever
from app.store.bm25_store import BM25Store
from app.rag.retriever import VectorRetriever
from app.rag.skill_loader import Skill, load_skill
from app.rag.tokenizer import CharRatioCounter
from app.store.deletion import DeleteBusy, DeleteQueueFull, DocumentDeletionPool
from app.store.file_store import FileStore, FileStoreError, IncomingFile
from app.store.memory_store import MemoryStore

if TYPE_CHECKING:  # pragma: no cover - 仅类型检查
    from app.store.qdrant_store import QdrantStore

SERVICE_NAME = "rag-service"
# 版本号用于 HealthResponse.version，便于联调时确认对端跑的是哪一版。
SERVICE_VERSION = "0.7.0-p07"

logger = logging.getLogger("rag_service.ingest")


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
        skill: Skill | None = None,
        retriever: VectorRetriever | HybridRetriever | None = None,
        llm: LLMProvider | None = None,
        llm_registry: ModelRegistry | None = None,
        memory_store: MemoryStore | None = None,
    ) -> None:
        self._settings = settings
        self._started_ms = _now_ms()

        self._embedder = embedder
        self._store = store
        self._file_store = file_store or FileStore(settings.doc_storage_dir)
        self._parser_registry = parser_registry or ParserRegistry()
        # RLock：_get_retriever 持有锁时还会调用 _ensure_ingest_dependencies，
        # 后者内部也要拿同一把锁；普通 Lock 会自锁。
        self._deps_lock = threading.RLock()
        self._ingesting = set()
        self.keyword_index = BM25Store(self._get_store, settings) if settings.bm25_enabled else None
        self._deletions = DocumentDeletionPool(self._get_store, self._file_store, self.keyword_index)

        # P06：Skill 在启动时加载；缺失/为空直接失败（FR-28），不静默用空 prompt。
        # P07：移除 ENABLE_SKILL 开关，配置恒定加载；Guard 与 Skill 同生命周期。
        self._skill = skill or load_skill(settings.skill_name)
        self._guard = Guard(self._skill)
        # 测试可注入 fake retriever / LLM，避免连真实 Qdrant 与外部模型。
        self._retriever = retriever
        self._llm = llm
        self._llm_registry = llm_registry
        self._memory_store = memory_store
        self._llm_cache: dict[str, LLMProvider] = {}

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
        meta_trace = current_trace_id()
        if request.trace_id and meta_trace and request.trace_id != meta_trace:
            logger.warning(
                "ChatRequest.trace_id 与 metadata 不一致，以消息体为准: body=%s metadata=%s",
                request.trace_id,
                meta_trace,
            )

        llm = self._llm
        if llm is None:
            try:
                spec = self._get_registry().resolve(request.model_id)
            except LLMConfigurationError as exc:
                await context.abort(grpc.StatusCode.INVALID_ARGUMENT, str(exc))
            llm = self._get_llm(spec)

        # 依赖初始化失败（如 embedding key / workspace 未配）是服务端环境问题，
        # 必须转成明确的 gRPC 状态：否则 ValueError 会被框架记成 UNKNOWN，
        # Java 侧落到 5001，排查时只能看到一屏堆栈。
        try:
            retriever = self._get_retriever()
        except ValueError as exc:
            logger.error("Chat 依赖初始化失败 trace_id=%s: %s", trace_id, exc)
            await context.abort(
                grpc.StatusCode.UNAVAILABLE, f"embedding 配置缺失：{exc}"
            )

        try:
            async for chunk in run_chat(
                request,
                context,
                settings=self._settings,
                skill=self._skill,
                guard=self._guard,
                memory_store=self._get_authorized_memory(request, context),
                retriever=retriever,
                llm=llm,
                trace_id=trace_id,
            ):
                yield chunk
        except asyncio.CancelledError:
            # P09：Java 的 SSE 断连会 cancel gRPC。这里必须留一条日志，
            # 才能验证「断连后不再产生 token」；只记 trace，不记问题原文。
            logger.warning("Chat 被客户端取消 trace_id=%s", trace_id)
            raise

    async def SummarizeSession(self, request, context):
        """只处理 Java 已鉴权的同一会话快照，不执行检索，也不读写长期记忆。"""
        if not request.user_id.strip() or not request.session_id.strip():
            await context.abort(grpc.StatusCode.INVALID_ARGUMENT, "摘要缺少用户或会话标识")
        words = from_proto_words(request.banned_words)
        state = prepare_context(request, self._guard, words, self._settings)
        if len(request.history) % 2:
            await context.abort(grpc.StatusCode.INVALID_ARGUMENT, "历史问答不完整")
        # 被当前词表排除的历史不发给模型，游标仍按原始消息对定位。
        skipped = len(request.history) // 2 - len(state.turns)
        older = pending_turns(state, self._settings)
        if not older:
            return pb2.SessionSummary()
        llm = self._llm
        if llm is None:
            try:
                llm = self._get_llm(self._get_registry().resolve(request.model_id))
            except LLMConfigurationError:
                await context.abort(grpc.StatusCode.UNAVAILABLE, "摘要模型暂不可用")
        result = await compact(state, older, llm, self._settings, self._guard, words)
        result.covered_turns += skipped
        return result

    def _get_authorized_memory(self, request, context) -> MemoryStore | None:
        secret = self._settings.memory_gateway_token
        if not request.memory_enabled or not secret or not context:
            return None
        if not request.user_id.strip() or not request.session_id.strip():
            return None
        values = [
            item.value for item in context.invocation_metadata()
            if item.key == "x-memory-gateway-token"
        ]
        if len(values) != 1 or not compare_digest(values[0], secret):
            logger.warning("忽略未通过网关认证的长期记忆请求")
            return None
        with self._deps_lock:
            if self._memory_store is None:
                if self._embedder is None:
                    return None
                self._memory_store = MemoryStore(self._settings, self._embedder)
            return self._memory_store

    def _get_registry(self) -> ModelRegistry:
        if self._llm_registry is None:
            with self._deps_lock:
                if self._llm_registry is None:
                    self._llm_registry = load_model_registry(self._settings)
        return self._llm_registry

    def _get_llm(self, spec) -> LLMProvider:
        llm = self._llm_cache.get(spec.model_id)
        if llm is not None:
            return llm
        with self._deps_lock:
            llm = self._llm_cache.get(spec.model_id)
            if llm is None:
                llm = create_llm_provider(spec)
                self._llm_cache[spec.model_id] = llm
        return llm

    def _get_retriever(self) -> VectorRetriever | HybridRetriever:
        if self._retriever is not None:
            return self._retriever
        with self._deps_lock:
            if self._retriever is None:
                self._ensure_ingest_dependencies()
                vector = VectorRetriever(
                    self._embedder,
                    self._store,
                    max_top_k=max(self._settings.retrieval_max_top_k, self._settings.hybrid_vector_top_k),
                )
                self._retriever = HybridRetriever(vector, self.keyword_index, self._settings)
        return self._retriever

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
                with self.keyword_index.changing(stored.doc_id) if self.keyword_index else nullcontext():
                    self._ingesting.add(stored.doc_id)
                    worker = asyncio.create_task(asyncio.to_thread(
                        self._process_document, stored, state.meta, state.file_name))
                    try:
                        chunks, outcome, warning = await asyncio.shield(worker)
                    except asyncio.CancelledError:
                        # RPC 取消不会终止同步写入。等最后一次写入完成再补偿。
                        try:
                            await worker
                        except CleanupFailed:
                            raise
                        except Exception:
                            logger.exception("取消入库时工作线程失败 doc_id=%s", stored.doc_id)
                        else:
                            await asyncio.to_thread(rollback_vectors, self._store, stored.doc_id)
                        raise
                    finally:
                        self._ingesting.discard(stored.doc_id)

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
                    parse_warning=warning,
                    trace_id=trace_id,
                    elapsed_ms=elapsed_ms,
                )

            except _IngestAbort:
                raise
            except asyncio.CancelledError:
                raise
            except CleanupFailed:
                logger.exception("向量补偿失败 trace_id=%s", trace_id)
                await self._discard(state)
                return self._failure(state, trace_id, started, "CLEANUP_FAILED",
                                     "入库失败，向量清理未确认，请手动清理", retryable=False)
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

        except grpc.aio.AbortError:
            # 签名拦截器在后续帧拒绝请求时，保留已经设置的 gRPC 状态。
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
            receiver.abort()
            receiver.cleanup_final()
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

        if (parsed.pages or parsed.original_html) and any(
                c.token_count > self._settings.chunk_max_tokens for c in chunks):
            raise EmptyDocumentError("单行或表格内容过长，无法安全切分，请缩短后再上传")
        if len(chunks) > 5000:
            raise EmptyDocumentError("超过 5000 个分块，请拆分文件")
        if parsed.pages or parsed.original_html:
            preview = json.dumps({
                'pages': parsed.pages, 'html': parsed.original_html, 'warnings': parsed.warnings,
                'sections': [dict(page=s.page, path=s.section_path, clause=s.clause, text=s.text,
                                  table=s.blocks[0].kind == 'table')
                             for s in parsed.sections],
            }, ensure_ascii=False).encode('utf8')
            if len(preview) > 12 * 1024**2:
                raise EmptyDocumentError("解析结果过大，请拆分文件")
            stored.path.with_name('preview.json').write_bytes(preview)
        self._ensure_ingest_dependencies()
        outcome = replace_document_chunks(
            chunks=chunks,
            embedder=self._embedder,
            store=self._store,
            batch_size=self._settings.embedding_batch_size,
        )
        return chunks, outcome, parsed.warnings[0] if parsed.warnings else ''

    def _ensure_ingest_dependencies(self) -> None:
        if self._embedder is not None and self._store is not None:
            return
        with self._deps_lock:
            if self._embedder is None:
                from app.rag.embedding import create_embedder

                self._embedder = create_embedder(self._settings)
            self._get_store()

    def _get_store(self) -> QdrantStore:
        # 删除不依赖 Embedding，也不能在向量服务故障时创建一个空集合冒充删除成功。
        with self._deps_lock:
            if self._store is None:
                from app.store.qdrant_store import QdrantStore

                self._store = QdrantStore(
                    url=self._settings.qdrant_url,
                    api_key=self._settings.qdrant_api_key or None,
                    collection_name=self._settings.qdrant_collection,
                    skill_name=self._settings.skill_name,
                )
            return self._store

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
        if state is not None and state.receiver.cleanup_failed:
            code, message, retryable = "CLEANUP_FAILED", "入库失败，文件清理未确认，请手动清理", False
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

    async def PreviewDocument(self, request, context):
        if request.HasField("chunk_index"):
            if request.original or not request.document_id or request.chunk_index < 0:
                await context.abort(grpc.StatusCode.INVALID_ARGUMENT, "分块预览参数错误")
            try:
                text = await asyncio.to_thread(
                    lambda: self._get_store().chunk_text(request.document_id, request.chunk_index)
                )
            except Exception:
                logger.exception("读取分块失败 doc_id=%s index=%d", request.document_id, request.chunk_index)
                await context.abort(grpc.StatusCode.UNAVAILABLE, "分块服务暂不可用")
            if not text:
                await context.abort(grpc.StatusCode.NOT_FOUND, "分块正文不存在")
            yield pb2.PreviewPart(data=text.encode("utf-8"))
            return
        try:
            folder = self._file_store.document_dir(request.document_id)
            path = folder / ('original.pdf' if request.original else 'preview.json')
            if folder.is_symlink() or path.is_symlink() or folder.resolve().parent != self._file_store.root.resolve():
                raise FileStoreError('文档路径异常')
            with path.open('rb') as src:
                while part := await asyncio.to_thread(src.read, 128 * 1024):
                    yield pb2.PreviewPart(data=part)
        except (FileStoreError, OSError):
            await context.abort(grpc.StatusCode.NOT_FOUND, '预览文件不可用')

    async def DeleteDocument(self, request, context) -> pb2.OperationResult:
        doc_id = request.document_id
        trace = _resolve_trace_id(request.trace_id)
        try:
            self._file_store.document_dir(doc_id)  # 触碰向量之前必须通过路径校验
        except FileStoreError:
            await context.abort(grpc.StatusCode.INVALID_ARGUMENT, "非法文档 ID")
        try:
            if doc_id in self._ingesting:
                raise DeleteBusy
            result = await self._deletions.delete(doc_id, trace)
            logger.info("delete doc_id=%s operator_id=%s success=%s affected_chunks=%d trace_id=%s",
                        doc_id, request.operator_id, result.success, result.affected_chunks, trace)
            return result
        except DeleteBusy:
            await context.abort(grpc.StatusCode.ALREADY_EXISTS, "该文档正在清理")
        except DeleteQueueFull:
            await context.abort(grpc.StatusCode.RESOURCE_EXHAUSTED, "删除队列已满")

    async def aclose(self) -> None:
        try:
            for provider in self._llm_cache.values():
                close = getattr(provider, "aclose", None)
                if close is not None:
                    await close()
            if isinstance(self._retriever, HybridRetriever):
                await self._retriever.aclose()
        finally:
            await asyncio.to_thread(self.close)

    def close(self) -> None:
        self._deletions.close()
        if self.keyword_index:
            self.keyword_index.close()
