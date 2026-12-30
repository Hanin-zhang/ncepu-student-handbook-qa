
"""Qdrant 向量数据库存储模块。"""

from __future__ import annotations

import json
import math
import time
from collections.abc import Sequence
from uuid import NAMESPACE_URL, uuid5

from qdrant_client import QdrantClient, models

from app.rag.chunker import Chunk


class QdrantStore:
    """负责 Qdrant 集合管理、Chunk 写入、删除和统计。"""

    def __init__(
        self,
        url: str | None = None,
        collection_name: str = "campus_policy_chunks",
        api_key: str | None = None,
        timeout: float = 10.0,
        client: QdrantClient | None = None,
        skill_name: str = "",
    ) -> None:
        if client is None and not url:
            raise ValueError("Qdrant URL 不能为空")

        self.collection_name = collection_name
        # 一期只有 campus-policy-qa 一个 skill，但 payload 里保留字段，
        # 二期多 skill 共享 collection 时靠它隔离（03 §7.1）。
        self.skill_name = skill_name

        self.client = client or QdrantClient(
            url=url,
            api_key=api_key or None,
            timeout=timeout,
        )

    def ensure_collection(
        self,
        vector_size: int,
        distance: models.Distance = models.Distance.COSINE,
    ) -> bool:
        """确保集合存在，并检查向量维度。返回是否新建。"""

        if vector_size <= 0:
            raise ValueError("向量维度必须大于 0")

        if self.client.collection_exists(self.collection_name):
            info = self.client.get_collection(self.collection_name)
            vectors = info.config.params.vectors

            if isinstance(vectors, dict):
                raise ValueError("暂不支持命名向量集合")

            if vectors.size != vector_size:
                raise ValueError(
                    f"向量维度不匹配：数据库为 {vectors.size}，"
                    f"当前模型为 {vector_size}"
                )

            return False

        self.client.create_collection(
            collection_name=self.collection_name,
            vectors_config=models.VectorParams(
                size=vector_size,
                distance=distance,
            ),
        )

        return True

    def ensure_payload_indexes(self) -> list[str]:
        """为常用过滤字段创建索引。"""

        info = self.client.get_collection(self.collection_name)
        existing = info.payload_schema or {}

        schemas = {
            "doc_id": models.PayloadSchemaType.KEYWORD,
            "is_web": models.PayloadSchemaType.BOOL,
            "section_path": models.PayloadSchemaType.KEYWORD,
            "clause": models.PayloadSchemaType.KEYWORD,
            "skill": models.PayloadSchemaType.KEYWORD,
            "version": models.PayloadSchemaType.KEYWORD,
            "permission": models.PayloadSchemaType.KEYWORD,
            "source": models.PayloadSchemaType.KEYWORD,
            "chunk_index": models.PayloadSchemaType.INTEGER,
        }

        created = []

        for field_name, schema in schemas.items():
            if field_name not in existing:
                self.client.create_payload_index(
                    collection_name=self.collection_name,
                    field_name=field_name,
                    field_schema=schema,
                    wait=True,
                )
                created.append(field_name)

        return created

    @staticmethod
    def point_id_for(doc_id: str, version: str, chunk_index: int) -> str:
        """生成确定性 UUID，保证重复入库具有幂等性。

        **公开**的原因：``IngestResult.chunks[].qdrant_point_id`` 必须与真正写进
        Qdrant 的点 ID 完全一致。入库编排与 ``ChunkBrief`` 组装都调这一个函数，
        不允许各自算一遍——那样改公式时必有一边漏改。
        """
        identity = f"{doc_id}:{version}:{chunk_index}"
        return str(uuid5(NAMESPACE_URL, identity))

    @classmethod
    def _point_id(cls, chunk: Chunk) -> str:
        return cls.point_id_for(chunk.doc_id, chunk.version, chunk.chunk_index)

    @staticmethod
    def _to_json_safe(value: object) -> object:
        """确保元数据可以作为 Qdrant Payload 保存。"""

        try:
            return json.loads(
                json.dumps(
                    value,
                    ensure_ascii=False,
                    allow_nan=False,
                    default=str,
                )
            )
        except (TypeError, ValueError) as exc:
            raise ValueError("Chunk 元数据无法转换为 JSON") from exc

    def _chunk_payload(self, chunk: Chunk) -> dict:
        """将 P03 的 Chunk 转换为 Qdrant Payload（字段对齐 03 §7.3）。"""

        return {
            "doc_id": chunk.doc_id,
            "is_web": chunk.doc_id.startswith("web-"),
            "title": chunk.title,
            "section_path": chunk.section_path,
            "version": chunk.version,
            "source": chunk.source,
            "permission": chunk.permission,
            "clause": chunk.clause,
            "chunk_index": chunk.chunk_index,
            "text": chunk.text,
            "token_count": chunk.token_count,
            "skill": self.skill_name,
            "updated_at": int(time.time()),
            "meta": self._to_json_safe(chunk.meta or {}),
        }

    def point_ids_for(self, chunks: Sequence[Chunk]) -> list[str]:
        """按入库顺序给出点 ID，供 ``ChunkBrief.qdrant_point_id`` 使用。"""
        return [self.point_id_for(c.doc_id, c.version, c.chunk_index) for c in chunks]

    def upsert_chunks(
        self,
        chunks: Sequence[Chunk],
        vectors: Sequence[Sequence[float]],
        batch_size: int = 64,
    ) -> int:
        """批量写入 Chunk 和对应向量，返回写入数量。"""

        if batch_size <= 0:
            raise ValueError("batch_size 必须大于 0")

        if len(chunks) != len(vectors):
            raise ValueError("Chunk 数量与向量数量不一致")

        if not chunks:
            return 0

        prepared_vectors = []

        for vector in vectors:
            values = [float(value) for value in vector]

            if not values:
                raise ValueError("向量不能为空")

            if not all(math.isfinite(value) for value in values):
                raise ValueError("向量包含非有限数值")

            prepared_vectors.append(values)

        vector_size = len(prepared_vectors[0])

        if any(len(v) != vector_size for v in prepared_vectors):
            raise ValueError("批次中的向量维度不一致")

        self.ensure_collection(vector_size)
        self.ensure_payload_indexes()

        points = []

        for chunk, vector in zip(
            chunks, prepared_vectors, strict=True
        ):
            if not chunk.doc_id:
                raise ValueError("doc_id 不能为空")

            points.append(
                models.PointStruct(
                    id=self._point_id(chunk),
                    vector=vector,
                    payload=self._chunk_payload(chunk),
                )
            )

        for start in range(0, len(points), batch_size):
            batch = points[start:start + batch_size]

            self.client.upsert(
                collection_name=self.collection_name,
                points=batch,
                wait=True,
            )

        return len(points)

    def delete_by_doc(self, doc_id: str):
        """删除指定文档的全部向量。"""

        if not doc_id:
            raise ValueError("doc_id 不能为空")

        selector = models.FilterSelector(
            filter=models.Filter(
                must=[
                    models.FieldCondition(
                        key="doc_id",
                        match=models.MatchValue(value=doc_id),
                    )
                ]
            )
        )

        return self.client.delete(
            collection_name=self.collection_name,
            points_selector=selector,
            wait=True,
        )

    def count_by_doc(self, doc_id: str) -> int:
        """统计指定文档的 Chunk 数量。"""

        if not doc_id:
            raise ValueError("doc_id 不能为空")

        result = self.client.count(
            collection_name=self.collection_name,
            count_filter=models.Filter(
                must=[
                    models.FieldCondition(
                        key="doc_id",
                        match=models.MatchValue(value=doc_id),
                    )
                ]
            ),
            exact=True,
        )

        return result.count

    def chunk_text(self, doc_id: str, index: int) -> str | None:
        """按文档和序号读取已入库的正文，不传输向量或重新切分文件。"""
        points, _ = self.client.scroll(
            collection_name=self.collection_name,
            scroll_filter=models.Filter(must=[
                models.FieldCondition(key="doc_id", match=models.MatchValue(value=doc_id)),
                models.FieldCondition(key="chunk_index", match=models.MatchValue(value=index)),
            ]),
            limit=1, with_payload=["text"], with_vectors=False,
        )
        if not points:
            return None
        text = (points[0].payload or {}).get("text")
        return text if isinstance(text, str) else None

    def iter_payloads(self, page_size: int = 256):
        """仅遍历本知识库，重建关键词索引不需要下载向量。"""
        if not self.client.collection_exists(self.collection_name):
            return
        offset = None
        while True:
            points, offset = self.client.scroll(
                collection_name=self.collection_name, limit=page_size, offset=offset,
                with_payload=True, with_vectors=False,
            )
            for point in points:
                yield point.payload
            if offset is None:
                break

    @staticmethod
    def published_filter(active_web_ids: Sequence[str]) -> models.Filter:
        """Top-K 之前过滤未发布和归档的网页，并兼容没有 is_web 字段的存量文件。"""
        files = models.Filter(must_not=[
            models.FieldCondition(key="is_web", match=models.MatchValue(value=True))
        ])
        if not active_web_ids:
            return files
        return models.Filter(should=[
            files, models.FieldCondition(key="doc_id", match=models.MatchAny(any=list(active_web_ids)))
        ])

    def search(
        self,
        query_vector,
        limit: int = 5,
        score_threshold: float | None = None,
        query_filter: models.Filter | None = None,
    ):
        """根据查询向量检索最相关的文本块。"""

        if limit <= 0:
            raise ValueError("limit 必须大于 0")

        vector = [float(x) for x in query_vector]

        if not vector or not all(math.isfinite(x) for x in vector):
            raise ValueError("查询向量无效")

        info = self.client.get_collection(self.collection_name)
        vectors = info.config.params.vectors

        if isinstance(vectors, dict):
            raise ValueError("暂不支持命名向量集合")

        if vectors.size != len(vector):
            raise ValueError("查询向量维度不匹配")

        return self.client.search(
            collection_name=self.collection_name,
            query_vector=vector,
            query_filter=query_filter,
            limit=limit,
            score_threshold=score_threshold,
            with_payload=True,
        )

    def close(self) -> None:
        """关闭 Qdrant 客户端连接。"""

        self.client.close()
