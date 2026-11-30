
"""本地 BGE Embedding 适配器。"""

from collections.abc import Sequence


class FastEmbedder:
    """使用 FastEmbed 加载 BGE 中文模型。"""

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
        if not text.strip():
            raise ValueError("查询文本不能为空")

        return self.embed_documents([text])[0]
