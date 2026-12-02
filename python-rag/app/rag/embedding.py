"""Embedding 统一适配器：支持本地 BGE 和阿里云 Qwen。"""

import os
from collections.abc import Sequence


class FastEmbedder:
    """使用 FastEmbed 加载本地 BGE 中文模型。"""

    def __init__(
        self,
        model_name: str = "BAAI/bge-small-zh-v1.5",
        batch_size: int = 32,
    ):
        from fastembed import TextEmbedding

        if batch_size <= 0:
            raise ValueError("batch_size 必须大于 0")

        self.model_name = model_name
        self.batch_size = batch_size
        self.dimension = 512
        self.model = TextEmbedding(model_name=model_name)

    def embed_documents(
        self, texts: Sequence[str]
    ) -> list[list[float]]:
        if not texts:
            return []

        if any(not isinstance(t, str) or not t.strip() for t in texts):
            raise ValueError("文本不能为空")

        vectors = self.model.embed(
            list(texts),
            batch_size=self.batch_size,
        )

        return [
            [float(x) for x in vector]
            for vector in vectors
        ]

    def embed_query(self, text: str) -> list[float]:
        if not isinstance(text, str) or not text.strip():
            raise ValueError("查询文本不能为空")

        return self.embed_documents([text])[0]


class DashScopeEmbedder:
    """通过阿里云百炼 DashScope API 使用 Qwen Embedding。"""

    MAX_BATCH_SIZE = 20

    def __init__(
        self,
        model_name: str = "qwen3.7-text-embedding",
        dimension: int = 1024,
        batch_size: int = 20,
        workspace_id: str | None = None,
        api_key: str | None = None,
        region: str = "cn-beijing",
    ):
        import dashscope

        if batch_size <= 0 or batch_size > self.MAX_BATCH_SIZE:
            raise ValueError("batch_size 必须在 1 到 20 之间")

        if dimension not in (256, 512, 768, 1024, 1536, 2048, 2560):
            raise ValueError("不支持的 Qwen Embedding 向量维度")

        api_key = api_key or os.getenv("DASHSCOPE_API_KEY")
        workspace_id = (
            workspace_id or os.getenv("DASHSCOPE_WORKSPACE_ID")
        )

        if not api_key:
            raise ValueError("未配置 DASHSCOPE_API_KEY")

        if not workspace_id:
            raise ValueError("未配置 DASHSCOPE_WORKSPACE_ID")

        self.model_name = model_name
        self.dimension = dimension
        self.batch_size = batch_size

        self.client = dashscope.Client(
            api_key=api_key,
            workspace=workspace_id,
            region=region,
        )

    def _embed(
        self,
        texts: Sequence[str],
        text_type: str,
    ) -> list[list[float]]:
        if text_type not in ("document", "query"):
            raise ValueError("text_type 必须为 document 或 query")

        if not texts:
            return []

        if any(not isinstance(t, str) or not t.strip() for t in texts):
            raise ValueError("文本不能为空")

        all_vectors = []

        for start in range(0, len(texts), self.batch_size):
            batch = list(texts[start:start + self.batch_size])

            response = self.client.embeddings.create(
                model=self.model_name,
                input=batch,
                dimension=self.dimension,
                text_type=text_type,
            )

            embeddings = getattr(response, "embeddings", None)

            if embeddings is None:
                raise RuntimeError(
                    f"DashScope 未返回 embeddings：{response}"
                )

            if len(embeddings) != len(batch):
                raise RuntimeError("API 返回的向量数量与输入文本数量不一致")

            for item in embeddings:
                vector = [float(x) for x in item.embedding]

                if len(vector) != self.dimension:
                    raise ValueError(
                        f"向量维度错误：期望 {self.dimension}，"
                        f"实际 {len(vector)}"
                    )

                all_vectors.append(vector)

        return all_vectors

    def embed_documents(
        self, texts: Sequence[str]
    ) -> list[list[float]]:
        """文档入库：使用 document 模式。"""
        return self._embed(texts, text_type="document")

    def embed_query(self, text: str) -> list[float]:
        """用户查询：使用 query 模式。"""
        if not isinstance(text, str) or not text.strip():
            raise ValueError("查询文本不能为空")

        return self._embed([text], text_type="query")[0]
