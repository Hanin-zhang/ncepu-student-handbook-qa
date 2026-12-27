"""P16 v1：与 Java HmacPayloadBuilder 共享字段顺序，原始文本按 UTF-8 字节计长。"""
import hashlib
import hmac
import math
import secrets
import struct
import time


def _digest(fields) -> str:
    digest = hashlib.sha256()
    for name, value in fields:
        raw = str(value).encode("utf-8")
        digest.update(f"{name}={len(raw)}:".encode("ascii"))
        digest.update(raw)
        digest.update(b"\n")
    return digest.hexdigest()


def payload_digest(method: str, request, file_sha256: str = "") -> str:
    if method == "rag.RagService/HealthCheck":
        return _digest([("deep", int(request.deep))])
    if method == "rag.RagService/PreviewDocument":
        fields = [("document_id", request.document_id), ("original", int(request.original))]
        if request.HasField("chunk_index"):
            fields.append(("chunk_index", request.chunk_index))
        return _digest(fields)
    if method == "rag.RagService/DeleteDocument":
        return _digest([("document_id", request.document_id), ("operator_id", request.operator_id)])
    if method == "rag.RagService/IngestDocument":
        meta = request.meta
        return _digest([
            ("document_id", request.document_id), ("file_name", request.file_name),
            ("size_bytes", meta.size_bytes), ("sha256", file_sha256),
            ("title", meta.title), ("version", meta.version), ("source", meta.source),
            ("permission", meta.permission), ("uploader_id", meta.uploader_id),
            ("mime_type", meta.mime_type),
        ])
    if method not in ("rag.RagService/Chat", "rag.RagService/SummarizeSession"):
        raise ValueError("unsupported RPC")
    words = _digest(
        field for w in request.banned_words
        for field in (("scope", w.scope), ("word", w.word), ("match_type", w.match_type))
    )
    fields = [
        ("user_id", request.user_id), ("session_id", request.session_id),
        ("model_id", request.model_id), ("question", request.question),
        ("banned_words_version", request.banned_words_version), ("banned_words_digest", words),
        ("memory_enabled", int(request.memory_enabled)), ("history_count", len(request.history)),
    ]
    for turn in request.history:
        fields.extend([("role", turn.role), ("content", turn.content)])
    fields.append(("roles_count", len(request.user_roles)))
    fields.extend(("user_role", role) for role in request.user_roles)
    present = request.HasField("retrieval")
    fields.append(("has_retrieval", int(present)))
    if present:
        r = request.retrieval
        # Float.floatToIntBits 的 NaN 规范值，避免两端浮点转十进制的差异。
        bits = "7fc00000" if math.isnan(r.score_threshold) else struct.pack(">f", r.score_threshold).hex()
        fields.extend([("top_k", r.top_k), ("score_threshold", bits), ("mode", r.mode)])
    if request.session_summary or request.summary_subject:
        fields.extend([("session_summary", request.session_summary), ("summary_subject", request.summary_subject)])
    return _digest(fields)


def canonical(method: str, timestamp: str, nonce: str, trace: str, digest: str) -> str:
    return "\n".join(("v1", method, timestamp, nonce, trace, digest))


def sign(secret: str, message: str) -> str:
    return hmac.digest(secret.encode("utf-8"), message.encode("utf-8"), "sha256").hex()


def signed_metadata(method: str, request, key_id: str, secret: str, file_sha256: str = "") -> tuple:
    """仅供直连脚本和测试使用；每个 RPC（即便 trace 相同）都要独立生成。"""
    timestamp = str(int(time.time()))
    nonce = secrets.token_hex(16)
    digest = payload_digest(method, request, file_sha256)
    signature = sign(secret, canonical(method, timestamp, nonce, request.trace_id, digest))
    headers = (("x-key-id", key_id), ("x-timestamp", timestamp), ("x-nonce", nonce),
               ("x-request-id", request.trace_id), ("x-signature", signature))
    if file_sha256:
        headers += (("x-file-sha256", file_sha256),)
    return headers
