"""Qdrant 长期记忆存储。每个查询强制按用户过滤。"""

import asyncio
import json
from datetime import datetime, timezone
from threading import Lock
from uuid import NAMESPACE_URL, uuid5

from qdrant_client import QdrantClient, models
from qdrant_client.http.exceptions import UnexpectedResponse

from app.store.qdrant_store import QdrantStore


class MemoryStore:
    def __init__(self, settings, embedder, *, client: QdrantClient | None = None):
        self._embedder = embedder
        self._collection = QdrantStore(
            url=settings.qdrant_url,
            api_key=settings.qdrant_api_key,
            collection_name=settings.memory_collection,
            timeout=settings.memory_timeout_seconds,
            client=client,
        )
        self._dimension = settings.embedding_dimension
        self._top_k = settings.memory_top_k
        self._min_score = settings.memory_min_score
        self._ready = False
        self._lock = Lock()

    def _ensure_collection(self):
        with self._lock:
            if self._ready:
                return
            client = self._collection.client
            name = self._collection.collection_name
            try:
                self._collection.ensure_collection(self._dimension)
            except UnexpectedResponse as exc:
                if exc.status_code not in (400, 409) or not client.collection_exists(name):
                    raise
                self._collection.ensure_collection(self._dimension)
            info = client.get_collection(name)
            if info.config.params.vectors.distance != models.Distance.COSINE:
                raise ValueError("记忆集合必须使用 cosine 距离")
            if "user_id" not in (info.payload_schema or {}):
                client.create_payload_index(
                    name, "user_id", models.PayloadSchemaType.KEYWORD, wait=True
                )
            self._ready = True

    async def search(self, user_id: str, question: str) -> list[str]:
        if not user_id.strip():
            return []
        # 回答方式偏好适用于不同知识主题，同时保留本轮问题作为检索信号。
        vector = await asyncio.to_thread(
            self._embedder.embed_query, question + "\n用户的回答格式或简洁程度偏好"
        )
        return await asyncio.to_thread(self._search, user_id, vector)

    def _search(self, user_id, vector):
        self._ensure_collection()
        points = self._collection.client.search(
            collection_name=self._collection.collection_name,
            query_vector=vector,
            query_filter=models.Filter(must=[
                models.FieldCondition(key="user_id", match=models.MatchValue(value=user_id)),
            ]),
            limit=self._top_k,
            score_threshold=self._min_score,
            with_payload=["user_id", "text"],
            with_vectors=False,
        )
        return [
            point.payload["text"]
            for point in points
            if point.payload
            and point.payload.get("user_id") == user_id
            and isinstance(point.payload.get("text"), str)
        ]

    async def save(self, user_id: str, session_id: str, text: str) -> None:
        if not user_id.strip() or not session_id.strip():
            return
        vectors = await asyncio.to_thread(self._embedder.embed_documents, [text])
        await asyncio.to_thread(self._save, user_id, session_id, text, vectors[0])

    def _save(self, user_id, session_id, text, vector):
        self._ensure_collection()
        identity = json.dumps(["student-rag/user-memory", user_id, text], ensure_ascii=False)
        self._collection.client.upsert(
            collection_name=self._collection.collection_name,
            points=[models.PointStruct(
                id=str(uuid5(NAMESPACE_URL, identity)),
                vector=vector,
                payload={
                    "user_id": user_id,
                    "session_id": session_id,
                    "text": text,
                    "updated_at": datetime.now(timezone.utc).isoformat(),
                },
            )],
            wait=True,
        )
